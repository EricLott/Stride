package run.companion

import android.location.Location
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProactiveAlertsTest {
    private val start = Live(id=41,status="Running",gps="GPS ±3 m")
    private val alerts = ProactiveAlerts()
    private fun sample(seconds: Int, meters: Int, pace: Double = 400.0) =
        start.copy(ms=seconds*1000L,meters=meters.toDouble(),secondsPerKm=pace)
    private fun set(json: String, words: String, run: Live = start): JSONObject =
        alerts.call("set_run_alert",JSONObject(json),run,words)
    private fun arm(json: String, words: String, run: Live = start): String {
        val result = set(json,words,run)
        assertTrue(result.toString(),result.has("result"))
        return result.getString("alertId")
    }
    private fun list() = alerts.call("list_run_alerts",JSONObject(),start).getJSONArray("alerts")
    private val movement = """{"condition":"starts_moving"}"""
    private val phrase = "Let me know when I start moving."

    @Test fun movementWaitsForSpeechAndCommitsOnceAtPlayback() {
        val id = arm(movement,phrase)
        var now = 0L
        var head = 0L
        var run = start
        val speaker = ResearchSpeaker({head},{_,_,n -> n},{head=0})
        val turns = GeminiLiveTurns(speaker,{},{},{ alerts.valid(it,run) },{ alerts.played(it,run) },{},{now})
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""))
        assertNull(alerts.peek(start.copy(ms=3000),0.0))
        assertNull(alerts.peek(sample(6,5)))
        run = sample(9,10)
        val cue = requireNotNull(alerts.peek(run))
        assertEquals(id,cue.id)
        assertEquals("You started moving.",cue.text)
        now = run.ms
        turns.tick(cue,false) { fail("Spoke over runner") }
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_END"}}"""))
        turns.receive(JSONObject("""{"serverContent":{"turnComplete":true}}"""))
        now += 2000
        var sent = 0
        repeat(2) { turns.tick(alerts.peek(run),false) { sent++ } }
        assertEquals(1,sent)
        assertEquals(1,list().length())
        turns.receive(JSONObject("""{"serverContent":{"modelTurn":{"parts":[
            {"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQACAAMA"}}]}}}"""))
        head = 1
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""))
        assertEquals(0,list().length())
        assertNull(alerts.peek(sample(12,16)))
    }

    @Test fun stopsRequireFreshReliableSpeedAndRearmMovementAfterStationaryPeriod() {
        arm("""{"condition":"starts_moving","repeat":true}""","Tell me every time I start moving.")
        arm("""{"condition":"stops_moving"}""","Tell me when I stop moving.")
        assertNull(alerts.peek(sample(3,5),1.7))
        val first = requireNotNull(alerts.peek(sample(6,10),1.7))
        alerts.played(first,sample(6,10))
        assertNull(alerts.peek(sample(9,15),1.7))
        for (t in 12..24 step 3) assertNull(alerts.peek(start.copy(ms=t*1000L,gps="Waiting for movement or GPS",meters=15.0)))
        for (t in 27..33 step 3) assertNull(alerts.peek(start.copy(ms=t*1000L,meters=15.0),0.0))
        val stopped = start.copy(ms=36000,meters=15.0)
        val stop = requireNotNull(alerts.peek(stopped,0.1))
        assertEquals("You stopped moving.",stop.text)
        assertFalse(alerts.valid(stop,sample(37,19)))
        alerts.played(stop,stopped)
        assertNull(alerts.peek(sample(39,20)))
        val next = requireNotNull(alerts.peek(sample(42,25)))
        assertEquals(first.id,next.id)
        assertNotEquals(first.revision,next.revision)
        assertFalse(alerts.valid(first,sample(42,25)))
    }

    @Test fun noSingleJumpOrPausedSampleCanStartMovement() {
        arm(movement,phrase)
        assertNull(alerts.peek(sample(3,10)))
        assertNull(alerts.peek(sample(6,10)))
        assertNull(alerts.peek(start.copy(ms=6000,meters=10.0,status="Paused")))
        assertNull(alerts.peek(sample(6,10)))
        assertNull(alerts.peek(sample(9,15)))
        assertNull(alerts.peek(sample(12,21).copy(gps="GPS disabled")))
        assertNull(alerts.peek(sample(15,26)))
        val cue = requireNotNull(alerts.peek(sample(18,31)))
        assertFalse(alerts.valid(cue,sample(18,31).copy(id=44)))
        assertFalse(alerts.valid(cue,sample(18,31).copy(status="Paused")))
        alerts.clear()
        assertNull(alerts.peek(sample(21,37)))
        assertTrue(set(movement,phrase).has("error"))
    }

    @Test fun gpsSpeedRejectsOldNoisyOrMissingReadings() {
        val fix = Location("gps").apply {
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            accuracy = 4f
            speed = 1f
        }
        assertNull(proactiveSpeed(fix))
        fix.speedAccuracyMetersPerSecond = 1f
        assertNull(proactiveSpeed(fix))
        fix.speedAccuracyMetersPerSecond = 0.3f
        assertEquals(1.0,proactiveSpeed(fix)!!,0.0)
        fix.elapsedRealtimeNanos -= 4_000_000_000L
        assertNull(proactiveSpeed(fix))
    }

    @Test fun elapsedIncludesPauseActiveDoesNotAndRepeatedDistanceSkipsBacklog() {
        val elapsed = arm("""{"condition":"elapsed_time","value":30}""","Tell me at 30 seconds elapsed.")
        val active = arm("""{"condition":"active_time","value":30}""","Tell me at 30 seconds active time.")
        val distance = arm("""{"condition":"distance","value":100,"repeat":true}""","Alert me every 100 meters.")
        assertNull(alerts.peek(start.copy(ms=15000,elapsedMs=60000,status="Paused")))
        val resumed = start.copy(ms=15000,elapsedMs=60000)
        val clock = requireNotNull(alerts.peek(resumed))
        assertEquals(elapsed,clock.id)
        alerts.played(clock,resumed)
        assertNull(alerts.peek(resumed))
        val atThirty = sample(30,70).copy(elapsedMs=75000)
        val timer = requireNotNull(alerts.peek(atThirty))
        assertEquals(active,timer.id)
        alerts.played(timer,atThirty)
        val late = sample(120,350)
        val third = requireNotNull(alerts.peek(late))
        assertEquals(distance,third.id)
        assertTrue(third.text.contains("300 meters"))
        alerts.played(third,late)
        assertNull(alerts.peek(sample(123,355)))
        assertTrue(alerts.peek(sample(138,400))!!.text.contains("400 meters"))
    }

    @Test fun sustainedPaceRangesCombinedWithDistanceRejectStaleAudio() {
        arm("""{"condition":"outside_pace","value":300,"upper":360,"condition2":"distance","value2":50,"join":"all"}""",
            "Tell me if I'm outside my pace range after 50 meters.")
        for (t in 3..15 step 3) assertNull(alerts.peek(sample(t,t*3)))
        val cue = requireNotNull(alerts.peek(sample(18,54)))
        assertFalse(alerts.valid(cue,sample(18,54,330.0)))
        assertFalse(alerts.valid(cue,sample(18,54).copy(gps="GPS disabled")))
        assertNull(alerts.peek(sample(21,62,330.0)))
        assertFalse(alerts.valid(cue,sample(21,62)))
    }

    @Test fun averageUsesActiveTimeAndPercentUsesExplicitTarget() {
        val average = arm("""{"condition":"average_faster","value":450}""","Notify me when my average pace is faster than 7:30.")
        val percent = arm("""{"condition":"percent","value":50,"upper":5000}""","Tell me when I'm halfway through 5K.")
        for (t in 30..42 step 3) assertNull(alerts.peek(sample(t,t*3,500.0).copy(elapsedMs=300000)))
        val at = sample(45,135,500.0).copy(elapsedMs=300000)
        val cue = requireNotNull(alerts.peek(at))
        assertEquals(average,cue.id)
        alerts.played(cue,at)
        assertEquals(percent,alerts.peek(sample(1200,2500))!!.id)
    }

    @Test fun declarationsAndUserScopedChangesInvalidatePendingSpeech() {
        val tools = JSONArray()
        proactiveDeclarations(tools)
        assertEquals(3,tools.length())
        val id = arm(movement,phrase)
        alerts.peek(sample(3,6))
        val run = sample(6,12)
        val old = requireNotNull(alerts.peek(run))
        assertTrue(set("""{"condition":"distance","value":500,"alertId":"$id"}""","Change alert two to 500 meters.",run).has("error"))
        assertTrue(alerts.valid(old,run))
        arm("""{"condition":"distance","value":500,"alertId":"$id"}""","Change alert one to 500 meters.",run)
        assertFalse(alerts.valid(old,run))
        alerts.played(old,run)
        assertEquals(1,list().length())
        val args = JSONObject().put("alertId",id)
        assertTrue(alerts.call("cancel_run_alert",args,run,"Don't cancel alert one.").has("error"))
        assertTrue(alerts.call("cancel_run_alert",args,run,"Cancel alert one.").has("result"))
        assertEquals(0,list().length())
    }

    @Test fun rejectsFabricatedIntentAndInvalidParameters() {
        for (words in listOf("","I'm moving.","Don't tell me when I start moving.","What alerts are active?","Tell me when I stop.")) {
            assertTrue(words,set(movement,words).has("error"))
        }
        assertTrue(set("""{"condition":"starts_moving","repeat":true}""",phrase).has("error"))
        assertTrue(set("""{"condition":"distance","value":-100}""","Tell me at 100 meters.").has("error"))
        assertTrue(set("""{"condition":"inside_pace","value":420,"upper":300}""","Tell me if my pace is in range.").has("error"))
        assertTrue(set("""{"condition":"heart_rate","value":150}""","Watch my heart rate.").has("error"))
        assertEquals(0,list().length())
    }
}
