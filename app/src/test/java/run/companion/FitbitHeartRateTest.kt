package run.companion

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class FitbitHeartRateTest {
    private val address = "https://stride.invalid/relay/"
    private val token = "a".repeat(32)
    private val start = 1_800_000_000_000L

    private fun sample(at: Long) = """{"sample":{"bpm":145,"measuredAt":$at}}"""

    @Test fun samplesExpireFromMeasurementTimeAndExcludeEarlierSegments() {
        val decode = { measuredAt: Long, now: Long -> FitbitHeartRate.decode(sample(measuredAt), start, now) }
        val fresh = decode(start, start + 14_999)
        assertEquals("145 bpm", fresh.label(start + 14_999))
        assertEquals(HeartRateView.waiting.status, fresh.label(start + 15_000))
        assertEquals(HeartRateView.waiting, decode(start, start + 15_000))
        assertEquals(HeartRateView.waiting, decode(start - 1, start))
        assertEquals(HeartRateView.waiting, decode(start + 1, start))
    }

    @Test fun authenticatedReadHandlesNoSampleBadResponseAndDisconnect() = runBlocking {
        val request = AtomicReference<Request>()
        val code = java.util.concurrent.atomic.AtomicInteger(200)
        val body = AtomicReference("""{"sample":null}""")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            request.set(chain.request())
            if (code.get() == 0) throw IOException("Offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code.get()).message("Test").body(body.get().toResponseBody()).build()
        }.build()
        val reader = FitbitHeartRate(address, token, client)
        assertEquals(HeartRateView.waiting, reader.read(0))
        assertEquals("GET", request.get().method)
        assertEquals(address + "fitbit/heart-rate", request.get().url.toString())
        assertEquals("Bearer $token", request.get().header("Authorization"))
        body.set(sample(System.currentTimeMillis()))
        assertEquals(145, reader.read(0).bpm)
        body.set("""{"sample":{"bpm":400,"measuredAt":0}}""")
        assertEquals(HeartRateView.unavailable, reader.read(0))
        code.set(401)
        assertEquals("Check device token", reader.read(0).status)
        code.set(0)
        assertEquals(HeartRateView.unavailable, reader.read(0))
    }

    @Test fun refusesCleartextAndMissingToken() {
        assertThrows(IllegalArgumentException::class.java){ FitbitHeartRate("http://stride.invalid", token) }
        assertThrows(IllegalArgumentException::class.java){ FitbitHeartRate(address, "") }
    }
}
