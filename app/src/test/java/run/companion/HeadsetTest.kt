package run.companion

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test

class HeadsetTest {
    @Test fun routeExceptionCannotEscapeOrPreventOtherCleanup(){
        val calls=mutableListOf<String>()
        val route=HeadsetRoute(
            focus={true},
            select={throw SecurityException("Bluetooth permission revoked")},
            clear={calls.add("clear");throw IllegalStateException("Headset disappeared")},
            resetMode={calls.add("reset");throw SecurityException("Access revoked")},
            abandon={calls.add("abandon");throw IllegalStateException("Focus already lost")}
        )
        assertNotNull(route.open())
        assertFalse(route.acquired)
        route.close()
        assertEquals(listOf("clear","reset","abandon"),calls)
    }

    @Test fun ungrantedFocusDoesNotChangeOtherAudio(){
        val unexpected={throw AssertionError("Other audio state must remain alone")}
        val denied=HeadsetRoute({false},unexpected,unexpected,unexpected,unexpected)
        assertEquals("Audio busy",denied.open())
        denied.close()
        val revoked=HeadsetRoute({throw SecurityException()},unexpected,unexpected,unexpected,unexpected)
        assertNotNull(revoked.open())
        revoked.close()
        assertFalse(revoked.acquired)
    }

    @Test fun fallbackInputsAreBlocked(){
        assertFalse(headsetInput(null))
        assertFalse(headsetInput(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertFalse(headsetInput(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    }
    @Test fun communicationHeadsetsCanSend(){
        for(type in listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)){
            assertTrue(headsetInput(type))
        }
    }
}
