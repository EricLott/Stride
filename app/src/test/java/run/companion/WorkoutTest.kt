package run.companion

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkoutTest {
    @Test fun preferencesAreScopedAndResettable(){
        val rows=listOf(Setting("All","Tone","65"),Setting("River","Tone","15"),Setting("Scout","Chattiness","74"))
        assertEquals(15,rows.dial("River",Dial.Tone))
        assertEquals(65,rows.dial("Scout",Dial.Tone))
        assertEquals(50,rows.dial("River",Dial.Chattiness))
        assertEquals(65,rows.filter{it.owner!="River"}.dial("River",Dial.Tone))
    }
    @Test fun paceUsesActiveDurationAndRequiresDistance(){
        assertEquals("—",pace(23000,0.0))
        assertEquals("5:30/km",pace(660000,2000.0))
        assertEquals("61:05",duration(3665000))
    }
}
