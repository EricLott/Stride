package run.companion

import org.junit.Assert.*
import org.junit.Test

class RunCuesTest {
    private val cues = RunCues()
    private fun run(seconds: Int = 0, meters: Double = 0.0) =
        Live(id = 17, status = "Running", ms = seconds * 1000L, meters = meters)

    @Test fun timerUsesActiveTimeAndWaitsForAcceptedPlayback() {
        val initial = run(73)
        assertTrue(cues.setTimer(initial, 300, message = "Drink water.").contains("5 minutes"))
        assertNull(cues.peek(run(372), true))
        assertNull(cues.peek(run(373).copy(status = "Paused"), true))
        assertNull(cues.peek(run(373), false))
        val due = cues.peek(run(375), true)!!
        assertTrue(due.text.contains("Drink water."))
        assertTrue(cues.isDue(run(375), due))
        assertFalse(cues.isDue(run(375).copy(status = "Paused"), due))
        assertEquals(due, cues.peek(run(376), true))
        cues.delivered(due)
        cues.delivered(due)
        assertFalse(cues.isDue(run(377), due))
        assertNull(cues.peek(run(377), true))
        assertTrue(cues.list(run(377)).contains("No active"))
    }

    @Test fun distanceUsesTotalMeasuredMetersAndListsSimultaneousCues() {
        val initial = run(58, 1250.0)
        cues.setDistance(initial, 3000)
        cues.setTimer(initial, 300)
        val listed = cues.list(run(70, 1300.0))
        assertTrue(listed.contains("cue-1: distance reminder at 3 kilometers"))
        assertTrue(listed.contains("cue-2: timer for 5 minutes"))
        assertEquals(mapOf("cue-1" to "distance", "cue-2" to "timer"), cues.activeKinds(initial))
        assertNull(cues.peek(run(100, 2999.9), true))
        val crossing = run(358, 3001.0)
        val distance = cues.peek(crossing, true)!!
        assertEquals("You reached 3 kilometers.", distance.text)
        cues.delivered(distance)
        val timer = cues.peek(crossing, true)!!
        assertEquals("cue-2", timer.id)
        cues.delivered(distance)
        assertTrue(cues.isDue(crossing, timer))
        cues.delivered(timer)
        assertNull(cues.peek(run(359, 3010.0), true))
    }

    @Test fun editFromCurrentActiveTimeAndCancelInvalidatePendingAudio() {
        cues.setTimer(run(), 5, message = "Drink.")
        val first = cues.peek(run(5), true)!!
        cues.setTimer(run(6), 10, cueId = first.id)
        assertFalse(cues.isDue(run(7), first))
        cues.delivered(first)
        assertNull(cues.peek(run(15), true))
        val changed = cues.peek(run(16), true)!!
        assertEquals(first.id, changed.id)
        assertTrue(changed.text.contains("Drink."))
        cues.cancel(run(17), changed.id)
        assertFalse(cues.isDue(run(17), changed))
        assertNull(cues.peek(run(18), true))
        cues.setDistance(run(18), 3000)
        cues.setDistance(run(19), 4000, cueId = "cue-2")
        assertNull(cues.peek(run(20, 3000.0), true))
        assertNotNull(cues.peek(run(21, 4000.0), true))
    }

    @Test fun invalidRequestsAndWrongKindsPreserveExistingCues() {
        val live = run(45, 1500.0)
        cues.setTimer(live, 0)
        cues.setTimer(live, 86_401)
        cues.setDistance(live, 1500)
        cues.setDistance(live, 1_000_001)
        cues.setTimer(live, 10, message = "a".repeat(121))
        cues.setDistance(live, 3000, message = "line\nbreak")
        cues.setPace(live, true, 59)
        cues.setTimer(live, 10, cueId = "missing")
        assertTrue(cues.list(live).contains("No active"))
        repeat(7) { cues.setTimer(live, it + 1) }
        cues.setPace(live, true, 0)
        assertEquals("timer", cues.activeKinds(live)["cue-1"])
        assertEquals("pace", cues.activeKinds(live)["pace"])
        assertTrue(cues.setDistance(live, 2000).contains("Eight"))
        assertTrue(cues.setDistance(live, 2000, cueId = "cue-1").contains("same kind"))
        assertTrue(cues.setTimer(live, 60, cueId = "cue-1").contains("1 minute"))
        cues.cancel(live, "pace")
        assertNull(cues.activeKinds(live)["pace"])
        assertTrue(cues.setDistance(live, 2000).contains("cue-8"))
        assertEquals("distance", cues.activeKinds(live)["cue-8"])
    }

    @Test fun paceNeedsSustainedFreshSamplesAndAcknowledgesOnlyOneEpisode() {
        fun slow(sec: Int) = run(sec).copy(gps = "GPS ±4 m", secondsPerKm = 395.0)
        cues.setPace(run(), true, 350)
        cues.peek(slow(1), false)
        assertNull(cues.peek(slow(11), true))
        cues.peek(slow(12).copy(status = "Paused"), false)
        assertNull(cues.peek(slow(13), true))
        assertNull(cues.peek(slow(28), false))
        val first = cues.peek(slow(29), true)!!
        assertEquals("pace", first.id)
        assertTrue(cues.isDue(slow(30), first))
        cues.peek(slow(31).copy(secondsPerKm = 340.0), false)
        assertFalse(cues.isDue(slow(32), first))
        val next = cues.peek(slow(47), true)!!
        assertNotEquals(first.revision, next.revision)
        cues.delivered(first)
        assertTrue(cues.isDue(slow(48), next))
        cues.delivered(next)
        assertNull(cues.peek(slow(49), true))
        assertEquals("pace", cues.activeKinds(slow(50))["pace"])
    }

    @Test fun foreignRunCannotReadOrMutateAndFinishedOwnerCannotReopen() {
        cues.setTimer(run(), 1)
        val due = cues.peek(run(1), true)!!
        val foreign = run(2).copy(id = 22)
        assertTrue(cues.list(foreign).contains("No active"))
        assertNull(cues.peek(foreign, true))
        assertFalse(cues.isDue(foreign, due))
        cues.setTimer(foreign, 60, cueId = due.id)
        cues.cancel(foreign, due.id)
        assertEquals(due, cues.peek(run(3), true))
        cues.clear()
        cues.setTimer(run(4), 1)
        assertNull(cues.peek(run(6), true))
        assertFalse(cues.isDue(run(6), due))
    }
}
