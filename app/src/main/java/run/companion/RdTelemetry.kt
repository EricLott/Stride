package run.companion

import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class RdAccess(val target:String="",val activity:String="",val turns:String=""){
    val grants get()=listOf(activity,turns).filter{it.isNotBlank()}
}

internal object RdTelemetry {
    private const val jobId=0x53545203
    private val session=UUID.randomUUID().toString()
    private val scope=CoroutineScope(Dispatchers.IO+SupervisorJob())
    private val pending=Channel<Context>(Channel.CONFLATED)
    private val write=Mutex()
    private val delivery=Mutex()
    private var database:RdDatabase?=null
    private val network=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(18,TimeUnit.SECONDS).build()
    @Volatile private var active:Call?=null
    @Volatile private var retryAfter=0L
    val status=MutableStateFlow("")
    @Volatile private var version:String?=null
    private fun prefs(context:Context)=context.getSharedPreferences("connection",0)
    @Synchronized private fun queue(context:Context):RdQueue {
        val db=database ?: Room.databaseBuilder(context.applicationContext,RdDatabase::class.java,"rd-queue.db")
            .build().also{database=it}
        return db.queue()
    }

    init {
        scope.launch {
            for(context in pending){
                delay(4000)
                if(SystemClock.elapsedRealtime()>=retryAfter)flush(context)
            }
        }
    }

    fun access(context:Context):RdAccess {
        if(context.packageName!="run.companion.research")return RdAccess()
        val saved=prefs(context)
        val target=TranscriptDelivery.destination(saved.getString("url","").orEmpty()) ?: return RdAccess()
        if(saved.getString("token","").isNullOrBlank())return RdAccess()
        if(saved.getString("rdTarget","")!=target)return RdAccess(target)
        return RdAccess(target,saved.getString("rdActivity","").orEmpty(),saved.getString("rdTurns","").orEmpty())
    }

    // Each opt-in gets a new grant ID. Old rows can never follow a changed destination or a later opt-in.
    fun change(context:Context,prior:RdAccess,turns:Boolean,on:Boolean):RdAccess {
        if(prior!=access(context) || prior.target.isEmpty())return access(context)
        val grant=if(on)UUID.randomUUID().toString() else ""
        prefs(context).edit().putString("rdTarget",prior.target)
            .putString("rdTurns",if(turns)grant else prior.turns)
            .putString("rdActivity",if(turns)prior.activity else grant).apply()
        start(context)
        return access(context)
    }

    fun start(context:Context) {
        if(context.packageName!="run.companion.research")return
        val app=context.applicationContext
        val saved=prefs(app)
        if(!saved.contains("rdTarget"))return
        active?.cancel()
        retryAfter=0
        status.value=""
        val permissions=access(app)
        if(saved.getString("rdTarget","")!=permissions.target)
            saved.edit().remove("rdTurns").remove("rdActivity").putString("rdTarget","").apply()
        val jobs=app.getSystemService(JobScheduler::class.java)
        if(permissions.grants.isEmpty()){
            jobs.cancel(jobId)
            status.value=""
        }else{
            if(jobs.getPendingJob(jobId)==null)jobs.schedule(JobInfo.Builder(jobId,ComponentName(app,RdTelemetryJob::class.java))
                .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.MINUTES.toMillis(15)).build())
            pending.trySend(app)
        }
        scope.launch {
            try{write.withLock { queue(app).revoke(access(app).grants.ifEmpty{listOf("")}) }}
            catch(e:CancellationException){throw e}
            catch(_:Exception){status.value="Could not clear the phone queue."}
        }
    }

    fun event(context:Context,name:String,value:String=""){
        val label=value.lowercase().replace(' ','_')
        if(name in RdFields.labels && (label.isEmpty() || RdFields.identifier.matches(label)))save(context,name,label)
    }
    fun metric(context:Context,name:String,value:Long){
        if(name in RdFields.metrics && value in RdFields.counts)save(context,name,value)
    }
    fun usage(context:Context,usage:JSONObject){
        val counts=RdFields.usage(usage)
        if(counts.length()>0)save(context,"usage",counts)
    }
    fun transcript(context:Context,role:String,text:String){
        if(role in setOf("user","assistant") && text.isNotBlank() && access(context).turns.isNotEmpty())
            save(context,role,RdFields.transcript(text),true)
    }

    private fun save(context:Context,name:String,value:Any,turn:Boolean=false){
        val app=context.applicationContext
        val permissions=access(app)
        val grant=if(turn)permissions.turns else permissions.activity
        if(grant.isEmpty())return
        val at=System.currentTimeMillis()
        scope.launch {
            try{
                val id=UUID.randomUUID().toString()
                @Suppress("DEPRECATION")
                val build=version ?: app.packageManager.getPackageInfo(app.packageName,0).versionName.also{version=it}
                val item=JSONObject().put("id",id).put("session",session).put("build",build)
                    .put("atMs",at).put("name",name).put("value",value)
                write.withLock {
                    if(grant !in access(app).grants)return@launch
                    queue(app).enqueue(RdItem(id,grant,item.toString()))
                }
                pending.trySend(app)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){status.value="Could not save an R&D event."}
        }
    }

    suspend fun flush(context:Context)=withContext(Dispatchers.IO){
        delivery.withLock {
            val allowed=access(context)
            if(allowed.grants.isEmpty())return@withLock
            val saved=prefs(context)
            val sealed=saved.getString("token","")
            try {
                val token=DeviceKey.open(sealed)
                check(token.length>=32)
                val queue=queue(context)
                for(i in 0 until 32){
                    ensureActive()
                    if(!queue.deliver(allowed.grants){ body ->
                        val request=Request.Builder().url(allowed.target+"/rd/telemetry")
                            .header("Authorization","Bearer "+token)
                            .post(body.toRequestBody("application/json".toMediaType())).build()
                        val call=network.newCall(request)
                        active=call
                        try{
                            check(access(context)==allowed && saved.getString("token","")==sealed)
                            call.execute().use {
                                if(it.code!=200)throw DesktopHttpError(it.code)
                                it.peekBody(4096).string()
                            }
                        }finally{active=null}
                    }){
                        if(access(context)==allowed){
                            val last=saved.getLong("rdLastCopy:"+allowed.target,0L)
                            status.value=if(last==0L)"No events waiting." else
                                "Last copied "+DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(last))+"."
                        }
                        return@withLock
                    }
                    saved.edit().putLong("rdLastCopy:"+allowed.target,System.currentTimeMillis()).apply()
                }
                pending.trySend(context.applicationContext)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(access(context)!=allowed)return@withLock
                status.value=when((e as? DesktopHttpError)?.code){
                    404,405->"Update the desktop receiver. Events are waiting on this phone."
                    401,403->"Check your device token. Events are waiting on this phone."
                    else->"Saved on this phone. Waiting to retry."
                }
                retryAfter=SystemClock.elapsedRealtime()+60_000L
            }
        }
    }
}

class RdTelemetryJob:JobService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var task:Job?=null
    override fun onStartJob(params:JobParameters):Boolean{
        task=scope.launch { RdTelemetry.flush(applicationContext);jobFinished(params,false) }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{task?.cancel();return true}
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}

@Composable internal fun RdTelemetrySettings(){
    val context=LocalContext.current.applicationContext
    if(context.packageName!="run.companion.research")return
    var access by remember(RdTelemetry.access(context)){mutableStateOf(RdTelemetry.access(context))}
    val status by RdTelemetry.status.collectAsState()
    StridePanel(Modifier.fillMaxWidth()){
        Text("R&D feedback",style=MaterialTheme.typography.titleLarge)
        if(access.target.isBlank())Text("Save the HTTPS address and token for your trusted PC first.")
        else {
            Text("Send new events to "+access.target+". Turning off a category clears its phone queue. Copies on the PC stay there.")
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Activity diagnostics",Modifier.weight(1f))
                Switch(access.activity.isNotEmpty(),{access=RdTelemetry.change(context,access,false,it)})
            }
            Text("Screens, taps, tool names, token counts, timing and run totals. Excludes GPS points, heart rate, audio and meal records.",style=MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("Gemini conversation text",Modifier.weight(1f))
                Switch(access.turns.isNotEmpty(),{access=RdTelemetry.change(context,access,true,it)})
            }
            Text("Includes your words and coach replies before, during and after runs. This can include private details you discuss. Separate from desktop run transcripts.",style=MaterialTheme.typography.bodySmall)
            if(access.grants.isNotEmpty()){
                Text("Keeps the latest 2,048 pending events. "+status,style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={RdTelemetry.start(context)}){Text("Retry delivery")}
            }
        }
    }
}
