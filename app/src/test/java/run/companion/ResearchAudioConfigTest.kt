package run.companion

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class ResearchAudioConfigTest {
    @Test fun headsetDetectionKeepsImmediateInterruptionAndLocalReplyPermission() {
        val input=researchAudioConfig()
        assertEquals("near_field",input.getJSONObject("noise_reduction").getString("type"))
        assertTrue(input.getJSONObject("transcription").getString("model").isNotBlank())
        val vad=input.getJSONObject("turn_detection")
        assertEquals("server_vad",vad.getString("type"))
        assertEquals(0.65,vad.getDouble("threshold"),0.0001)
        assertTrue(vad.getBoolean("interrupt_response"))
        assertFalse(vad.getBoolean("create_response"))
    }
}
