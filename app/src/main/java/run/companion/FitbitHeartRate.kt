package run.companion

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

internal data class HeartRateView(
    val status: String = "",
    val bpm: Int? = null,
    val measuredAt: Long = 0
) {
    fun label(now: Long): String {
        if (bpm == null) return status
        return if (measuredAt <= now && now - measuredAt < 15_000) "$bpm bpm" else waiting.status
    }

    companion object {
        val waiting = HeartRateView("Waiting for watch")
        val unavailable = HeartRateView("Relay unavailable")
    }
}

internal class FitbitHeartRate(
    address: String,
    token: String,
    private val http: OkHttpClient = client
) {
    private val request = Request.Builder()
        .url(address.trimEnd('/') + "/fitbit/heart-rate")
        .header("Authorization", "Bearer $token")
        .build()

    init {
        require(address.isNotBlank() && connectionError(address, token, "3") == null)
    }

    suspend fun read(segmentStart: Long): HeartRateView = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resume(HeartRateView.unavailable)
            }

            override fun onResponse(call: Call, response: Response) {
                val view = response.use {
                    when (it.code) {
                        200 -> runCatching {
                            val source = requireNotNull(it.body).source()
                            require(!source.request(1025))
                            decode(source.readUtf8(), segmentStart, System.currentTimeMillis())
                        }.getOrDefault(HeartRateView.unavailable)
                        401, 403 -> HeartRateView("Check device token")
                        503 -> HeartRateView("Relay disabled or unavailable")
                        else -> HeartRateView.unavailable
                    }
                }
                continuation.resume(view)
            }
        })
    }

    companion object {
        private val client = OkHttpClient.Builder()
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()

        internal fun decode(body: String, segmentStart: Long, now: Long): HeartRateView {
            val sample = JSONObject(body).get("sample")
            if (sample == JSONObject.NULL) return HeartRateView.waiting
            require(sample is JSONObject)
            val bpm = sample.get("bpm")
            val timestamp = sample.get("measuredAt")
            require(bpm is Int && bpm in 20..250)
            require(timestamp is Int || timestamp is Long)
            val measuredAt = (timestamp as Number).toLong()
            if (measuredAt < segmentStart || measuredAt > now || now - measuredAt >= 15_000)
                return HeartRateView.waiting
            return HeartRateView("", bpm, measuredAt)
        }
    }
}
