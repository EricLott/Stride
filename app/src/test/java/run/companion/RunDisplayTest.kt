package run.companion

import androidx.room.Room
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RunDisplayTest {
    private fun fiveK() = JSONObject().put("replace", "distance").put("with", "distance_percent").put("meters", 5000)

    @Test fun replacesOneMetricAndNeverClaimsEarlyCompletion() {
        val original = RunDisplay()
        val display = original.request(fiveK())
        assertEquals(original.layout.drop(1), display.layout.drop(1))
        val head = display.layout.first()
        assertTrue(display.label(head).contains("5 km"))
        assertEquals("50%", display.value(head, Live(meters = 2500.0)))
        assertEquals("99%", display.value(head, Live(meters = 4999.99)))
        assertEquals("100%", display.value(head, Live(meters = 5001.0)))
        assertEquals(display, original.request(JSONObject(display.json().toString())))
        assertEquals(original, display.request(JSONObject().put("reset", true)))
    }

    @Test fun activeProgressFreezesThroughPausesAndSwapsDoNotDuplicate() {
        val display = RunDisplay().request(JSONObject().put("layout", "elapsed,time_percent,time_left").put("seconds", 60))
            .request(JSONObject().put("replace", "elapsed").put("with", "time_percent"))
        val live = Live(ms = 30_000, elapsedMs = 90_000, status = "Paused")
        assertEquals(listOf("50%", duration(90_000), duration(30_000)), display.layout.map { display.value(it, live) })
        assertEquals(120, display.request(JSONObject().put("seconds", 120)).seconds)
        assertNull(display.request(JSONObject().put("layout", "avg_pace")).seconds)
    }

    @Test fun rejectsAmbiguousUnmeasuredAndOutOfRangeRequests() {
        for (args in listOf(fiveK().put("meters", 0), fiveK().put("meters", 10.5), fiveK().put("meters", 1000001),
            fiveK().put("reset", true), fiveK().put("layout", "duration"), fiveK().put("replace", "elapsed"),
            JSONObject().put("layout", "duration,duration"), JSONObject().put("layout", "heart_rate"),
            JSONObject().put("layout", "distance_percent"), JSONObject().put("seconds", 12), JSONObject())) {
            assertTrue(args.toString(), runCatching { RunDisplay().request(args) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(RunDisplay(), listOf(Setting("River", "RunDisplay", "{broken")).runDisplay("River"))
    }

    @Test fun voiceReviewAndManualWritesShareTheSameScopedRecord() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Data::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = db.store()
            val guidance = RunGuidance()
            var allow = false
            fun agent(training: Boolean) = CoachTools(store, "River", CoachAccess(training = training),
                live = { Live() }, guidance = { guidance }, current = { true }, transcript = { 0L to "" },
                approve = { allow }, slots = { _, _ -> error("Unexpected calendar access") })
            assertTrue(agent(false).call("off", "set_run_display", fiveK()).has("error"))
            val coach = agent(true)
            assertTrue(coach.call("decline", "set_run_display", fiveK()).has("error"))
            assertEquals(RunDisplay(), store.runDisplay("River"))
            allow = true
            assertTrue(coach.call("approve", "set_run_display", fiveK()).has("result"))
            assertEquals(5000, coach.call("read", "get_run_display", JSONObject()).getInt("meters"))
            val selected = RunDisplay().request(fiveK())
            assertEquals(selected, store.settings().first().runDisplay("River"))
            assertEquals(RunDisplay(), store.runDisplay("Scout"))
            assertFalse(store.saveRunDisplay("River", RunDisplay(), RunDisplay()))
            store.save(Setting("App", "profile", "Scout"))
            assertFalse(store.saveRunDisplay("River", selected, RunDisplay()))
            store.save(Setting("App", "profile", "River"))
            assertTrue(store.saveRunDisplay("River", selected, RunDisplay()))
            assertNull(store.savedSettingValue("River", "RunDisplay"))

            var transcript = 1L to "Don't change the distance display"
            val handsFree = CoachTools(store, "River", CoachAccess(training = true, handsFree = true),
                live = { Live(id = 42, status = "Running", meters = 2500.0) }, guidance = { guidance },
                current = { true }, transcript = { transcript }, approve = { error("Unexpected screen review") },
                slots = { _, _ -> error("Unexpected calendar access") })
            assertTrue(handsFree.call("negative", "set_run_display", fiveK()).has("error"))
            transcript = 2L to "Replace distance with percent of a 5K"
            assertTrue(handsFree.call("spoken", "set_run_display", fiveK()).has("result"))
            assertTrue(handsFree.call("replay", "set_run_display", JSONObject().put("reset", true)).has("error"))
            assertEquals(selected, store.runDisplay("River"))
        } finally { db.close() }
    }
}
