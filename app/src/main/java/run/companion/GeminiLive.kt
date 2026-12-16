package run.companion

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Launch once per user-started session. Cancelling run() stops the socket, mic, speaker and tools. */
internal class GeminiLive(
    private val context: Context,
    private val headset: Boolean,
    private val session: suspend () -> GeminiLiveSetup,
    private val tool: suspend (id: String, name: String, args: JSONObject) -> JSONObject,
    private val status: (String) -> Unit,
    private val nextCue: () -> DueRunCue? = { null },
    private val played: (DueRunCue) -> Unit = {},
    private val caption: (String) -> Unit = {},
    private val runnerCaption: (String) -> Unit = {},
    private val cueValid: (DueRunCue) -> Boolean = { true },
    private val httpClient: OkHttpClient = client,
    private val socketRequest: (String) -> Request = GeminiLiveProtocol::request,
    private val audioFactory: (Context, Boolean) -> LiveAudioSession = ::GeminiLiveAudio,
    private val tokenProvider: (suspend () -> String)? = null,
    private val cuePollMs: Long = 500L,
    private val retryBaseMs: Long = 1000L
) {
    private val calls = GeminiLiveCalls(tool)
    private var handle: String? = null
    private var token = ""
    private var issuedAt = 0L
    private var sentStarter = false
    private var connectedAt = 0L
    private val now get() = SystemClock.elapsedRealtime()

    suspend fun run(): Unit = withContext(Dispatchers.IO) {
        var failures = 0
        status("Connecting")
        while (isActive) {
            runnerCaption("")
            connectedAt = 0
            val resuming = handle != null && now - issuedAt < 27 * 60_000L
            try {
                val audio = audioFactory(context, headset)
                audio.checkPermission()
                val config = session()
                calls.deep=config.voice.deep
                if (!resuming) {
                    handle = null
                    token = tokenProvider?.invoke() ?: provision()
                    issuedAt = now
                }
                ensureActive()
                connect(config, audio)
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeminiStop) {
                status(e.reason)
                break
            } catch (_: SecurityException) {
                status("Check microphone and audio permissions")
                break
            } catch (_: IOException) {
                ensureActive()
                // An expired resume handle must never prevent a fresh connection.
                if (resuming && connectedAt == 0L) handle = null
                if (connectedAt != 0L && now - connectedAt >= 60_000L) failures = 0
                if (failures >= 3) {
                    status("Gemini disconnected · check connection and retry")
                    break
                }
                status("Reconnecting…")
                delay(retryBaseMs shl failures++)
            } catch (_: Exception) {
                status("Coach unavailable · check audio and Gemini setup")
                break
            }
        }
    }

    private suspend fun provision(): String {
        val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
        val base = prefs.getString("url", "").orEmpty().trim().trimEnd('/')
        val pairing = DeviceKey.open(prefs.getString("token", ""))
        if (base.isBlank() || connectionError(base, pairing, "3") != null)
            throw GeminiStop("Save your HTTPS server and device token in Audio")
        val request = Request.Builder().url("$base/gemini/session")
            .header("Authorization", "Bearer $pairing")
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        return suspendCancellableCoroutine { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            when (it.code) {
                                200 -> Unit
                                401, 403 -> throw GeminiStop("Check the paired device token")
                                404, 503 -> throw GeminiStop("Enable Gemini on your Stride server")
                                429 -> throw GeminiStop("Gemini limit reached · try again later")
                                502 -> throw GeminiStop("Check the server’s Gemini access")
                                else -> throw IOException()
                            }
                            val json = JSONObject(it.peekBody(8192).string())
                            if (json.optString("model") != GeminiLiveProtocol.MODEL)
                                throw GeminiStop("The server must use Gemini 4 Live")
                            json.getString("token")
                        }
                        continuation.resume(value)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
    }

    private suspend fun connect(config: GeminiLiveSetup, audio: LiveAudioSession) {
        val socket = GeminiLiveSocket(httpClient, socketRequest(token), GeminiLiveProtocol.setup(config, handle))
        try {
            socket.awaitSetup()
            connectedAt = now
            handle = null
            audio.stream({ bytes, count -> socket.send(GeminiLiveProtocol.audio(bytes, count)) }) { speaker ->
                coroutineScope {
                    val turns = GeminiLiveTurns(speaker, { if(config.voice.showCaptions) caption(it) }, runnerCaption, cueValid, played, status)
                    status("Listening")
                    if (!sentStarter) {
                        config.initialPrompt?.takeIf { it.isNotBlank() }?.let {
                            socket.send(GeminiLiveProtocol.text(it))
                            turns.awaitReply()
                        }
                        sentStarter = true
                    }
                    launch {
                        try { speaker.play(turns::progress) }
                        finally { speaker.interrupt().forEach(turns::progress) }
                    }
                    launch {
                        while (isActive) {
                            delay(cuePollMs)
                            val cue=nextCue()
                            turns.tick(cue, calls.pending) { frame ->
                                socket.send(frame)
                                RdTelemetry.event(context,"cue",when {
                                    cue?.id=="race" -> "race_requested"
                                    cue?.id?.startsWith("alert-")==true -> "alert_requested"
                                    else -> "reminder_requested"
                                })
                            }
                        }
                    }
                    var endedAt=0L
                    val record=LiveTranscript(context)
                    try { while (isActive) {
                        val event = socket.receive()
                        ensureActive()
                        event.optJSONObject("usageMetadata")?.let{RdTelemetry.usage(context,it)}
                        record.receive(event)
                        if(event.optJSONObject("voiceActivity")?.optString("type")=="ACTIVITY_END") endedAt=now
                        val parts=event.optJSONObject("serverContent")?.optJSONObject("modelTurn")?.optJSONArray("parts")
                        if(endedAt>0 && parts!=null && (0 until parts.length()).any {
                            parts.optJSONObject(it)?.optJSONObject("inlineData")?.optString("mimeType")?.startsWith("audio/pcm")==true
                        }){
                            RdTelemetry.metric(context,"first_audio_ms",now-endedAt)
                            endedAt=0
                        }
                        if (event.has("error") || event.has("goAway")) throw IOException()
                        event.optJSONObject("sessionResumptionUpdate")?.let {
                            handle = it.optString("newHandle").takeIf { value ->
                                it.optBoolean("resumable") && value.isNotBlank()
                            }
                        }
                        event.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let {
                            calls.cancel(it)
                            RdTelemetry.event(context,"error","tool_cancelled")
                        }
                        if (turns.receive(event)) {
                            calls.cancel()
                            RdTelemetry.event(context,"audio","speech_priority")
                        }
                        val requested = event.optJSONObject("toolCall")?.optJSONArray("functionCalls") ?: continue
                        if (!turns.acceptsTools()) {
                            RdTelemetry.event(context,"error","tool_outside_user_turn")
                            continue
                        }
                        for (index in 0 until requested.length()) {
                            val call = requested.optJSONObject(index) ?: continue
                            calls.submit(this, call, turns::settledTranscript) {
                                socket.send(it)
                                turns.awaitReply()
                            }
                        }
                    } } finally { record.flush() }
                }
            }
        } finally {
            calls.cancel()
            socket.close()
        }
    }

    private companion object {
        val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS).followRedirects(false).build()
    }
}
