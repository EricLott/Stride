package run.companion

import android.media.AudioDeviceInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiLiveTest {
    private val cue = DueRunCue("cue-1", "Time for water", 42L, 1L)
    private val speech = JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}""")
    private val end = JSONObject("""{"voiceActivity":{"type":"ACTIVITY_END"}}""")
    private val audio = JSONObject("""{"serverContent":{"modelTurn":{"parts":[
        {"text":"private","thought":true},{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQACAAMA"}}
        ]}}}""")
    private var now = 0L
    private var head = 0L
    private var valid = true
    private val captions = mutableListOf<String>()
    private val requests = mutableListOf<JSONObject>()
    private val heard = mutableListOf<DueRunCue>()
    private val speaker = ResearchSpeaker({head}, {_,_,n -> n}, {head = 0})
    private val turns = GeminiLiveTurns(speaker, {}, {captions.add(it)}, {valid}, {heard.add(it)}, {}, {now})

    @Test fun socketWaitsForBinarySetupAcknowledgementAndExchangesTools() = runBlocking {
        val setup = CompletableDeferred<JSONObject>()
        val reply = CompletableDeferred<JSONObject>()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val payload = JSONObject(text)
                    if (payload.has("setup")) {
                        setup.complete(payload.getJSONObject("setup"))
                        webSocket.send("""{"setupComplete":{}}""".encodeUtf8())
                        webSocket.send("""{"toolCall":{"functionCalls":[{"id":"read","name":"run","args":{}}]}}""")
                    } else {
                        reply.complete(payload)
                        webSocket.close(1000, null)
                    }
                }
            }))
            val request = Request.Builder().url(server.url("/live")).build()
            val socket = GeminiLiveSocket(OkHttpClient(), request,
                GeminiLiveProtocol.setup(GeminiLiveSetup("Run", JSONArray()), null))
            try {
                assertThrows(IOException::class.java) { socket.send(GeminiLiveProtocol.text("early")) }
                withTimeout(5000) {
                    socket.awaitSetup()
                    assertEquals("models/gemini-4-live", setup.await().getString("model"))
                    val call = socket.receive().getJSONObject("toolCall").getJSONArray("functionCalls").getJSONObject(0)
                    val calls = GeminiLiveCalls { _, _, _ -> JSONObject().put("meters", 1200) }
                    calls.submit(this, call, { true }, socket::send)
                    val returned = reply.await().getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
                    assertEquals("read", returned.getString("id"))
                    assertEquals(1200, returned.getJSONObject("response").getInt("meters"))
                    try {
                        socket.receive()
                        fail("Expected disconnection")
                    } catch (_: IOException) {
                        assertThrows(IOException::class.java) { socket.send(GeminiLiveProtocol.text("late")) }
                    }
                }
            } finally { socket.close() }
        }
        Unit
    }

    @Test fun ephemeralAuthSetupAndPcmMatchLiveWireFormat() {
        val request = GeminiLiveProtocol.request("auth_tokens/ephemeral")
        assertEquals("Token auth_tokens/ephemeral", request.header("Authorization"))
        assertNull(request.url.query)
        assertTrue(request.url.encodedPath.endsWith("v1beta.GenerativeService.BidiGenerateContentConstrained"))
        assertThrows(GeminiStop::class.java) { GeminiLiveProtocol.request("long-lived-key") }
        val functions = JSONArray("""[{"name":"read_run"}]""")
        val config = GeminiLiveSetup("Help with my goals.", functions)
        val setup = GeminiLiveProtocol.setup(config, "resume").getJSONObject("setup")
        assertEquals("models/gemini-4-live", setup.getString("model"))
        assertEquals("resume", setup.getJSONObject("sessionResumption").getString("handle"))
        assertEquals("NON_BLOCKING", setup.getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations").getJSONObject(0).getString("behavior"))
        assertFalse(functions.getJSONObject(0).has("behavior"))
        val frame = GeminiLiveProtocol.audio(byteArrayOf(1, 0, 2, 0, 99), 4)
            .getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", frame.getString("mimeType"))
        assertEquals("AQACAA==", frame.getString("data"))
        var played = byteArrayOf()
        GeminiLiveProtocol.output(audio.getJSONObject("serverContent")) { played = it }
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 3, 0), played)
    }

    @Test fun canceledOrDuplicateFunctionCallsDoNotRepeatWrites() = runBlocking {
        var executions = 0
        val started = CompletableDeferred<Unit>()
        val calls = GeminiLiveCalls { id, _, args ->
            executions++
            if (id == "wait") {
                started.complete(Unit)
                awaitCancellation()
            }
            assertTrue(args.get("quantity") is Int)
            assertEquals(2, args.getInt("quantity"))
            assertEquals(1.25, args.getDouble("portion"), 0.0)
            JSONObject().put("result", args.getString("meal"))
        }
        val call = JSONObject("""{"id":"save","name":"meal","args":{"meal":"toast","quantity":2.0,"portion":1.25}}""")
        fun submit() = calls.submit(this, call, {true}) { requests.add(it) }
        submit()
        submit()
        withTimeout(3000) { while (calls.pending) yield() }
        submit()
        assertEquals(1, executions)
        assertEquals(2, requests.size)
        val result = requests.first().getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("save", result.getString("id"))
        assertEquals("WHEN_IDLE", result.getString("scheduling"))
        assertEquals("toast", result.getJSONObject("response").getString("result"))
        call.put("id","wait")
        submit()
        withTimeout(3000) { started.await() }
        calls.cancel(JSONArray().put("wait"))
        withTimeout(3000) { while (calls.pending) yield() }
        assertEquals(2, requests.size)
        submit()
        assertEquals(2, executions)
        assertTrue(requests.last().getJSONObject("toolResponse").getJSONArray("functionResponses")
            .getJSONObject(0).getJSONObject("response").has("error"))
    }

    @Test fun speechSuppressesCuesAndPlaybackProgressConsumesOne() {
        turns.receive(speech)
        now = 5000
        turns.tick(cue, false) { requests.add(it) }
        assertTrue(requests.isEmpty())
        turns.receive(end)
        turns.receive(JSONObject("""{"serverContent":{"turnComplete":true}}"""))
        now += 2000
        turns.tick(cue, true) { requests.add(it) }
        assertTrue(requests.isEmpty())
        repeat(2) { turns.tick(cue, false) { requests.add(it) } }
        assertEquals(1, requests.size)
        turns.receive(audio)
        assertTrue(speaker.hasAudio())
        turns.receive(speech)
        assertFalse(speaker.hasAudio())
        assertTrue(heard.isEmpty())
        turns.receive(end)
        turns.receive(audio)
        assertFalse(speaker.hasAudio())
        assertFalse(turns.acceptsTools())
        turns.receive(JSONObject("""{"serverContent":{"turnComplete":true}}"""))
        now += 2000
        turns.tick(cue, false) { requests.add(it) }
        turns.receive(audio)
        head = 1
        turns.receive(speech)
        turns.receive(JSONObject("""{"serverContent":{"interrupted":true}}"""))
        assertEquals(listOf(cue), heard)
    }

    @Test fun waitForLastCaptionFragmentBeforeActing() {
        turns.receive(speech)
        turns.receive(JSONObject("""{"serverContent":{"inputTranscription":{"text":"Okay, can you"}}}"""))
        turns.receive(end)
        now+=120
        turns.receive(JSONObject("""{"serverContent":{"inputTranscription":{"text":" start a workout?"}}}"""))
        now+=120
        assertFalse(turns.settledTranscript())
        now+=31
        assertTrue(turns.settledTranscript())
        turns.receive(speech)
        assertFalse(turns.settledTranscript())
    }

    @Test fun staleCuesAndOldTurnCaptionsAreRejected() {
        now = 2500
        turns.tick(cue, false) { requests.add(it) }
        valid = false
        turns.receive(audio)
        assertFalse(speaker.hasAudio())
        turns.receive(JSONObject("""{"serverContent":{"inputTranscription":{"text":"A timer"}}}"""))
        assertTrue(turns.hasTranscript())
        turns.receive(speech)
        assertFalse(turns.hasTranscript())
        assertEquals("", captions.last())
    }

    @Test fun headsetLossNeverAuthorizesHandsetInput() {
        assertTrue(geminiInputMatches(true, AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertFalse(geminiInputMatches(true, AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertFalse(geminiInputMatches(true, null))
        assertTrue(geminiInputMatches(false, AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertFalse(geminiInputMatches(false, AudioDeviceInfo.TYPE_BLE_HEADSET))
    }

    @Test fun deniedMicrophoneDoesNotRequestContextOrOpenASession() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        val statuses = mutableListOf<String>()
        GeminiLive(app, false, session = { error("No consent to start a conversation") },
            tool = { _, _, _ -> error("Unexpected call") }, status = { statuses.add(it) }).run()
        assertEquals(listOf("Connecting", "Allow microphone access to talk"), statuses)
    }
}
