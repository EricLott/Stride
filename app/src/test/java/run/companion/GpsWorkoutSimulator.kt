package run.companion

import android.Manifest
import android.app.Application
import android.app.Service
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal class GpsWorkoutSimulator(
    val context: Application = RuntimeEnvironment.getApplication(),
    startLat: Double = 37.7749,
    startLon: Double = -122.4194,
    startAlt: Double = 20.0
) {
    val controller = Robolectric.buildService(Tracker::class.java).create()
    val tracker: Tracker get() = controller.get()
    private var serviceDestroyed = false

    var currentLat: Double = startLat
        private set
    var currentLon: Double = startLon
        private set
    var currentAlt: Double = startAlt
        private set

    init {
        shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        shadowOf(context.getSystemService(LocationManager::class.java))
            .setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
        if (!serviceDestroyed && shadowOf(tracker as Service).isStoppedBySelf) {
            serviceDestroyed = true
            runCatching { controller.destroy() }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    fun advanceClock(dtMs: Long) {
        if (dtMs <= 0L) {
            idleMain()
            return
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(dtMs))
        idleMain()
    }

    fun awaitCondition(
        timeoutMs: Long = 5000L,
        message: () -> String = { "" },
        condition: () -> Boolean
    ) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            idleMain()
            if (condition()) return
            if (System.nanoTime() >= deadline) {
                val detail = message().takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                throw AssertionError("Condition timed out after ${timeoutMs}ms$detail")
            }
            Thread.sleep(5)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun <T> awaitDeferred(deferred: Deferred<T>, timeoutMs: Long = 5000L): T {
        awaitCondition(timeoutMs) { deferred.isCompleted }
        return deferred.getCompleted()
    }

    fun standby() {
        tracker.onStartCommand(Intent("Standby"), 0, 1)
        idleMain()
    }

    fun start(voice: Boolean = false, workoutId: Long? = null): Long {
        val intent = Intent("Start").putExtra("voice", voice)
        if (workoutId != null) intent.putExtra("workout", workoutId)
        tracker.onStartCommand(intent, 0, 1)
        idleMain()
        return Tracker.live.value.id
    }

    fun pause(workoutId: Long? = null) {
        val intent = Intent("Pause")
        if (workoutId != null) intent.putExtra("workout", workoutId)
        tracker.onStartCommand(intent, 0, 1)
        idleMain()
    }

    fun resume(workoutId: Long? = null) {
        val intent = Intent("Resume")
        if (workoutId != null) intent.putExtra("workout", workoutId)
        tracker.onStartCommand(intent, 0, 1)
        idleMain()
    }

    fun retrySave(workoutId: Long? = null) {
        val intent = Intent("RetrySave")
        if (workoutId != null) intent.putExtra("workout", workoutId)
        tracker.onStartCommand(intent, 0, 1)
        idleMain()
    }

    fun endAndAwaitSave(timeoutMs: Long = 8000L): Long {
        val id = Tracker.live.value.id
        tracker.onStartCommand(Intent("End"), 0, 1)
        val serviceShadow = shadowOf(tracker as Service)
        awaitCondition(timeoutMs) { serviceShadow.isStoppedBySelf }
        return id
    }

    fun stepCoordinates(meters: Double, bearingDeg: Double) {
        if (meters == 0.0) return
        val rad = Math.toRadians(bearingDeg)
        val north = meters * cos(rad)
        val east = meters * sin(rad)
        currentLat += north / metersPerDegLat(currentLat)
        currentLon += east / metersPerDegLon(currentLat)
    }

    fun emitFix(
        lat: Double = currentLat,
        lon: Double = currentLon,
        accuracy: Float = 4f,
        altitude: Double? = currentAlt,
        verticalAccuracy: Float? = 4f,
        speed: Float? = null,
        speedAccuracy: Float? = 0.2f,
        ageMs: Long = 0L
    ) {
        val fix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            this.accuracy = accuracy
            if (altitude != null) {
                this.altitude = altitude
                if (verticalAccuracy != null) verticalAccuracyMeters = verticalAccuracy
            }
            if (speed != null) {
                this.speed = speed
                if (speedAccuracy != null) speedAccuracyMetersPerSecond = speedAccuracy
            }
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - ageMs * 1_000_000L
        }
        tracker.onLocationChanged(fix)
        idleMain()
    }

    fun emitAnchorFix(
        accuracy: Float = 4f,
        verticalAccuracy: Float = 4f,
        speed: Float = 0f,
        afterAdvanceMs: Long = 1L
    ) {
        if (afterAdvanceMs > 0L) advanceClock(afterAdvanceMs)
        emitFix(
            accuracy = accuracy,
            altitude = currentAlt,
            verticalAccuracy = verticalAccuracy,
            speed = speed,
            speedAccuracy = 0.1f
        )
    }

    /** Emits fixes covering [meters] at [paceSecondsPerKm] along [bearingDeg] with optional linear climb. */
    fun runSegment(
        meters: Double,
        paceSecondsPerKm: Double,
        bearingDeg: Double = 0.0,
        stepSeconds: Int = 1,
        elevationGainMeters: Double = 0.0,
        accuracy: Float = 4f,
        verticalAccuracy: Float = 4f,
        onEachStep: ((step: Int, live: Live) -> Unit)? = null
    ) {
        require(meters > 0.0 && paceSecondsPerKm > 0.0 && stepSeconds >= 1)
        val speedMps = 1000.0 / paceSecondsPerKm
        val totalSeconds = (meters / speedMps).roundToInt().coerceAtLeast(1)
        val steps = (totalSeconds + stepSeconds - 1) / stepSeconds
        val perSecondMeters = meters / totalSeconds
        val perSecondClimb = elevationGainMeters / totalSeconds
        var remainingSeconds = totalSeconds
        for (step in 1..steps) {
            val dtSec = minOf(stepSeconds, remainingSeconds)
            remainingSeconds -= dtSec
            advanceClock(dtSec * 1000L)
            stepCoordinates(perSecondMeters * dtSec, bearingDeg)
            currentAlt += perSecondClimb * dtSec
            emitFix(
                accuracy = accuracy,
                altitude = currentAlt,
                verticalAccuracy = verticalAccuracy,
                speed = speedMps.toFloat(),
                speedAccuracy = 0.2f
            )
            onEachStep?.invoke(step, Tracker.live.value)
        }
    }

    /** Stands still at current coordinates for [seconds], emitting 1 Hz low-jitter fixes. */
    fun standStill(
        seconds: Int,
        jitterMeters: Double = 0.5,
        accuracy: Float = 4f,
        speed: Float = 0.05f
    ) {
        val baseLat = currentLat
        val baseLon = currentLon
        val latScale = metersPerDegLat(baseLat)
        val lonScale = metersPerDegLon(baseLat)
        for (sec in 1..seconds) {
            advanceClock(1000L)
            val sign = if (sec % 2 == 0) 1.0 else -1.0
            val dLat = (sign * jitterMeters) / latScale
            emitFix(
                lat = baseLat + dLat,
                lon = baseLon + (sign * jitterMeters * 0.2) / lonScale,
                accuracy = accuracy,
                altitude = currentAlt,
                verticalAccuracy = 4f,
                speed = speed,
                speedAccuracy = 0.1f
            )
        }
    }

    /** Emits a single GPS jitter offset beyond 5m then snaps back — AutoPause must ignore this. */
    fun emitPausedJitterBurst(offsetMeters: Double = 7.0) {
        val baseLat = currentLat
        val baseLon = currentLon
        val latScale = metersPerDegLat(baseLat)
        advanceClock(1000L)
        emitFix(
            lat = baseLat + offsetMeters / latScale,
            lon = baseLon,
            accuracy = 4f,
            speed = 0.2f,
            speedAccuracy = 0.1f
        )
        advanceClock(1000L)
        emitFix(lat = baseLat, lon = baseLon, accuracy = 4f, speed = 0.05f, speedAccuracy = 0.1f)
        advanceClock(1000L)
        emitFix(lat = baseLat, lon = baseLon, accuracy = 4f, speed = 0.05f, speedAccuracy = 0.1f)
    }

    /** Emits an implausible teleport spike (>12 m/s) without updating currentLat/currentLon. */
    fun gpsSpike(jumpMeters: Double, dtSeconds: Int = 1) {
        advanceClock(dtSeconds * 1000L)
        emitFix(
            lat = currentLat + jumpMeters / metersPerDegLat(currentLat),
            lon = currentLon,
            accuracy = 4f,
            speed = (jumpMeters / dtSeconds).toFloat(),
            speedAccuracy = 0.5f
        )
    }

    fun poorAccuracyFix(accuracyMeters: Float = 60f, offsetMeters: Double = 40.0) {
        advanceClock(1000L)
        emitFix(
            lat = currentLat + offsetMeters / metersPerDegLat(currentLat),
            lon = currentLon,
            accuracy = accuracyMeters
        )
    }

    fun staleFix(ageMs: Long = 15_000L, offsetMeters: Double = 30.0) {
        advanceClock(1000L)
        emitFix(
            lat = currentLat + offsetMeters / metersPerDegLat(currentLat),
            lon = currentLon,
            accuracy = 4f,
            ageMs = ageMs
        )
    }

    /** Simulates silent GPS outage (>15s) followed by reacquisition at [driftMeters] along [bearingDeg]. */
    fun gpsOutage(seconds: Int, driftMeters: Double = 80.0, bearingDeg: Double = 0.0) {
        advanceClock(seconds * 1000L)
        stepCoordinates(driftMeters, bearingDeg)
        emitFix(accuracy = 4f, speed = 2.8f, speedAccuracy = 0.2f)
    }

    fun providerOutage(seconds: Int, driftMeters: Double = 50.0, bearingDeg: Double = 0.0) {
        tracker.onProviderDisabled(LocationManager.GPS_PROVIDER)
        idleMain()
        advanceClock(seconds * 1000L)
        stepCoordinates(driftMeters, bearingDeg)
        tracker.onProviderEnabled(LocationManager.GPS_PROVIDER)
        idleMain()
        advanceClock(1000L)
        emitFix(accuracy = 4f, speed = 2.8f, speedAccuracy = 0.2f)
    }

    /** Runs a rectangular closed 4-leg loop starting and ending at current coordinates, climbing first half. */
    fun loopTrack(
        totalMeters: Double,
        paceSecondsPerKm: Double,
        elevationGainMeters: Double = 0.0,
        stepSeconds: Int = 2
    ) {
        val leg = totalMeters / 4.0
        val climbPerLeg = elevationGainMeters / 2.0
        runSegment(leg, paceSecondsPerKm, bearingDeg = 0.0, stepSeconds = stepSeconds, elevationGainMeters = climbPerLeg)
        runSegment(leg, paceSecondsPerKm, bearingDeg = 90.0, stepSeconds = stepSeconds, elevationGainMeters = climbPerLeg)
        runSegment(leg, paceSecondsPerKm, bearingDeg = 180.0, stepSeconds = stepSeconds, elevationGainMeters = -climbPerLeg)
        runSegment(leg, paceSecondsPerKm, bearingDeg = 270.0, stepSeconds = stepSeconds, elevationGainMeters = -climbPerLeg)
    }

    fun destroy() {
        if (!serviceDestroyed) {
            serviceDestroyed = true
            runCatching { controller.destroy() }
        }
        idleMain()
    }

    companion object {
        private const val WGS84_A = 6_378_137.0
        private const val WGS84_E2 = 0.00669437999014

        internal fun metersPerDegLat(lat: Double): Double {
            val s = sin(Math.toRadians(lat))
            val denom = 1.0 - WGS84_E2 * s * s
            return Math.toRadians(WGS84_A * (1.0 - WGS84_E2) / Math.pow(denom, 1.5))
        }

        internal fun metersPerDegLon(lat: Double): Double {
            val r = Math.toRadians(lat)
            val s = sin(r)
            val denom = kotlin.math.sqrt(1.0 - WGS84_E2 * s * s)
            return Math.toRadians(WGS84_A * cos(r) / denom).coerceAtLeast(1e-6)
        }

        fun cleanup(
            context: Application = RuntimeEnvironment.getApplication(),
            workoutIds: Iterable<Long> = emptyList(),
            clearAllGoalsAndMeals: Boolean = false
        ) {
            Tracker.guidance.value.clear()
            Tracker.guidance.value = RunGuidance()
            Tracker.live.value = Live()
            Tracker.audio.value = "Off"
            Tracker.startError.value = ""
            Tracker.standby.value = false
            Tracker.routeFix.value = null
            Tracker.heartRate.value = HeartRateView()
            CoachService.review.value?.answer?.complete(false)
            CoachService.review.value = null
            CoachService.state.value = CoachState()
            context.getSharedPreferences("connection", 0).edit()
                .remove("url")
                .remove("token")
                .remove("interval")
                .remove("voiceEnabled")
                .remove("fitbitHeartRate")
                .remove("autoPause")
                .remove("savePrivateTrack")
                .remove("splits")
                .remove("researchConversation")
                .remove("rdTarget")
                .remove("rdActivity")
                .remove("rdTurns")
                .remove("transcriptDeliveryTarget")
                .commit()
            runBlocking(Dispatchers.IO) {
                val db = Data.of(context)
                val writable = db.openHelper.writableDatabase
                writable.execSQL("DROP TRIGGER IF EXISTS block_storage")
                for (id in workoutIds) {
                    if (id > 0L) writable.delete("Workout", "id = ?", arrayOf<Any>(id))
                }
                if (clearAllGoalsAndMeals) {
                    writable.delete("CoachGoal", null, null)
                    writable.delete("Meal", null, null)
                    writable.delete("CoachMemory", null, null)
                }
                writable.delete("Setting", "owner IN ('River','Scout','Cedar','Blaze') OR owner LIKE 'custom:%' OR owner = 'All' OR owner = 'training:personal-goals' OR owner = 'App'", null)
                db.store().save(Setting("App", "profile", "River"))
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}

internal class FakeLiveAudio(
    var advanceHeadOnWrite: Boolean = true,
    private val maxBufferFrames: Long = 24_000L * 60
) : LiveAudioSession {
    val headFrames = AtomicLong(0L)
    val writtenBytes = AtomicLong(0L)
    val sentMicChunks = AtomicInteger(0)
    @Volatile var lastSpeaker: ResearchSpeaker? = null
        private set
    @Volatile private var micSend: ((ByteArray, Int) -> Unit)? = null
    @Volatile private var stopDeferred = CompletableDeferred<GeminiStop>()

    override fun checkPermission() {}

    override suspend fun stream(
        send: (ByteArray, Int) -> Unit,
        receive: suspend (ResearchSpeaker) -> Unit
    ) {
        micSend = send
        val deferred = CompletableDeferred<GeminiStop>()
        stopDeferred = deferred
        val speaker = ResearchSpeaker(
            headFrames = { headFrames.get() },
            write = { _, _, size ->
                writtenBytes.addAndGet(size.toLong())
                if (advanceHeadOnWrite) headFrames.addAndGet((size / 2).toLong())
                size
            },
            flush = { headFrames.set(0L) },
            clockMs = { SystemClock.elapsedRealtime() },
            maxBufferFrames = maxBufferFrames
        )
        lastSpeaker = speaker
        try {
            coroutineScope {
                val routeWatcher = launch {
                    throw deferred.await()
                }
                try {
                    receive(speaker)
                } finally {
                    routeWatcher.cancel()
                }
            }
        } finally {
            micSend = null
            speaker.close()
        }
    }

    suspend fun sendMicChunk(bytes: ByteArray = ByteArray(1280) { 1 }) {
        withContext(Dispatchers.IO) {
            micSend?.invoke(bytes, bytes.size)
            sentMicChunks.incrementAndGet()
        }
    }

    fun triggerRouteLoss(reason: String = "Audio route changed · reconnect") {
        stopDeferred.complete(GeminiStop(reason))
    }
}

internal class FakeGeminiServer : AutoCloseable {
    class Connection(private val socket: WebSocket) {
        val setup = CompletableDeferred<JSONObject>()
        val audioFrames = AtomicInteger(0)
        val cueTexts = Channel<String>(Channel.UNLIMITED)
        val toolResponses = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

        fun sendRunnerTurn(text: String, withActivityEvents: Boolean = true) {
            if (withActivityEvents) {
                socket.send("""{"voiceActivity":{"type":"ACTIVITY_START"}}""")
            }
            if (text.isNotEmpty()) {
                socket.send(
                    JSONObject().put(
                        "serverContent",
                        JSONObject().put("inputTranscription", JSONObject().put("text", text))
                    ).toString()
                )
            }
            if (withActivityEvents) {
                socket.send("""{"voiceActivity":{"type":"ACTIVITY_END"}}""")
            }
        }

        fun sendActivityStart() {
            socket.send("""{"voiceActivity":{"type":"ACTIVITY_START"}}""")
        }

        fun sendActivityEnd() {
            socket.send("""{"voiceActivity":{"type":"ACTIVITY_END"}}""")
        }

        fun sendToolCall(id: String, name: String, args: JSONObject = JSONObject()) {
            val call = JSONObject().put("id", id).put("name", name).put("args", args)
            val frame = JSONObject().put(
                "toolCall",
                JSONObject().put("functionCalls", org.json.JSONArray().put(call))
            )
            socket.send(frame.toString())
        }

        fun sendToolCallCancellation(vararg ids: String) {
            val array = org.json.JSONArray()
            ids.forEach { array.put(it) }
            socket.send(JSONObject().put("toolCallCancellation", JSONObject().put("ids", array)).toString())
        }

        fun toolResponseDeferred(id: String): CompletableDeferred<JSONObject> =
            toolResponses.computeIfAbsent(id) { CompletableDeferred() }

        fun sendCoachReply(
            pcmBytes: ByteArray = byteArrayOf(1, 0, 2, 0),
            outputText: String = "",
            thoughtText: String? = null,
            usageMetadata: JSONObject? = null,
            completeTurn: Boolean = true,
            chunkBytes: Int = 96_000
        ) {
            if (thoughtText != null) {
                val thoughtFrame = JSONObject().put(
                    "serverContent",
                    JSONObject().put(
                        "modelTurn",
                        JSONObject().put(
                            "parts",
                            org.json.JSONArray().put(JSONObject().put("text", thoughtText).put("thought", true))
                        )
                    )
                )
                socket.send(thoughtFrame.toString())
            }
            var offset = 0
            while (offset < pcmBytes.size) {
                val end = minOf(offset + chunkBytes, pcmBytes.size)
                val b64 = android.util.Base64.encodeToString(
                    pcmBytes,
                    offset,
                    end - offset,
                    android.util.Base64.NO_WRAP
                )
                val part = JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", "audio/pcm;rate=24000").put("data", b64)
                )
                val frame = JSONObject().put(
                    "serverContent",
                    JSONObject().put("modelTurn", JSONObject().put("parts", org.json.JSONArray().put(part)))
                )
                socket.send(frame.toString())
                offset = end
            }
            if (outputText.isNotEmpty()) {
                val textFrame = JSONObject().put(
                    "serverContent",
                    JSONObject().put("outputTranscription", JSONObject().put("text", outputText))
                )
                socket.send(textFrame.toString())
            }
            if (usageMetadata != null) {
                socket.send(JSONObject().put("usageMetadata", usageMetadata).toString())
            }
            if (completeTurn) {
                socket.send("""{"serverContent":{"turnComplete":true}}""")
            }
        }

        fun sendInterruptedTurnComplete() {
            socket.send("""{"serverContent":{"interrupted":true,"turnComplete":true}}""")
        }

        fun sendResumptionHandle(handle: String, resumable: Boolean = true) {
            val frame = JSONObject().put(
                "sessionResumptionUpdate",
                JSONObject().put("newHandle", handle).put("resumable", resumable)
            )
            socket.send(frame.toString())
        }

        fun sendGoAway() {
            socket.send("""{"goAway":{}}""")
        }

        fun close(code: Int = 1000) {
            socket.close(code, null)
        }

        internal fun onClientMessage(text: String) {
            val payload = JSONObject(text)
            if (payload.has("setup")) {
                socket.send("""{"setupComplete":{}}""")
                setup.complete(payload.getJSONObject("setup"))
                return
            }
            payload.optJSONObject("realtimeInput")?.let { rt ->
                if (rt.has("audio")) audioFrames.incrementAndGet()
                if (rt.has("text")) cueTexts.trySend(rt.getString("text"))
            }
            payload.optJSONObject("toolResponse")?.optJSONArray("functionResponses")?.let { responses ->
                for (i in 0 until responses.length()) {
                    val item = responses.getJSONObject(i)
                    val id = item.optString("id")
                    if (id.isNotEmpty()) {
                        toolResponses.computeIfAbsent(id) { CompletableDeferred() }.complete(item)
                    }
                }
            }
        }
    }

    val server = MockWebServer()
    val client = OkHttpClient.Builder().build()
    val connections = Channel<Connection>(Channel.UNLIMITED)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/gemini/session") {
                    return MockResponse().setResponseCode(200)
                        .setBody("""{"token":"auth_tokens/sim-ephemeral-token","model":"gemini-4-live"}""")
                }
                if (request.path?.startsWith("/live") == true) {
                    var activeConn: Connection? = null
                    return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            val conn = Connection(webSocket)
                            activeConn = conn
                            connections.trySend(conn)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            activeConn?.onClientMessage(text)
                        }

                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                            webSocket.close(code, reason)
                        }
                    })
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    fun liveRequest(): Request = Request.Builder().url(server.url("/live")).build()

    fun nextConnectionDeferred(scope: CoroutineScope): Deferred<Connection> {
        val result = CompletableDeferred<Connection>()
        scope.launch(Dispatchers.IO) {
            try {
                result.complete(connections.receive())
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }
        return result
    }

    fun nextCueDeferred(conn: Connection, scope: CoroutineScope): Deferred<String> {
        val result = CompletableDeferred<String>()
        scope.launch(Dispatchers.IO) {
            try {
                result.complete(conn.cueTexts.receive())
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }
        return result
    }

    override fun close() {
        connections.close()
        runCatching { server.shutdown() }
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
