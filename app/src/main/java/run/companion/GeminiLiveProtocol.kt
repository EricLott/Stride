package run.companion

import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal data class GeminiLiveSetup(
    val instructions: String,
    val declarations: JSONArray,
    val initialPrompt: String? = null,
    val voice: LiveVoice = LiveVoice()
)

internal object GeminiLiveProtocol {
    const val MODEL = "gemini-4-live"
    private const val URL = "wss://generativelanguage.googleapis.com/ws/" +
        "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained"

    fun request(token: String): Request {
        if (!token.startsWith("auth_tokens/") || token.any { it.code !in 33..126 })
            throw GeminiStop("Check the server’s Gemini token configuration")
        return Request.Builder().url(URL).header("Authorization", "Token $token").build()
    }

    fun setup(config: GeminiLiveSetup, resume: String?): JSONObject {
        val functions = JSONArray(config.declarations.toString())
        for (i in 0 until functions.length()) functions.getJSONObject(i).put("behavior", "NON_BLOCKING")
        val setup = JSONObject().put("model", "models/$MODEL")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            .put("systemInstruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", config.instructions + if(config.voice.brief) "\nKeep every spoken reply to one brief sentence." else ""))))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("sessionResumption", JSONObject().putOpt("handle", resume))
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
        if (functions.length() > 0) setup.put("tools", JSONArray().put(
            JSONObject().put("functionDeclarations", functions)))
        config.voice.applyTo(setup)
        return JSONObject().put("setup", setup)
    }

    fun audio(bytes: ByteArray, count: Int): JSONObject = JSONObject().put("realtimeInput",
        JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000")
            .put("data", Base64.encodeToString(bytes, 0, count, Base64.NO_WRAP))))

    fun text(text: String): JSONObject = JSONObject().put("realtimeInput", JSONObject().put("text", text))

    fun response(id: String, name: String, result: JSONObject): JSONObject {
        val response = JSONObject().put("id", id).put("name", name)
            .put("response", result).put("scheduling", "WHEN_IDLE")
        return JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(response)))
    }

    fun output(content: JSONObject, play: (ByteArray) -> Unit) {
        if (content.optBoolean("interrupted")) return
        val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought")) continue
            val inline = part.optJSONObject("inlineData") ?: continue
            val mime = inline.optString("mimeType").lowercase().replace(" ", "")
            if (mime != "audio/pcm;rate=24000" && mime != "audio/pcm") continue
            val bytes = Base64.decode(inline.getString("data"), Base64.DEFAULT)
            if (bytes.isNotEmpty() && bytes.size % 2 == 0) play(bytes)
        }
    }
}

/** Retained only in memory for the lifetime of a user-started conversation, including reconnects. */
internal class GeminiLiveCalls(
    private val execute: suspend (String, String, JSONObject) -> JSONObject
) {
    @Volatile var deep=false
    private val completed = linkedMapOf<String, JSONObject>()
    private val jobs = ConcurrentHashMap<String, Job>()
    val pending get() = jobs.isNotEmpty()

    private fun remember(id: String, response: JSONObject) = synchronized(completed) {
        if (id !in completed) {
            if (completed.size >= 256) completed.remove(completed.keys.first())
            completed[id] = response
        }
    }

    fun cancel(ids: JSONArray? = null) {
        if (ids == null) jobs.values.forEach { it.cancel() }
        else for (i in 0 until ids.length()) jobs[ids.optString(i)]?.cancel()
    }

    fun submit(
        scope: CoroutineScope,
        call: JSONObject,
        hasTranscript: () -> Boolean,
        send: (JSONObject) -> Unit
    ) {
        fun deliver(frame:JSONObject) {
            if (deep) frame.optJSONObject("toolResponse")?.optJSONArray("functionResponses")?.optJSONObject(0)?.remove("scheduling")
            send(frame)
        }
        val id = call.opt("id") as? String ?: return
        val name = call.opt("name") as? String ?: return
        if (id.isBlank() || id.length > 256 || name.isBlank() || name.length > 128 || jobs.containsKey(id)) return
        synchronized(completed) { completed[id] }?.let { deliver(it); return }
        val args = call.optJSONObject("args") ?: if (call.has("args")) null else JSONObject()
        if (jobs.size >= 8 || args == null || args.toString().length > 4096) {
            deliver(GeminiLiveProtocol.response(id, name, JSONObject().put("error", "Invalid or busy request")))
            return
        }
        // Gemini uses a protobuf Struct for function arguments. 300.0 and 300 are the same
        // integer, but Android's JSONObject assigns them different runtime types.
        for (key in args.keys().asSequence().toList()) {
            val number = args.opt(key) as? Double ?: continue
            if (number.toInt().toDouble() == number) args.put(key, number.toInt())
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                // ASR and function calls can arrive in either order. Audio keeps flowing throughout.
                withTimeoutOrNull(700L) { while (!hasTranscript()) delay(25) }
                currentCoroutineContext().ensureActive()
                withTimeoutOrNull(65_000L) { execute(id, name, args) }
                    ?: JSONObject().put("error", "Confirmation expired. Check the app before retrying.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                JSONObject().put("error", "Could not complete the request. Check the app.")
            }
            val frame = GeminiLiveProtocol.response(id, name, result)
            remember(id, frame)
            currentCoroutineContext().ensureActive()
            deliver(frame)
        }
        jobs[id] = job
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                // Resuming the socket can replay an interrupted request. Never reopen its review
                // or execute a mutation whose final result was lost during disconnection.
                remember(id, GeminiLiveProtocol.response(id, name,
                    JSONObject().put("error", "Request interrupted. Check the app before retrying.")))
            }
            jobs.remove(id, job)
        }
        job.start()
    }
}
