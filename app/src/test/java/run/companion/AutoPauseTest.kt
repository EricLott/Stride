package run.companion

import android.location.Location
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class AutoPauseTest {
    private fun fix(second:Int,meters:Double,quality:Float=3f)=Location("gps").apply{
        latitude=30.0+meters/111_100
        longitude=1.0
        accuracy=quality
        elapsedRealtimeNanos=second*1_000_000_000L
    }
    @Test fun slowWalkingPoorAccuracyAndLostSignalsCannotTriggerAnAutomaticPause(){
        val detector=AutoPause()
        for(t in 1..80)assertFalse(detector.shouldChange(fix(t,t*0.25),false))
        detector.reset()
        for(t in 1..29)assertFalse(detector.shouldChange(fix(t,0.0),false))
        assertFalse(detector.shouldChange(fix(30,0.0,20f),false))
        assertFalse(detector.shouldChange(fix(31,0.0),false))
        assertFalse(detector.shouldChange(fix(90,0.0),false))
        for(t in 91..119)assertFalse(detector.shouldChange(fix(t,0.0),false))
        assertTrue(detector.shouldChange(fix(120,0.0),false))
    }
    @Test fun singleOffsetAndStaticPositionNeverResumeUntilThereIsProgress(){
        val detector=AutoPause()
        assertFalse(detector.shouldChange(fix(0,0.0),true))
        for(t in 1..9)assertFalse(detector.shouldChange(fix(t,6.0),true))
        assertTrue(detector.shouldChange(fix(10,8.0),true))
    }
}
