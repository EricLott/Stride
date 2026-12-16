package run.companion

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

internal data class CoachState(
    val active: Boolean = false, val status: String = "", val profile: String = "",
    val access: CoachAccess = CoachAccess(), val reply: String = "", val heard: String = "",
    val receipt: String = ""
)

internal class Review(val proposal: CoachProposal, val run: Live, val answer: CompletableDeferred<Boolean>)

private data class SpokenTurn(val turn: Long = 0, val words: String = "", val at: Long = 0)

/** Separate microphone service. A conversation never grants permission to start GPS tracking. */
class CoachService : Service() {
    companion object {
        internal val state = MutableStateFlow(CoachState())
        internal val review = MutableStateFlow<Review?>(null)
        private val generation = AtomicLong()
        private const val STOP = "StopCoach"
        private const val CHANNEL = "gemini-conversation"
        private const val NOTICE = 871
        private val microphone = kotlinx.coroutines.sync.Mutex()

        internal fun start(context: Context, profile: String, access: CoachAccess, prompt: String?) {
            if (state.value.active) return
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                RdTelemetry.event(context,"error","microphone_denied")
                state.value = CoachState(status="Allow microphone access to talk.")
                return
            }
            val epoch = generation.incrementAndGet()
            state.value = CoachState(true,"Connecting",profile,access)
            val request = Intent(context,CoachService::class.java).setAction("Talk")
                .putExtra("epoch",epoch).putExtra("prompt",prompt)
            try {
                context.startForegroundService(request)
                if(access.training && access.handsFree && Tracker.live.value.id==0L &&
                    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) {
                    // Arm a location-capable foreground service while the Activity is visible.
                    // No GPS requests or workout rows exist until a spoken Start is accepted.
                    context.startForegroundService(Intent(context,Tracker::class.java).setAction("Standby"))
                }
            }
            catch (_: RuntimeException) {
                stop(context,"Open Stride and check microphone and location permissions before retrying.")
            }
        }

        internal fun stop(context: Context, reason: String = "") {
            generation.incrementAndGet()
            review.value?.answer?.complete(false)
            review.value = null
            state.value = CoachState(status=reason)
            if(Tracker.standby.value) runCatching { context.startService(Intent(context,Tracker::class.java).setAction("Disarm")) }
            context.stopService(Intent(context,CoachService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var conversation: Job? = null
    private var sessionId = 0L
    private val store by lazy { Data.of(this).store() }

    override fun onBind(intent: Intent?) = null

    private fun showMicrophone(access: CoachAccess) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL,"Coach microphone",NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this,NOTICE,Intent(this,Home::class.java)
            .setAction("Coach").addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this,NOTICE,Intent(this,CoachService::class.java)
            .setAction(STOP).putExtra("epoch",sessionId),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.navigation_coach)
            .setContentIntent(open).setContentTitle("Stride · Gemini Live")
            .setContentText(if(access.headset) "Headset microphone in use" else "Phone microphone in use")
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"End conversation",stop).build()).build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(NOTICE,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTICE,notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val epoch = intent?.getLongExtra("epoch",-1) ?: -1
        if (intent?.action == STOP || epoch != generation.get() || !state.value.active) {
            if (epoch == generation.get() || !state.value.active) stop(this)
            return START_NOT_STICKY
        }
        if (sessionId == epoch) return START_NOT_STICKY
        sessionId = epoch
        val config = state.value
        val prompt = intent?.getStringExtra("prompt")
        try { showMicrophone(config.access) }
        catch (_: RuntimeException) {
            stop(this,"Allow microphone access and start from the Coach screen.")
            return START_NOT_STICKY
        }
        conversation?.cancel()
        conversation = scope.launch {
            microphone.lock()
            try {
                if (generation.get() != epoch) return@launch
                if (Tracker.live.value.id > 0) {
                    val run = Tracker.live.value
                    startService(Intent(this@CoachService,Tracker::class.java).setAction("ReleaseVoice").putExtra("workout",run.id))
                    if (withTimeoutOrNull(4000) { Tracker.live.first { !it.hasVoice } } == null) {
                        stop(this@CoachService,"Close the other voice session and retry.")
                        return@launch
                    }
                }
                talk(epoch,config,prompt)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (generation.get() == epoch) state.value = CoachState(status="Coach unavailable. Check your connection and retry.")
            } finally {
                microphone.unlock()
                if (generation.get() == epoch) stop(this@CoachService,state.value.status)
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun talk(epoch: Long, config: CoachState, prompt: String?) = coroutineScope {
        val active = { generation.get() == epoch && isActive }
        val words = MutableStateFlow(SpokenTurn())
        fun change(update: (CoachState) -> CoachState) {
            state.update { if (active()) update(it) else it }
        }
        val tools = CoachTools(store,config.profile,config.access,{ Tracker.live.value },{ Tracker.guidance.value },
            active, {
                val spoken = words.value
                spoken.turn to spoken.words.takeIf { SystemClock.elapsedRealtime()-spoken.at in 0..15000 }.orEmpty()
            },
            approve = { proposal ->
                val request = Review(proposal,Tracker.live.value,CompletableDeferred())
                if (!active() || !review.compareAndSet(null,request)) false
                else try { withTimeoutOrNull(60000) { request.answer.await() } == true && active() }
                finally { review.compareAndSet(request,null) }
            }, slots = { day,minutes -> freeTime(day,minutes) },
            control = { action, previous -> withContext(Dispatchers.Main.immediate) {
                require(active() && Tracker.live.value.id==previous.id && Tracker.live.value.status==previous.status) { "Workout changed. Check status." }
                val command = mapOf("start" to "Start","pause" to "Pause","resume" to "Resume","finish" to "End").getValue(action)
                val intent=Intent(this@CoachService,Tracker::class.java).setAction(command).putExtra("workout",previous.id)
                if(action=="start") {
                    require(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) {
                        "Allow precise location and reopen Coach to start by voice."
                    }
                    Tracker.startError.value=""
                    try {
                        if(!Tracker.standby.value) startForegroundService(intent) else startService(intent)
                    } catch (_: RuntimeException) {
                        throw IllegalArgumentException("Open Stride on your phone to start a new workout.")
                    }
                } else {
                    try { startService(intent) }
                    catch (_: RuntimeException) {
                        throw IllegalArgumentException("Open Stride on your phone to update the workout.")
                    }
                }
                Unit
            } })
        val profileWatch = launch {
            store.settings().first { it.setting("App","profile","River") != config.profile }
            if (active()) stop(this@CoachService,"Companion changed. Start a new conversation.")
        }
        try {
            GeminiLive(this@CoachService,config.access.headset,
                session={ tools.setup(prompt) }, tool={ id,name,args ->
                    val start=SystemClock.elapsedRealtime()
                    val safeName=name.takeIf{tools.known(it)} ?: "unknown"
                    RdTelemetry.event(this@CoachService,"tool",safeName)
                    val result=tools.call(id,name,args)
                    RdTelemetry.metric(this@CoachService,"tool_ms",SystemClock.elapsedRealtime()-start)
                    val failed=result.has("error")
                    RdTelemetry.event(this@CoachService,"tool_result",safeName+if(failed)"_failed" else "_ok")
                    val receipt=if(failed) result.optString("error") else result.optString("result")
                    if(receipt.isNotBlank()) change { it.copy(receipt=receipt.take(210)) }
                    result
                },
                status={ label ->
                    RdTelemetry.event(this@CoachService,"coach",label.lowercase().replace(Regex("[^a-z]+"),"_").take(48))
                    change { it.copy(status=label) }
                },
                nextCue={ if (active() && config.access.training) Tracker.guidance.value.next(Tracker.live.value) else null },
                played={ cue -> if (active()) {
                    Tracker.guidance.value.played(cue,Tracker.live.value)
                    RdTelemetry.event(this@CoachService,"cue","played")
                } },
                caption={ text -> change { it.copy(reply=text) } },
                runnerCaption={ text ->
                    words.update { prior ->
                        val fresh = text.isBlank() || prior.words.isEmpty() || !text.startsWith(prior.words)
                        SpokenTurn(if(fresh) prior.turn+1 else prior.turn,text,SystemClock.elapsedRealtime())
                    }
                    change { it.copy(heard=text,reply=if (text.isBlank()) "" else it.reply) }
                },
                cueValid={ cue -> active() && Tracker.guidance.value.valid(cue,Tracker.live.value) }
            ).run()
        } finally { profileWatch.cancel() }
    }

    override fun onDestroy() {
        scope.cancel()
        if (generation.compareAndSet(sessionId,sessionId+1)) {
            review.value?.answer?.complete(false)
            review.value = null
            state.value = CoachState()
            if(Tracker.standby.value) runCatching { startService(Intent(this,Tracker::class.java).setAction("Disarm")) }
        }
        super.onDestroy()
    }
}
