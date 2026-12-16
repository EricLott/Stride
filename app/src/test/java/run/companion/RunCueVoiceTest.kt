package run.companion

import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RunCueVoiceTest {
    private val run = Live(id = 21, status = "Running")
    private val cues = RunCues()
    private val words = ResearchTurns(run.id) {}
    private val commands = RunCueCommands(cues, run.id)

    private fun say(id: String, phrase: String) {
        words.runnerStarted(id, 0)
        words.transcript(id, "runner", phrase, 0)
        assertEquals(id, words.takeQuestion())
    }

    @Test fun realToolPayloadsCreateListUpdateAndCancelOnlyTheRequestedCue() {
        val timer = JSONObject().put("kind", "timer").put("value", 300)
        say("start", "Remind me in five minutes.")
        val result = commands.execute("set_run_cue", timer, run, words, "start")
        assertTrue(result.contains("5 minutes"))
        assertEquals(result, commands.execute("set_run_cue", timer, run.copy(ms = 4000), words, "start"))
        assertEquals(setOf("cue-1"), cues.activeKinds(run).keys)
        say("distance", "Tell me when I reach 3K.")
        val distance = JSONObject().put("kind", "distance").put("value", 3000)
        assertTrue(commands.execute("set_run_cue", distance, run, words, "distance").contains("3 kilometers"))
        say("list", "Which cues are active?")
        val listed = commands.execute("list_run_cues", JSONObject(), run, words, "list")
        assertTrue(listed.contains("cue-1") && listed.contains("cue-2"))
        say("edit", "Change my timer to two minutes.")
        commands.execute("list_run_cues", JSONObject(), run, words, "edit")
        assertTrue(commands.mayFollowWithTool("edit", "list_run_cues"))
        assertFalse(commands.mayFollowWithTool("edit", "list_run_cues"))
        val edited = timer.put("cue_id", "cue-1").put("value", 120)
        assertTrue(commands.execute("set_run_cue", edited, run, words, "edit").contains("2 minutes"))
        say("cancel", "Cancel my timer.")
        val cancel = JSONObject().put("cue_id", "cue-1")
        commands.execute("cancel_run_cue", cancel, run.copy(status = "Paused"), words, "cancel")
        commands.execute("cancel_run_cue", cancel, run.copy(id = 22), words, "cancel")
        commands.execute("cancel_run_cue", cancel, run, words, "edit")
        commands.execute("cancel_run_cue", JSONObject().put("cue_id","cue-2"), run, words, "cancel")
        assertEquals(2, cues.activeKinds(run).size)
        commands.execute("cancel_run_cue", cancel, run, words, "cancel")
        assertEquals(mapOf("cue-2" to "distance"), cues.activeKinds(run))
    }

    @Test fun interruptionBeforePlaybackRetriesAndInterruptionAfterPlaybackDoesNotRepeat() {
        cues.setTimer(run, 1)
        val dueRun = run.copy(ms = 1000)
        val due = cues.peek(dueRun, true)!!
        val reply = ReplyAudio("alert", "", null)
        var head = 0L
        val speaker = ResearchSpeaker({ head }, { _, _, count -> count }, { head = 0 })
        val audio = ByteArray(4800)
        val playback = Playback()
        val first = RunCueDelivery(due, 1000)
        playback.created("first", first.started)
        assertTrue(playback.allow("first", 1100))
        assertTrue(first.offer(cues, dueRun, reply.id) { speaker.offer(reply, audio) })
        playback.interrupt(1200)
        val beforeStart = speaker.interrupt().single()
        assertEquals(0L, beforeStart.playedFrames)
        first.observe(cues, beforeStart)
        assertFalse(playback.allow("first", 1300))
        assertNull(cues.peek(dueRun, false))
        assertEquals(due, cues.peek(dueRun, true))

        val second = RunCueDelivery(due, 3000)
        playback.created("retry", second.started)
        assertTrue(playback.allow("retry", 3100))
        assertTrue(second.offer(cues, dueRun, reply.id) { speaker.offer(reply, audio) })
        head = 960
        playback.interrupt(3200)
        val afterStart = speaker.interrupt().single()
        assertTrue(afterStart.playedFrames > 0)
        second.observe(cues, afterStart)
        second.observe(cues, afterStart)
        assertNull(cues.peek(dueRun, true))
        assertFalse(playback.allow("retry", 3400))
        assertFalse(second.offer(cues, dueRun, reply.id) { fail("Interrupted tail was queued"); true })
        speaker.close()
    }

    @Test fun refusedAudioAndEditedCuesCannotPlayPartialOrObsoleteReminders() {
        cues.setTimer(run, 1)
        val dueRun = run.copy(ms = 2000)
        val due = cues.peek(dueRun, true)!!
        val failed = RunCueDelivery(due, 1)
        assertFalse(failed.offer(cues, dueRun, "old") { false })
        assertFalse(failed.offer(cues, dueRun, "old") { fail("Tail of refused audio"); true })
        val retry = RunCueDelivery(cues.peek(dueRun, true)!!, 2)
        cues.setTimer(dueRun, 10, due.id)
        assertFalse(retry.offer(cues, dueRun, "late") { fail("Edited cue reached queue"); true })
        assertNull(cues.peek(dueRun, true))
    }

    @Test fun serviceClockAndAcceptedGpsDriveCuesAcrossPause() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled("gps",true)
        val controller = Robolectric.buildService(Tracker::class.java).create()
        val service = controller.get()
        fun action(name: String) { service.onStartCommand(Intent(name), 0, 1) }
        fun fix(latitude: Double) = service.onLocationChanged(Location("gps").apply {
            this.latitude = latitude
            longitude = 1.0
            accuracy = 4f
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        try {
            action("Start")
            cues.setTimer(Tracker.live.value, 4)
            cues.setDistance(Tracker.live.value, 20)
            fix(30.0)
            SystemClock.sleep(2000)
            fix(30.0001)
            action("Pause")
            SystemClock.sleep(30_000)
            fix(31.0)
            assertNull(cues.peek(Tracker.live.value, true))
            action("Resume")
            fix(31.0)
            assertNull(cues.peek(Tracker.live.value, true))
            SystemClock.sleep(2200)
            fix(31.0001)
            // The service checkpoints active time at pause and on its one-second tick.
            action("Pause")
            action("Resume")
            val live = Tracker.live.value
            assertTrue(live.ms in 4000..5000)
            assertTrue(live.meters in 20.0..25.0)
            val timer = cues.peek(live, true)!!
            assertEquals("cue-1", timer.id)
            cues.delivered(timer)
            assertEquals("cue-2", cues.peek(live, true)?.id)
        } finally {
            controller.destroy()
        }
    }
}
