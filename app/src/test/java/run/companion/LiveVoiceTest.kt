package run.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class LiveVoiceTest {
    @Test fun profileScopedSetupAndProviderDefaults() {
        val voice=LiveVoice("Puck","en-US","High","Low","High",
            mapOf("temperature" to "0.8","silenceDurationMs" to "600"),true,false)
        val settings=listOf(Setting("River","GeminiVoice",voice.encode()))
        assertEquals(voice,settings.liveVoice("River"))
        assertEquals(LiveVoice(),settings.liveVoice("custom:other"))
        fun setup(v:LiveVoice)=GeminiLiveProtocol.setup(GeminiLiveSetup("Coach",JSONArray(),voice=v),null).getJSONObject("setup")
        val custom=setup(voice)
        val gen=custom.getJSONObject("generationConfig")
        assertEquals("HIGH",gen.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertEquals("Puck",gen.getJSONObject("speechConfig").getJSONObject("voiceConfig").getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
        assertEquals(0.8,gen.getDouble("temperature"),0.001)
        val vad=custom.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")
        assertEquals(600,vad.getInt("silenceDurationMs"))
        assertEquals("START_SENSITIVITY_LOW",vad.getString("startOfSpeechSensitivity"))
        assertFalse(setup(LiveVoice()).has("realtimeInputConfig"))
        assertTrue(runCatching{voice.copy(tuning=mapOf("temperature" to "NaN"))}.isFailure)
        assertTrue(runCatching{voice.copy(voice="voicekey_private")}.isFailure)
    }

    @Test fun deeperReasoningOmitsScheduling() = kotlinx.coroutines.runBlocking {
        val calls=GeminiLiveCalls { _,_,_->JSONObject().put("result","ok") }
        calls.deep=true
        val reply=kotlinx.coroutines.CompletableDeferred<JSONObject>()
        calls.submit(this,JSONObject().put("name","workout_status").put("id","read"),{true}){ reply.complete(it) }
        val frame=kotlinx.coroutines.withTimeout(3000){reply.await()}
        assertFalse(frame.getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0).has("scheduling"))
    }
}
