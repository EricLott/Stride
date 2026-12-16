package run.companion

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteException
import android.location.*
import android.os.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val STALE_FIX_MS=15_000L
data class Live(val id:Long=0,val ms:Long=0,val meters:Double=0.0,val status:String="Ready",val gps:String="Waiting for GPS",val secondsPerKm:Double?=null,val hasVoice:Boolean=false,val checkpointFailed:Boolean=false,val detailIncomplete:Boolean=false, val elapsedMs:Long=ms)
class Tracker:Service(), LocationListener {
    companion object {
        internal val heartRate=MutableStateFlow(HeartRateView())
        internal val routeFix=MutableStateFlow<Location?>(null)
        internal val guidance=MutableStateFlow(RunGuidance())
        internal val standby=MutableStateFlow(false)
        val live=MutableStateFlow(Live()); val audio=MutableStateFlow("Off"); val startError=MutableStateFlow("")
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val gps by lazy{getSystemService(LocationManager::class.java)}
    private var base=0L
    private var since=0L
    private var startedAt=0L
    private var last:Location?=null
    private var lastReliableFixNanos=0L
    private var section=0
    private var coverage=0
    @Volatile private var recordTrack=false
    private val pendingDetails=PendingRunDetails()
    private var nextCheckpoint:Live?=null
    private var checkpointWriter:Job?=null
    private val checkpointLock=Mutex()
    private var finishedId=0L
    private val connection by lazy{getSharedPreferences("connection",MODE_PRIVATE)}
    private val autoPause=AutoPause()
    private var autoPaused=false
    private var pausedAt=0L
    private val trackPreference=SharedPreferences.OnSharedPreferenceChangeListener { prefs,key ->
        if(key=="savePrivateTrack" && !prefs.getBoolean(key,false)){
            recordTrack=false
            pendingDetails.discardLocations()
        }
        if(key=="autoPause" && !prefs.getBoolean(key,false)){
            autoPause.reset()
            if(autoPaused){autoPaused=false;live.value=live.value.copy(gps="Paused")}
        }
    }
    private var providerEnabled=true
    private var enabledAtNanos=0L
    private var voice:Voice?=null
    // Keep the per-run selection even when the saved relay configuration cannot open.
    private var heartEnabled=false
    private var heartReader:FitbitHeartRate?=null
    private var heartJob:Job?=null
    private fun startHeartRate(){
        if(!heartEnabled)return
        val reader=heartReader
        if(reader==null){
            heartRate.value=HeartRateView("Check connection settings")
            return
        }
        val segmentStart=System.currentTimeMillis()
        heartRate.value=HeartRateView.waiting
        heartJob=scope.launch {
            while(isActive){
                heartRate.value=reader.read(segmentStart)
                delay(3000)
            }
        }
    }
    private fun stopHeartRate(paused:Boolean=false){
        heartJob?.cancel()
        heartJob=null
        heartRate.value=if(paused && heartEnabled) HeartRateView("Paused") else HeartRateView()
    }
    private var ticks:Job?=null
    private var closing=false
    private var tts:android.speech.tts.TextToSpeech?=null
    private var speechReady=false
    private val splits=Splits()
    private val clock get()=SystemClock.elapsedRealtime()
    override fun onBind(i:Intent?)=null
    private fun notifyRun():Notification {
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("run","Workout",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,Home::class.java),PendingIntent.FLAG_IMMUTABLE)
        val run=live.value
        if(run.id==0L) return Notification.Builder(this,"run").setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Stride · Ready for a voice start").setContentIntent(open)
            .setContentText("No GPS recording. End voice to disarm.").setOngoing(true).build()
        val action=if(run.status=="Paused")"Resume" else "Pause"
        val control=Intent(this,Tracker::class.java).setAction(action)
            .setData(android.net.Uri.parse("stride://workout/"+run.id))
            .putExtra("workout",run.id)
        val pending=PendingIntent.getService(this,0,control,PendingIntent.FLAG_IMMUTABLE)
        val button=Notification.Action.Builder(null,action,pending).build()
        val builder=Notification.Builder(this,"run").setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Stride · "+run.status).setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
        if(!closing)builder.addAction(button)
        val summary=if(run.status=="Save failed") "Open Stride to retry saving your run"
            else "%.2f km · %d min".format(run.meters/1000,run.ms/60000)
        return builder.setContentText(summary).build()
    }
    private fun refreshNotification(){getSystemService(NotificationManager::class.java).notify(1,notifyRun())}
    // All queue mutations run on the service main thread. A failed transaction leaves its batch queued.
    private suspend fun persist(snapshot:Live,finished:Boolean) {
        val batch=pendingDetails.batch(snapshot.ms)
        val workout=Workout(snapshot.id,snapshot.ms,snapshot.meters,if(finished)"Finished" else snapshot.status)
        withContext(Dispatchers.IO){checkpointLock.withLock {
            if(finishedId==workout.id)return@withLock
            Data.of(this@Tracker).writeTrackerBatch(workout,finished,batch){
                recordTrack && connection.getBoolean("savePrivateTrack",false)
            }
            if(finished)finishedId=workout.id
        }}
        pendingDetails.committed(batch)
    }
    private fun checkpoint(){
        nextCheckpoint=live.value
        if(checkpointWriter?.isActive==true)return
        val writer=scope.launch(start=CoroutineStart.LAZY) {
            while(!closing){
                val snapshot=nextCheckpoint ?: break
                nextCheckpoint=null
                val failed=try {
                    persist(snapshot,false)
                    false
                } catch(e:SQLiteException) {
                    true
                }
                val current=live.value
                if(!closing && current.id==snapshot.id && current.checkpointFailed!=failed)
                    live.value=current.copy(checkpointFailed=failed)
            }
        }
        checkpointWriter=writer
        writer.start()
    }
    private fun saveFinishedRun(){
        val snapshot=live.value
        live.value=snapshot.copy(status="Saving",checkpointFailed=false)
        refreshNotification()
        scope.launch {
            try {
                persist(snapshot,true)
            } catch(e:SQLiteException) {
                live.value=live.value.copy(status="Save failed")
                refreshNotification()
                return@launch
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int {
        if(i?.action in setOf("Start","Pause","Resume","End","Standby","Disarm","RetrySave","Mute","ReleaseVoice"))
            RdTelemetry.event(this,"tracker",i?.action.orEmpty())
        if(i?.hasExtra("workout")==true && i.getLongExtra("workout",-1L)!=live.value.id){
            if(live.value.id==0L)stopSelf(startId)
            return START_NOT_STICKY
        }
        if(closing){
            if(i?.action=="RetrySave" && live.value.status=="Save failed")saveFinishedRun()
            return START_NOT_STICKY
        }
        when(i?.action){
            "Standby" -> if(live.value.id==0L){
                val config=CoachService.state.value
                if(!config.active || !config.access.handsFree || !config.access.training) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                try {
                    if(Build.VERSION.SDK_INT>=30) startForeground(1,notifyRun(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                    else startForeground(1,notifyRun())
                    standby.value=true
                } catch (_:SecurityException) { return rejectStart("Open Stride and allow precise location.") }
            }
            "Disarm" -> if(live.value.id==0L && !CoachService.state.value.active) {
                standby.value=false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            "Start" -> if(live.value.id==0L){
                standby.value=false
                startError.value=""
                if(checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
                    return rejectStart("Enable precise location, then tap Start run again.")
                }
                if(!gps.isProviderEnabled(LocationManager.GPS_PROVIDER)){
                    return rejectStart("Turn on device location, then tap Start run again.")
                }
                val mic=i.getBooleanExtra("voice",false) && !CoachService.state.value.active &&
                    checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)==android.content.pm.PackageManager.PERMISSION_GRANTED
                guidance.value=RunGuidance(connection.getInt("interval",3).coerceIn(1,10))
                live.value=Live(id=System.currentTimeMillis(),status="Running",hasVoice=mic)
                try{
                    if(Build.VERSION.SDK_INT>=30)startForeground(1,notifyRun(),ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or (if(mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)) else startForeground(1,notifyRun())
                    gps.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000,0f,this)
                }catch(e:SecurityException){
                    return rejectStart("Open Stride and check location and microphone permissions, then retry.")
                }catch(e:IllegalArgumentException){
                    return rejectStart("GPS is unavailable. Check device location and retry.")
                }
                val prefs=getSharedPreferences("connection",0)
                recordTrack=prefs.getBoolean("savePrivateTrack",false)
                prefs.registerOnSharedPreferenceChangeListener(trackPreference)
                heartEnabled=prefs.getBoolean("fitbitHeartRate",false)
                if(heartEnabled){
                    val address=prefs.getString("url","").orEmpty()
                    val token=DeviceKey.open(prefs.getString("token",""))
                    heartReader=runCatching{FitbitHeartRate(address,token)}.getOrNull()
                    startHeartRate()
                }
                since=clock
                startedAt=since
                if(mic)voice=Voice(this,scope).also{it.start()}
                else if(!CoachService.state.value.active && getSharedPreferences("connection",0).getBoolean("splits",false)){
                    tts=android.speech.tts.TextToSpeech(this){speechReady=it==android.speech.tts.TextToSpeech.SUCCESS}
                }
                ticks=scope.launch { var n=0; while(isActive){
                    update()
                    if(n++%5==0){
                        checkpoint()
                        refreshNotification()
                        val sample=live.value
                        RdTelemetry.metric(this@Tracker,"active_seconds",sample.ms/1000)
                        RdTelemetry.metric(this@Tracker,"elapsed_seconds",sample.elapsedMs/1000)
                        RdTelemetry.metric(this@Tracker,"run_meters",sample.meters.toLong())
                        sample.secondsPerKm?.let{RdTelemetry.metric(this@Tracker,"pace_seconds_km",it.toLong())}
                    }
                    delay(1000)
                } }
            }
            "Pause" -> pauseRun(false)
            "Resume" -> resumeRun()
            "Profile" -> {voice?.suspendAudio();if(live.value.status=="Running")voice?.resumeAudio()}
            "Mute" -> voice?.toggle()
            "ReleaseVoice" -> {
                val old=voice
                voice=null
                tts?.stop()
                scope.launch {
                    old?.closeAndWait()
                    live.value=live.value.copy(hasVoice=false)
                }
            }
            "End" -> if(live.value.id!=0L){
                closing=true
                guidance.value.clear()
                routeFix.value=null
                update()
                ticks?.cancel()
                gps.removeUpdates(this)
                tts?.stop()
                stopHeartRate()
                voice?.close()
                voice=null
                saveFinishedRun()
            }
        }
        return START_NOT_STICKY
    }
    private fun pauseRun(automatic:Boolean){
        if(!automatic){
            autoPause.reset()
            if(autoPaused){autoPaused=false;live.value=live.value.copy(gps="Paused")}
        }
        if(live.value.status!="Running")return
        update()
        base=live.value.ms
        pausedAt=clock
        last=null
        section++
        routeFix.value=null
        autoPaused=automatic
        live.value=live.value.copy(status="Paused",secondsPerKm=null,gps=if(automatic)"Auto-paused · move or tap Resume" else "Paused")
        guidance.value.next(live.value)
        voice?.suspendAudio();stopHeartRate(paused=true);tts?.stop();checkpoint();refreshNotification()
    }
    private fun resumeRun(){
        if(live.value.status!="Paused")return
        autoPause.reset()
        autoPaused=false
        since=clock
        last=null
        if(!providerEnabled)coverage++
        live.value=live.value.copy(status="Running",gps="Waiting for GPS",elapsedMs=clock-startedAt)
        voice?.resumeAudio();startHeartRate();checkpoint();refreshNotification()
    }
    private fun rejectStart(reason:String):Int{
        startError.value=reason
        live.value=Live()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }
    private fun update(){if(live.value.status=="Running"){
        val stale=last?.let{clock-it.elapsedRealtimeNanos/1000000>STALE_FIX_MS}==true
        if(clock-lastReliableFixNanos/1_000_000>STALE_FIX_MS)routeFix.value=null
        val snapshot=live.value.copy(ms=base+clock-since, elapsedMs=clock-startedAt)
        live.value=if(stale)snapshot.copy(secondsPerKm=null,gps="Waiting for movement or GPS") else snapshot
    }else if(live.value.status=="Paused"){
        live.value=live.value.copy(elapsedMs=clock-startedAt)
    }}
    override fun onLocationChanged(loc:Location){
        if(!providerEnabled || loc.elapsedRealtimeNanos<enabledAtNanos)return
        if(closing || (live.value.status!="Running" && !autoPaused) || !loc.hasAccuracy() || loc.accuracy !in 0f..35f ||
            loc.latitude !in -90.0..90.0 || loc.longitude !in -180.0..180.0 ||
            clock-loc.elapsedRealtimeNanos/1000000 !in 0..10000)return
        // A fix buffered during a pause must never become the next segment baseline.
        if(loc.elapsedRealtimeNanos/1000000 < since)return
        if(last!=null && loc.elapsedRealtimeNanos<lastReliableFixNanos)return
        if(autoPaused && loc.elapsedRealtimeNanos/1000000<pausedAt)return
        if(connection.getBoolean("autoPause",false)){
            // Delayed or batched fixes still support distance, but cannot operate the live controls.
            if(clock-loc.elapsedRealtimeNanos/1000000>3000)autoPause.reset()
            else if(autoPause.shouldChange(loc,autoPaused)){
                if(autoPaused)resumeRun() else pauseRun(true)
                return
            }
        }
        if(live.value.status!="Running")return
        val atMs=base+loc.elapsedRealtimeNanos/1000000-since
        var segment:RunSegment?=null
        val p=last
        if(p!=null){
            val dt=(loc.elapsedRealtimeNanos-p.elapsedRealtimeNanos)/1e9
            if(dt<=0)return
            val d=p.distanceTo(loc)
            if(!d.isFinite())return
            val lostSignal=loc.elapsedRealtimeNanos-lastReliableFixNanos>STALE_FIX_MS*1_000_000L
            val canJoin=!lostSignal && dt<=20
            if(canJoin && d/dt>12)return
            if(canJoin && d<3){
                lastReliableFixNanos=loc.elapsedRealtimeNanos
                routeFix.value=Location(loc)
                return
            }
            if(canJoin){
                val current=1000*dt/d
                val smooth=live.value.secondsPerKm?.let{0.7*it+0.3*current} ?: current
                val before=live.value.meters
                val after=before+d
                segment=RunSegment(live.value.id,atMs,base+p.elapsedRealtimeNanos/1000000-since,before,after,section,coverage)
                val sample = live.value.copy(meters=after,secondsPerKm=smooth)
                guidance.value.race.recordFix(sample.copy(ms=atMs,elapsedMs=loc.elapsedRealtimeNanos/1000000-startedAt))
                live.value=sample
                val split=splits.crossing(before,after,base+p.elapsedRealtimeNanos/1000000-since,
                    base+loc.elapsedRealtimeNanos/1000000-since)
                if(split!=null && speechReady && !CoachService.state.value.active)tts?.speak(split,android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"split-"+(after/1000).toInt())
            }else {
                section++
                if(lostSignal)coverage++
                live.value=live.value.copy(secondsPerKm=null)
            }
        }
        lastReliableFixNanos=loc.elapsedRealtimeNanos
        routeFix.value=Location(loc)
        val point=if(recordTrack && connection.getBoolean("savePrivateTrack",false)){
            val altitude=loc.altitude.takeIf{loc.hasAltitude() && it.isFinite() && loc.hasVerticalAccuracy() &&
                loc.verticalAccuracyMeters in 0f..15f}
            LocalTrackPoint(live.value.id,atMs,section,loc.latitude,loc.longitude,altitude)
        }else null
        if(!pendingDetails.add(segment,point) && !live.value.detailIncomplete)
            live.value=live.value.copy(detailIncomplete=true)
        last=loc;live.value=live.value.copy(gps="GPS ±%.0f m".format(loc.accuracy))
    }
    override fun onProviderDisabled(provider:String){
        if(provider!=LocationManager.GPS_PROVIDER)return
        providerEnabled=false
        autoPause.reset()
        if(last!=null && live.value.status=="Running"){section++;coverage++}
        routeFix.value=null
        last=null
        live.value=live.value.copy(gps="GPS disabled",secondsPerKm=null)
    }
    override fun onProviderEnabled(provider:String){
        if(provider!=LocationManager.GPS_PROVIDER || providerEnabled)return
        providerEnabled=true
        enabledAtNanos=SystemClock.elapsedRealtimeNanos()
        last=null
        live.value=live.value.copy(gps="Waiting for GPS",secondsPerKm=null)
    }
    @Deprecated("legacy") override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?){}
    override fun onDestroy(){standby.value=false;guidance.value.clear();connection.unregisterOnSharedPreferenceChangeListener(trackPreference);routeFix.value=null;stopHeartRate();tts?.shutdown();gps.removeUpdates(this);voice?.close();scope.cancel();live.value=Live();super.onDestroy()}
}
