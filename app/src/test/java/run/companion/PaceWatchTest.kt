package run.companion

import org.junit.Assert.*
import org.junit.Test

class PaceWatchTest {
    private val watch = PaceWatch()
    private fun run(sec: Int, pace: Double? = 360.0) =
        Live(id = 14, status = "Running", ms = sec * 1000L, gps = "GPS ±4 m", secondsPerKm = pace)

    @Test fun waitsForGpsBeforeTakingRelativeBaseline() {
        val waiting = run(0, null).copy(gps = "Waiting for GPS")
        assertTrue(watch.configure(true, 0, waiting).contains("waiting for GPS"))
        assertNull(watch.sample(run(30, null), true))
        assertNull(watch.sample(run(35, 300.0), true))
        assertTrue(watch.describe().contains("5:30"))
        assertNull(watch.sample(run(40), true))
        assertNull(watch.sample(run(50), true))
        assertNotNull(watch.sample(run(55), true))
    }

    @Test fun yieldsToSpeechAndAlertsOnlyOnceUntilPaceRecovers() {
        watch.configure(true, 330, run(0))
        assertNull(watch.sample(run(10), true))
        assertNull(watch.sample(run(15), false))
        assertTrue(watch.sample(run(16), true)!!.contains("6:00"))
        watch.configure(true, 330, run(17))
        assertNull(watch.sample(run(30), true))
        assertNull(watch.sample(run(31, 328.0), true))
        assertNull(watch.sample(run(32), true))
        assertNotNull(watch.sample(run(47), true))
    }

    @Test fun pauseStaleGpsAndMissingSamplesBreakSlowIntervals() {
        watch.configure(true, 330, run(0))
        assertNull(watch.sample(run(10).copy(status = "Paused"), true))
        assertNull(watch.sample(run(11), true))
        assertNull(watch.sample(run(24).copy(gps = "Waiting for GPS"), true))
        assertNull(watch.sample(run(25), true))
        assertNull(watch.sample(run(38, null), true))
        assertNull(watch.sample(run(39), true))
        assertNull(watch.sample(run(60), true))
        assertNotNull(watch.sample(run(75), true))
    }

    @Test fun startsOffAndRejectsInvalidCutoffsAndOtherWorkouts() {
        assertNull(watch.sample(run(0), true))
        assertNull(watch.sample(run(15), true))
        watch.configure(true, -1, run(15))
        assertTrue(watch.describe().contains("off"))
        watch.configure(true, 3601, run(20))
        assertTrue(watch.describe().contains("off"))
        watch.configure(true, 330, run(21))
        assertNull(watch.sample(run(35).copy(id = 15), true))
        assertTrue(watch.describe().contains("off"))
        watch.configure(true, 330, run(36))
        watch.configure(false, 0, run(40))
        assertNull(watch.sample(run(55), true))
    }
}
