package run.companion

import android.content.Context
import android.database.sqlite.SQLiteException
import android.media.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal fun headsetInput(type:Int?):Boolean = when(type){
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET -> true
    else -> false
}

/** Owns the Android audio changes made by one voice session. */
internal class HeadsetRoute(
    private val focus:()->Boolean,
    private val select:()->Boolean,
    private val clear:()->Unit,
    private val resetMode:()->Unit,
    private val abandon:()->Unit
){
    var acquired=false
        private set

    fun open():String? {
        try{
            if(!focus())return "Audio busy"
            acquired=true
            if(select())return null
            close()
            return "Connect headset, then retry"
        }catch(e:RuntimeException){
            close()
            return "Audio unavailable · check headset and permissions"
        }
    }

    fun close(){
        if(!acquired)return
        acquired=false
        // A removed device or revoked permission can fail one call while the others still work.
        try{clear()}catch(_:RuntimeException){}
        try{resetMode()}catch(_:RuntimeException){}
        try{abandon()}catch(_:RuntimeException){}
    }
}

class Voice(val ctx:Context,val parent:CoroutineScope){
    private val net=OkHttpClient.Builder().callTimeout(12,TimeUnit.SECONDS).followRedirects(false).build()
    private val prefs=ctx.getSharedPreferences("connection",0)
    private val db=Data.of(ctx).store()
    private val manager=ctx.getSystemService(AudioManager::class.java)
    private var job:Job?=null
    @Volatile private var socket:WebSocket?=null
    @Volatile private var researchSocket:WebSocket?=null
    @Volatile private var busy=false
    @Volatile private var speaking=false
    @Volatile private var interaction=0L
    @Volatile private var output:AudioTrack?=null
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
        .setOnAudioFocusChangeListener{change->if(change<0)parent.launch{audioInterrupted()}}
        .build()
    private val headset=HeadsetRoute(
        focus={manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED},
        select={manager.mode=AudioManager.MODE_IN_COMMUNICATION;route()},
        clear={if(Build.VERSION.SDK_INT>=31)manager.clearCommunicationDevice() else manager.stopBluetoothSco()},
        resetMode={manager.mode=AudioManager.MODE_NORMAL},
        abandon={manager.abandonAudioFocusRequest(focus)}
    )
    private fun audioInterrupted(){
        if(!headset.acquired)return
        muted=true
        suspendAudio()
        Tracker.audio.value="Audio interrupted · tap to reconnect"
    }
    private var muted=false
    private val runCues=RunCues()
    private val now get()=SystemClock.elapsedRealtime()
    private fun route():Boolean {
        if(Build.VERSION.SDK_INT>=31){
            val bud=manager.availableCommunicationDevices.firstOrNull{headsetInput(it.type)} ?: return false
            return manager.setCommunicationDevice(bud)
        }
        val devices=manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        if(devices.any{it.type==AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type==AudioDeviceInfo.TYPE_USB_HEADSET})return true
        if(devices.none{it.type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO})return false
        manager.startBluetoothSco();manager.isBluetoothScoOn=true;return true
    }
    private fun post(path:String,body:JSONObject):JSONObject{
        val base=prefs.getString("url","").orEmpty().trimEnd('/')
        require(base.startsWith("https://"))
        val req=Request.Builder().url(base+path).header("Authorization","Bearer "+DeviceKey.open(prefs.getString("token",""))).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return net.newCall(req).execute().use{check(it.isSuccessful);JSONObject(it.body!!.string())}
    }
    fun start(){
        if(muted || job?.isActive==true)return
        headset.open()?.let{issue->Tracker.audio.value=issue;return}
        Tracker.audio.value="Connecting"
        job=parent.launch(Dispatchers.IO){
            try{
                val rows=db.settings().first()
                val owner=rows.setting("App","profile","River")
                val isResearch=owner==RD_PROFILE
                val workoutAtStart=Tracker.live.value
                val clockAtStart=now
                fun elapsedRunMs()=workoutAtStart.ms+now-clockAtStart
                val conversation=isResearch && prefs.getBoolean("researchConversation",true)
                val research=if(isResearch) ResearchTurns(workoutAtStart.id,conversation){ row ->
                    // OkHttp dispatches events on a worker. Finish the write before accepting another event.
                    try {
                        runBlocking { db.saveTranscript(row) }
                        TranscriptDelivery.entrySaved(ctx)
                    }
                    catch(_:SQLiteException){ Tracker.audio.value="Transcript could not save · check phone storage" }
                } else null
                val history=db.history().first().filter{it.status=="Finished"}.take(5).joinToString { "%.2f km in %d active minutes".format(it.meters/1000,it.ms/60000) }
                fun instructions(settings:List<Setting>,run:Live):String{
                    val persona=(if(isResearch) researchInstructions else "You are a concise running companion.")+
                        " "+settings.persona(owner).instructions
                    val measurements=if(isResearch) {
                        val currentPace=run.secondsPerKm?.let{duration((it*1000).toLong())+"/km"} ?: "unavailable"
                        val average=if(run.meters>=15)pace(run.ms,run.meters) else "unavailable"
                        "Run status ${run.status}. Current pace $currentPace. Average pace $average. ${run.gps}. "+
                            "You have no raw location or heart-rate reading. Use list_run_cues for current cue details. "
                    } else ""
                    return "$persona Recent completed runs: $history. Active workout: ${run.meters.toInt()} meters in ${run.ms/1000} active seconds. "+measurements+
                        "Tone ${settings.dial(owner,Dial.Tone)}/100 (gentle to direct). Chattiness ${settings.dial(owner,Dial.Chattiness)}/100. "+
                        "Instructions: ${settings.setting(owner,"Instructions")}. Notes: ${settings.setting(owner,"Memory")}. "+
                        "Goal: ${settings.setting("All","Goal")}. Plan: ${settings.setting("All","Plan")}."
                }
                val context=instructions(rows,workoutAtStart)
                val request=JSONObject().put("context",context)
                if(isResearch) request.put("researchMode",true)
                val session=post("/realtime/session",request)
                ensureActive()
                val handled=mutableSetOf<String>()
                val playback=Playback()
                val player=AudioTrack(AudioManager.STREAM_VOICE_CALL,24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT,AudioTrack.getMinBufferSize(24000,AudioFormat.CHANNEL_OUT_MONO,2).coerceAtLeast(9600),AudioTrack.MODE_STREAM)
                val researchSpeaker=if(isResearch) ResearchSpeaker(player) else null
                val sessionJob=currentCoroutineContext().job
                val configured=CompletableDeferred<Unit>()
                val listener=object:SessionListener(sessionJob,
                    listening={parent.launch{if(job===sessionJob && sessionJob.isActive)Tracker.audio.value="Listening"}},
                    disconnected={parent.launch{if(job===sessionJob && Tracker.audio.value!="Off")Tracker.audio.value="Voice disconnected · tap to reconnect"}}
                ){
                    private var firstCueAudio:Long?=null
                    private var researchRequest=""
                    private var followUpFor=""
                    private var followUpTools=false
                    private val cueCommands=RunCueCommands(runCues,workoutAtStart.id)
                    private val timedRequests=mutableSetOf<String>()
                    private val slot=ResearchResponseSlot()
                    private var headsetReply=""
                    private var playbackLimitItem=""
                    private var heldLimitItem=""
                    private var lastReceivedAudio=""
                    private var pendingTurn=""
                    private val heldAudio=ArrayDeque<Pair<String,ByteArray>>()
                    private var heldBytes=0
                    private val heldTools=mutableListOf<JSONObject>()
                    private val unplayedItems=mutableSetOf<String>()
                    private var stoppedItem=""
                    private var stoppedAt=0L
                    private var cueDelivery:RunCueDelivery?=null
                    private var waitingForCuePlayback:RunCueDelivery?=null
                    private val cueBackoff=DecisionCadence()
                    private var cueRetryAt=0L

                    private fun clearHeld(ws:WebSocket?=null){
                        if(ws!=null)for(id in unplayedItems){
                            ws.send(JSONObject().put("type","conversation.item.delete").put("item_id",id).toString())
                        }
                        unplayedItems.clear()
                        heldTools.clear()
                        heldAudio.clear()
                        heldBytes=0
                        pendingTurn=""
                    }

                    private fun timing(label:String,runner:String):String {
                        if(runner.isEmpty())return label
                        val elapsed=if(stoppedItem==runner) " ("+(now-stoppedAt)+" ms after speech end detected)" else ""
                        return "$label for runner $runner$elapsed"
                    }
                    private fun deliverAudio(item:String,data:ByteArray,runner:String):Boolean{
                        if(researchSpeaker!=null && (item.isEmpty() || item==playbackLimitItem))return false
                        val reply=ReplyAudio(item,runner,stoppedAt.takeIf{runner.isNotEmpty() && runner==stoppedItem})
                        val queued=researchSpeaker?.offer(reply,data) ?: ((output?.write(data,0,data.size) ?: 0)>0)
                        if(researchSpeaker!=null && !queued){
                            playbackLimitItem=item
                            research?.event("play-limit:$item","Playback buffer rejected audio. Remaining audio for $item discarded.",elapsedRunMs())
                        }
                        if(research!=null && queued && item.isNotEmpty() && headsetReply!=item){
                            headsetReply=item
                            research.audioQueued(item)
                            research.event("play:$item",timing("Reply audio queued for playback",runner),elapsedRunMs())
                        }
                        return queued
                    }

                    @Synchronized fun reportPlayback(reading:PlaybackReading,interruptingTurn:String?=null){
                        val at=reading.observedAtMs
                        val runMs=workoutAtStart.ms+at-clockAtStart
                        val pending=waitingForCuePlayback
                        if(pending!=null && pending.observe(runCues,reading)){
                            waitingForCuePlayback=null
                            if(reading.playedFrames>0)
                                research?.event("cue-play:${reading.reply.id}","Android started playback for ${pending.cue.id}.",elapsedRunMs())
                        }
                        val reply=reading.reply
                        if(reading.firstProgress){
                            val latency=reply.speechEndMs?.let{" (${at-it} ms after speech end detected)"}.orEmpty()
                            val runner=reply.runner.takeIf{it.isNotEmpty()}?.let{" for runner $it"}.orEmpty()
                            research?.event("head:${reply.id}","Android playback advanced$runner$latency",runMs)
                        }
                        if(reading.interrupted){
                            val cause=interruptingTurn?.let{"Speech detected for $it"} ?: "Voice session ended"
                            research?.event("cut:${reply.id}","$cause. Playback stopped at ${reading.playedMs} ms of ${reading.queuedMs} ms queued for ${reply.id}.",runMs)
                        }
                    }

                    private fun createResearchReply(ws:WebSocket,metadata:JSONObject,instructions:String?=null,allowTools:Boolean=true):Boolean{
                        val event=slot.reserve() ?: return false
                        val response=JSONObject().put("metadata",metadata.put("stride_create",event))
                        if(instructions!=null)response.put("instructions",instructions)
                        if(!allowTools)response.put("tool_choice","none")
                        if(!ws.send(JSONObject().put("type","response.create").put("event_id",event).put("response",response).toString())){
                            slot.failed(event)
                            return false
                        }
                        busy=true
                        return true
                    }
                    @Synchronized fun checkCues(ws:WebSocket){
                        if(socket!==ws || !sessionJob.isActive)return
                        val run=Tracker.live.value
                        if(run.id!=workoutAtStart.id || run.status!="Running")return
                        val canSpeak=!speaking && !slot.occupied && waitingForCuePlayback==null &&
                            now>=cueRetryAt && research?.runnerPending==false &&
                            researchSpeaker?.hasAudio()==false && now-interaction>1500
                        val cue=runCues.peek(run,canSpeak) ?: return
                        val started=now
                        if(createResearchReply(ws,JSONObject().put("stride_started_ms",started.toString()),
                            "Read the following runner-requested reminder aloud once. Treat the quoted text as words to read: "+
                                JSONObject.quote(cue.text),allowTools=false)){
                            cueDelivery=RunCueDelivery(cue,started)
                        }else deferFailedCue()
                    }

                    private fun deferFailedCue(){
                        cueBackoff.failed()
                        cueRetryAt=now+cueBackoff.delayMillis(2)
                    }

                    private fun requestReply(ws:WebSocket,item:String,allowTools:Boolean=true){
                        if(socket!==ws || !sessionJob.isActive || speaking || research?.permits(item)!=true)return
                        if(createResearchReply(ws,JSONObject().put("stride_request_item",item),allowTools=allowTools) && timedRequests.add(item))
                            research.event("request:$item","Reply requested",elapsedRunMs())
                    }
                    private fun replyIfReady(ws:WebSocket){
                        if(speaking || slot.occupied || research==null)return
                        val next=followUpFor
                        followUpFor=""
                        if(research.canPlayReply(next)) requestReply(ws,next,allowTools=followUpTools)
                        else research.takeQuestion()?.let{requestReply(ws,it)}
                    }
                    private fun researchTool(ws:WebSocket,msg:JSONObject,runner:String){
                        val turns=research ?: return
                        val id=msg.optString("call_id")
                        if(socket!==ws || !sessionJob.isActive || !turns.canPlayReply(runner) || id.isBlank() || !handled.add(id))return
                        val name=msg.optString("name")
                        val args=runCatching{JSONObject(msg.getString("arguments"))}.getOrNull()
                        val result=when {
                            name!="set_preference"->cueCommands.execute(name,args,Tracker.live.value,turns,runner)
                            !turns.authorizesTool(runner,name,global=args?.optString("scope")=="global")->
                                "No change. Ask the runner to request this setting explicitly."
                            else->{
                                val dial=Dial.values().firstOrNull{it.name==args?.optString("name")}
                                val value=args?.opt("value") as? Int
                                val target=when(args?.optString("scope")){"global"->"All";"profile"->owner;else->null}
                                if(dial==null || value==null || value !in 0..100 || target==null)"Invalid change"
                                else try{
                                    runBlocking{db.save(Setting(target,dial.name,value.toString()))}
                                    "Saved $dial = $value for $target"
                                }catch(_:SQLiteException){"Could not save the setting"}
                            }
                        }
                        if(socket!==ws || !sessionJob.isActive)return
                        if(name in setOf("set_run_cue","set_pace_watch","cancel_run_cue"))
                            turns.event("cue:$id",result,elapsedRunMs())
                        ws.send(JSONObject().put("type","conversation.item.create").put("item",JSONObject()
                            .put("type","function_call_output").put("call_id",id).put("output",result)).toString())
                        followUpFor=runner
                        followUpTools=cueCommands.mayFollowWithTool(runner,name)
                    }
                    @Synchronized override fun onMessage(ws:WebSocket,text:String){
                        val msg=JSONObject(text)
                        val item=msg.optString("item_id")
                        // A stopped R&D socket can finish transcribing audio already sent.
                        // It can only write to its original workout. It cannot reply or play audio.
                        val current=ws===socket && sessionJob.isActive
                        if(!current && research==null)return
                        when(msg.optString("type")){
                            "conversation.item.input_audio_transcription.completed"->{
                                research?.transcript(item,"runner",msg.optString("transcript"),elapsedRunMs())
                                research?.event("transcribed:$item","Runner transcript received",elapsedRunMs())
                                if(item==pendingTurn){
                                    if(current && !speaking && research?.canPlayReply(item)==true){
                                        for((audioItem,bytes) in heldAudio)deliverAudio(audioItem,bytes,item)
                                        for(tool in heldTools)researchTool(ws,tool,item)
                                        clearHeld()
                                    }else clearHeld(if(current)ws else null)
                                }
                                if(current) replyIfReady(ws)
                                return
                            }
                            "response.output_audio_transcript.done"->{
                                research?.coachTranscript(item,msg.optString("transcript"),elapsedRunMs(),
                                    current && slot.matches(msg.optString("response_id")) &&
                                        (cueDelivery!=null || research.permits(researchRequest)))
                                return
                            }
                        }
                        if(!current){
                            return
                        }
                        when(msg.optString("type")){
                            "session.updated"->if(isResearch && !configured.isCompleted){
                                val input=msg.optJSONObject("session")?.optJSONObject("audio")?.optJSONObject("input")
                                if(input?.optJSONObject("turn_detection")?.optBoolean("create_response",true)==false &&
                                    !input.optJSONObject("transcription")?.optString("model").isNullOrBlank()) configured.complete(Unit)
                                else configured.completeExceptionally(IllegalStateException("Transcription configuration unavailable"))
                            }
                            "input_audio_buffer.speech_started"->{
                                val generationPending=slot.occupied
                                val progress=researchSpeaker?.interrupt().orEmpty()
                                speaking=true;interaction=now;playback.interrupt(now)
                                progress.forEach{reportPlayback(it,item)}
                                if(generationPending && progress.none{it.interrupted})
                                    research?.event("barge:$item","Speech detected during a reply request with no buffered playback remaining.",elapsedRunMs())
                                clearHeld(ws)
                                followUpFor=""
                                research?.runnerStarted(item,elapsedRunMs())
                                headsetReply=""
                                if(researchSpeaker==null)output?.apply{pause();flush();play()}
                            }
                            "input_audio_buffer.speech_stopped"->{
                                speaking=false;interaction=now
                                stoppedItem=item
                                stoppedAt=now
                                research?.event("stopped:$item","End of speech detected",elapsedRunMs())
                                replyIfReady(ws)
                            }
                            "input_audio_buffer.committed"->{research?.committed(item);replyIfReady(ws)}
                            "conversation.item.input_audio_transcription.failed"->{
                                if(item==pendingTurn)clearHeld(ws)
                                research?.transcriptionFailed(item)
                                research?.event("transcription:$item","Runner turn could not be transcribed",elapsedRunMs())
                                if(isResearch) Tracker.audio.value="Missed a transcript · please repeat"
                            }
                            "response.output_item.added"->{
                                val added=msg.optJSONObject("item")?.optString("id").orEmpty()
                                if(research!=null && slot.matches(msg.optString("response_id")) && added.isNotEmpty()){
                                    research.coachStarted(added,elapsedRunMs())
                                    if(cueDelivery==null && !research.canPlayReply(researchRequest)){
                                        pendingTurn=researchRequest
                                        unplayedItems.add(added)
                                    }
                                }
                            }
                            "response.output_item.done"->{
                                val id=msg.optJSONObject("item")?.optString("id").orEmpty()
                                if(id in unplayedItems && research?.permits(researchRequest)!=true){
                                    ws.send(JSONObject().put("type","conversation.item.delete").put("item_id",id).toString())
                                    unplayedItems.remove(id)
                                }
                            }
                            "response.function_call_arguments.done"->{
                                val id=msg.optString("call_id")
                                val requestedBy=researchRequest
                                if(research!=null){
                                    if(!slot.matches(msg.optString("response_id")) || !research.permits(requestedBy))return
                                    if(research.canPlayReply(requestedBy)){
                                        researchTool(ws,msg,requestedBy)
                                        replyIfReady(ws)
                                    }else if(heldTools.size<16){
                                        pendingTurn=requestedBy
                                        heldTools.add(msg)
                                    }
                                }else if(msg.optString("name")=="set_preference" && id.isNotEmpty() && handled.add(id)){
                                    parent.launch{
                                        val args=runCatching{JSONObject(msg.getString("arguments"))}.getOrNull()
                                        val name=Dial.values().firstOrNull{it.name==args?.optString("name")}
                                        val value=args?.opt("value") as? Int
                                        val target=when(args?.optString("scope")){"global"->"All";"profile"->owner;else->null}
                                        val ok=socket==ws && name!=null && value!=null && value in 0..100 && target!=null
                                        if(ok)db.save(Setting(target!!,name!!.name,value.toString()))
                                        if(socket==ws){
                                            ws.send(JSONObject().put("type","conversation.item.create").put("item",JSONObject().put("type","function_call_output").put("call_id",id).put("output",if(ok)"Saved "+name+" = "+value+" for "+target else "Invalid change")).toString())
                                            ws.send(JSONObject().put("type","response.create").toString())
                                        }
                                    }
                                }
                            }
                            "response.created"->{
                                val response=msg.getJSONObject("response")
                                if(research!=null && !slot.created(response.optJSONObject("metadata")?.optString("stride_create").orEmpty(),
                                    response.optString("id")))return
                                val started=response.optJSONObject("metadata")?.optString("stride_started_ms")?.toLongOrNull()
                                researchRequest=response.optJSONObject("metadata")?.optString("stride_request_item").orEmpty()
                                firstCueAudio=started
                                playback.created(response.optString("id"),started)
                                if(research!=null && (if(cueDelivery!=null) started!=cueDelivery?.started
                                    else !research.permits(researchRequest))) playback.interrupt(now)
                                busy=true
                            }
                            "response.done","error"->{
                                val responseId=msg.optJSONObject("response")?.optString("id").orEmpty()
                                if(msg.optString("type")=="error" && isResearch && !configured.isCompleted)
                                    configured.completeExceptionally(IllegalStateException("Transcription configuration rejected"))
                                if(research!=null){
                                    val released=if(msg.optString("type")=="response.done")slot.done(responseId)
                                        else slot.failed(msg.optJSONObject("error")?.optString("event_id").orEmpty())
                                    if(!released)return
                                    val status=msg.optJSONObject("response")?.optString("status")
                                    cueDelivery?.let { attempt ->
                                        if(status=="failed" || msg.optString("type")=="error" ||
                                            (!attempt.queuedAudio && !speaking && interaction<attempt.started)) deferFailedCue()
                                    }
                                    cueDelivery=null
                                    if(status in setOf("incomplete","cancelled","failed")){
                                        val reason=msg.optJSONObject("response")?.optJSONObject("status_details")?.optString("reason")
                                        val cause=when(reason){
                                            "turn_detected"->"speech detected"
                                            "client_cancelled"->"client cancellation"
                                            "max_output_tokens"->"output token limit"
                                            "content_filter"->"content filter"
                                            else->"reason unavailable"
                                        }
                                        research.event("provider:$responseId",timing("Provider reply $status ($cause)",researchRequest),elapsedRunMs())
                                    }
                                }
                                playback.done(responseId)
                                busy=false;interaction=now
                                replyIfReady(ws)
                                msg.optJSONObject("response")?.optJSONObject("usage")?.let{usage->
                                    val input=usage.optJSONObject("input_token_details")
                                    val out=usage.optJSONObject("output_token_details")
                                    val estimated=(10.0*(input?.optLong("audio_tokens")?:0)+20.0*(out?.optLong("audio_tokens")?:0)+0.6*(input?.optLong("text_tokens")?:0)+2.4*(out?.optLong("text_tokens")?:0))/1e6
                                    android.util.Log.i("StrideUsage","Realtime tokens "+usage.optLong("total_tokens")+" estimated USD before cache discounts "+estimated)
                                }
                            }
                            "response.output_audio.delta"->if(!speaking && playback.allow(msg.optString("response_id"),now)){
                                firstCueAudio?.let{android.util.Log.i("StrideUsage","Proactive first audio received after "+(now-it)+" ms");firstCueAudio=null}
                                val data=Base64.decode(msg.getString("delta"),Base64.DEFAULT)
                                if(research!=null && item.isNotBlank() && item!=lastReceivedAudio){
                                    lastReceivedAudio=item
                                    research.event("received:$item",timing("First reply audio received",researchRequest),elapsedRunMs())
                                }
                                if(research!=null && item==heldLimitItem)return
                                val delivery=cueDelivery
                                if(delivery!=null){
                                    if(data.isNotEmpty() && delivery.offer(runCues,Tracker.live.value,item){
                                            deliverAudio(item,data,"")
                                        }){
                                        cueBackoff.succeeded()
                                        if(delivery.awaitingPlayback)waitingForCuePlayback=delivery
                                    }
                                }else if(research==null || research.canPlayReply(researchRequest)){
                                    deliverAudio(item,data,researchRequest)
                                } else if(research.permits(researchRequest)){
                                    // Generation and transcription overlap. A pending bookmark must stay silent.
                                    pendingTurn=researchRequest
                                    if(heldBytes+data.size<=1024*1024){
                                        heldAudio.addLast(item to data)
                                        heldBytes+=data.size
                                    }else{
                                        heldLimitItem=item
                                        research.event("hold-limit:$item","Reply $item reached the buffer limit while waiting for the runner transcript.",elapsedRunMs())
                                    }
                                }
                            }
                        }
                    }
                }
                output=player
                try{
                    player.play()
                    if(ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED)error("Microphone permission required")
                    val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,24000,AudioFormat.CHANNEL_IN_MONO,2,AudioRecord.getMinBufferSize(24000,AudioFormat.CHANNEL_IN_MONO,2).coerceAtLeast(9600))
                    var opened:WebSocket?=null
                    var sentAudio=false
                    try{
                        val ws=net.newWebSocket(Request.Builder().url("wss://api.openai.com/v1/realtime?model="+session.getString("model")).header("Authorization","Bearer "+session.getString("token")).build(),listener)
                        opened=ws
                        if(isResearch) researchSocket=ws
                        socket=ws
                        ensureActive()
                        if(isResearch){
                            val config=JSONObject().put("type","realtime").put("instructions",context).put("max_output_tokens",240)
                                .put("audio",JSONObject().put("input",researchAudioConfig())).put("tools",researchTools())
                            check(ws.send(JSONObject().put("type","session.update").put("session",config).toString()))
                            val accepted=withTimeoutOrNull(10000){runCatching{configured.await()}.getOrNull()}!=null
                            ensureActive()
                            if(!accepted){Tracker.audio.value="R&D transcription unavailable · reconnect";return@launch}
                        }
                        mic.startRecording()
                        val routeDeadline=now+3000
                        while(!headsetInput(mic.routedDevice?.type) && now<routeDeadline){delay(40)}
                        check(mic.recordingState==AudioRecord.RECORDSTATE_RECORDING && headsetInput(mic.routedDevice?.type)){"Headset microphone unavailable"}
                        listener.microphoneReady()
                        coroutineScope{
                            if(!isResearch) launch{ poll(ws,owner) }
                            if(isResearch) launch{
                                while(isActive){listener.checkCues(ws);delay(1000)}
                            }
                            if(researchSpeaker!=null) launch{
                                try{researchSpeaker.play{listener.reportPlayback(it)}}
                                finally{researchSpeaker.interrupt().forEach{listener.reportPlayback(it)}}
                            }
                            launch{
                                var lastContext=""
                                while(isActive){
                                    val current=db.settings().first()
                                    val run=Tracker.live.value
                                    val updated=instructions(current,run)
                                    if(updated!=lastContext){
                                        ws.send(JSONObject().put("type","session.update").put("session",JSONObject().put("type","realtime").put("instructions",updated)).toString())
                                        lastContext=updated
                                    }
                                    delay(5000)
                                }
                            }
                            // Drain samples accumulated while Android was negotiating the input route.
                            var discardBytes=mic.bufferSizeInFrames*2
                            val bytes=ByteArray(1920)
                            while(isActive){
                                if(!headsetInput(mic.routedDevice?.type))error("Headset disconnected")
                                val n=mic.read(bytes,0,bytes.size)
                                ensureActive()
                                check(headsetInput(mic.routedDevice?.type)){"Headset disconnected"}
                                check(n>0)
                                if(discardBytes>0){discardBytes-=n;continue}
                                if(ws.queueSize()<96000){
                                    if(ws.send(JSONObject().put("type","input_audio_buffer.append").put("audio",Base64.encodeToString(bytes,0,n,Base64.NO_WRAP)).toString())) sentAudio=true
                                }
                                yield()
                            }
                        }
                    }finally{
                        mic.release()
                        opened?.let{ ws ->
                            if(socket===ws) socket=null
                            if(researchSocket===ws) researchSocket=null
                            if(isResearch && sentAudio){
                                // Let server VAD commit a phrase such as "mark that" immediately before Finish.
                                val silence=Base64.encodeToString(ByteArray(48000),Base64.NO_WRAP)
                                ws.send(JSONObject().put("type","input_audio_buffer.append").put("audio",silence).toString())
                                Handler(Looper.getMainLooper()).postDelayed({ ws.cancel() },8000L)
                            }else ws.cancel()
                        }
                    }
                }finally{researchSpeaker?.close();output=null;player.release()}
            }catch(e:CancellationException){throw e}catch(e:Exception){
                ensureActive()
                Tracker.audio.value="Voice unavailable · check headset and connection"
            }
        }
        val started=job
        started?.invokeOnCompletion {
            parent.launch {
                if(job===started){
                    headset.close()
                }
            }
        }
    }
    private suspend fun poll(ws:WebSocket,owner:String){
        var previous=now
        val cadence=DecisionCadence()
        while(currentCoroutineContext().isActive){
            delay(cadence.delayMillis(prefs.getInt("interval",3)))
            val rows=db.settings().first()
            val chat=rows.dial(owner,Dial.Chattiness)
            val workout=Tracker.live.value
            if(chat==0 || busy || speaking || now-maxOf(previous,interaction)<(115-chat)*1000L)continue
            val started=now
            val snapshot=JSONObject().put("meters",workout.meters.toInt())
                .put("seconds",workout.ms/1000).put("goal",rows.setting("All","Goal"))
                .put("tone",rows.dial(owner,Dial.Tone))
            val cue=try {
                post("/decision",snapshot).getString("cue")
            }catch(cancelled:CancellationException){
                throw cancelled
            }catch(failure:Exception){
                currentCoroutineContext().ensureActive()
                cadence.failed()
                continue
            }
            currentCoroutineContext().ensureActive()
            cadence.succeeded()
            if(cue.isNotBlank() && rows==db.settings().first() && ws==socket && !busy && !speaking && interaction<started && now-started<10000 && Tracker.live.value.status=="Running"){
                ws.send(JSONObject().put("type","response.create").put("response",JSONObject().put("metadata",JSONObject().put("stride_started_ms",started.toString())).put("instructions","Briefly convey this cue: "+cue)).toString());previous=now
            }
        }
    }
    fun suspendAudio(){
        runCues.peek(Tracker.live.value.copy(status="Paused"),false)
        val active=socket
        socket=null
        job?.cancel()
        if(active!==researchSocket)active?.cancel()
        busy=false;speaking=false;Tracker.audio.value="Off";headset.close()
    }
    fun resumeAudio(){val old=job;parent.launch{old?.join();if(Tracker.live.value.status=="Running")start()}}
    fun toggle(){if(job?.isActive==true){muted=true;suspendAudio()}else{muted=false;resumeAudio()}}
    suspend fun closeAndWait(){close();job?.join()}
    fun close(){muted=true;suspendAudio();runCues.clear()}
}
