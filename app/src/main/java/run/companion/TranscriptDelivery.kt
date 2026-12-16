package run.companion

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.TimeUnit

internal object TranscriptDelivery {
    private const val pairedPc="https://desktop-c33qs9o.tailaa60b1.ts.net:8443"
    private const val allowedTarget="transcriptDeliveryTarget"
    private const val periodicId=0x53545201
    private const val retryId=0x53545202
    private val network=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(18,TimeUnit.SECONDS).build()
    private val requests=Channel<Context>(Channel.CONFLATED)
    private val sendLock=Mutex()
    private val mutableStatus=MutableStateFlow("")
    val status=mutableStatus.asStateFlow()
    @Volatile private var retryAfter=0L
    @Volatile private var activeCall:Call?=null

    init {
        CoroutineScope(Dispatchers.IO+SupervisorJob()).launch {
            for(context in requests){
                delay(300) // Combine adjacent transcript and playback events in the same request.
                if(SystemClock.elapsedRealtime()>=retryAfter && flush(context))ensureJob(context,retryId)
            }
        }
    }

    private fun prefs(context:Context)=context.getSharedPreferences("connection",Context.MODE_PRIVATE)

    fun destination(backendUrl:String):String? {
        val url=backendUrl.trim().toHttpUrlOrNull() ?: return null
        if(!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query!=null || url.fragment!=null)return null
        return url.toString().trimEnd('/')
    }

    fun enabled(context:Context,backendUrl:String):Boolean {
        val target=destination(backendUrl) ?: return false
        val saved=prefs(context)
        if(saved.contains(allowedTarget))return saved.getString(allowedTarget,null)==target
        return context.packageName=="run.companion.research" && target==pairedPc
    }

    fun enable(context:Context,backendUrl:String) {
        val target=destination(backendUrl) ?: return
        prefs(context).edit().putString(allowedTarget,target).apply()
        schedule(context)
    }

    fun disable(context:Context) {
        prefs(context).edit().putString(allowedTarget,"").apply()
        activeCall?.cancel()
        cancelJobs(context)
        report(context,"Desktop copy is off.")
    }

    private fun currentTarget(context:Context):String? {
        val savedUrl=prefs(context).getString("url","").orEmpty()
        return if(enabled(context,savedUrl))destination(savedUrl) else null
    }

    /** Invoked by the activity on startup and after a saved connection change. */
    fun schedule(context:Context) {
        val app=context.applicationContext
        if(currentTarget(app)==null){
            activeCall?.cancel()
            cancelJobs(app)
            report(app,"Desktop copy is off.")
            return
        }
        if(mutableStatus.value.isEmpty())mutableStatus.value=prefs(app).getString("transcriptStatus","Checking saved turns.").orEmpty()
        retryAfter=0
        ensureJob(app,periodicId)
        requests.trySend(app)
    }

    /** The database write has already committed. Recovery never relies on this in-memory signal. */
    fun entrySaved(context:Context) {
        val app=context.applicationContext
        if(currentTarget(app)!=null)requests.trySend(app)
    }

    private fun ensureJob(context:Context,id:Int) {
        if(currentTarget(context)==null)return
        val scheduler=context.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(id)!=null)return
        val spec=JobInfo.Builder(id,ComponentName(context,TranscriptDeliveryJob::class.java))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        if(id==periodicId)spec.setPeriodic(TimeUnit.MINUTES.toMillis(15))
        else spec.setMinimumLatency(30_000).setBackoffCriteria(30_000,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        scheduler.schedule(spec.build())
    }

    private fun cancelJobs(context:Context){
        val jobs=context.getSystemService(JobScheduler::class.java)
        jobs.cancel(periodicId)
        jobs.cancel(retryId)
    }

    private fun report(context:Context,message:String) {
        mutableStatus.value=message
        prefs(context).edit().putString("transcriptStatus",message).apply()
    }

    /** True asks Android to retry. Never log request contents, tokens, or provider error bodies. */
    suspend fun flush(context:Context):Boolean=withContext(Dispatchers.IO) {
        sendLock.withLock {
            val target=currentTarget(context) ?: return@withLock false
            val saved=prefs(context)
            val sealed=saved.getString("token","")
            val token=DeviceKey.open(sealed)
            if(token.length<32){
                report(context,"Saved on phone. Check the desktop device token.")
                return@withLock false
            }
            val outbox=TranscriptOutbox(Data.of(context).store()){runId,body->
                val req=Request.Builder().url("$target/research/transcript")
                    .header("Authorization","Bearer $token")
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                val call=network.newCall(req)
                activeCall=call
                try {
                    if(currentTarget(context)!=target || saved.getString("token","")!=sealed)
                        throw IOException("Connection changed")
                    call.execute().use{res->
                        if(res.code!=200)throw DesktopHttpError(res.code)
                        if(!validDesktopReceipt(res.peekBody(4096).string(),runId))
                            throw IOException("Missing desktop receipt")
                    }
                }finally{activeCall=null}
            }
            try{
                val result=outbox.drain(target)
                if(currentTarget(context)!=target)return@withLock false
                if(result.accepted>0)saved.edit().putLong("transcriptLastCopy:$target",System.currentTimeMillis()).apply()
                val last=saved.getLong("transcriptLastCopy:$target",0L)
                val message=when{
                    result.blocked>0->"Saved on phone. Desktop could not accept ${result.blocked} turn(s)."
                    last>0->"Desktop up to date. Last copied ${DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(last))}."
                    else->"No transcript turns to copy yet."
                }
                report(context,message)
                retryAfter=if(result.blocked>0)SystemClock.elapsedRealtime()+60_000 else 0
                result.blocked>0
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(currentTarget(context)!=target)return@withLock false
                val message=when((e as? DesktopHttpError)?.code){
                    401,403->"Saved on phone. Desktop rejected the device token."
                    404,405->"Saved on phone. Update the desktop receiver."
                    else->"Saved on phone. Waiting to retry desktop delivery."
                }
                report(context,message)
                retryAfter=SystemClock.elapsedRealtime()+30_000
                true
            }
        }
    }
}

class TranscriptDeliveryJob:JobService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val running=mutableMapOf<Int,Job>()
    override fun onStartJob(params:JobParameters):Boolean {
        running[params.jobId]=scope.launch {
            val retry=TranscriptDelivery.flush(applicationContext)
            running.remove(params.jobId)
            jobFinished(params,retry)
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}
