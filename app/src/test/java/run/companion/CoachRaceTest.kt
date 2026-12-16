package run.companion

import android.Manifest
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.room.Room
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
@Config(sdk=[33])
class CoachRaceTest {
    private val start = Live(12,0,0.0,"Running","GPS ±3 m")
    private val goal = RaceRequest("5K",2100,"start","elapsed",300,true,540,420,true)

    @Test fun providerTranscriptAndCallsDriveRealTrackerWithoutRestartingTheClock() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled("gps",true)
        val controller = Robolectric.buildService(Tracker::class.java).create()
        val tracker = controller.get()
        val database = Room.inMemoryDatabaseBuilder(app,Data::class.java).build()
        fun dispatch(action:String) { tracker.onStartCommand(Intent(action),0,1) }
        fun fix(lat:Double) = tracker.onLocationChanged(Location("gps").apply {
            latitude=lat; longitude=1.0; accuracy=3f
            elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()
        })
        try {
            val access=CoachAccess(training=true,personal=true,handsFree=true)
            CoachService.state.value=CoachState(true,"Listening","River",access)
            dispatch("Standby")
            assertEquals(0L,Tracker.live.value.id)
            var request=0L to ""
            val main=coroutineContext[kotlin.coroutines.ContinuationInterceptor]!!
            val hands=CoachTools(database.store(),"River",access,{Tracker.live.value},
                {Tracker.guidance.value},{true},{request},{fail("Unexpected popup"); false},
                {_,_->error("Unexpected calendar read")},control={action,run->
                    withContext(main){
                        tracker.onStartCommand(Intent(action.replaceFirstChar { it.uppercase() }).putExtra("workout",run.id),0,1)
                    }
                })
            val startArgs=JSONObject().put("action","start")
            suspend fun spoken(id:String,name:String,args:JSONObject)=withContext(Dispatchers.IO){hands.call(id,name,args)}
            request=1L to "Don't start a workout"
            assertTrue(spoken("deny","control_workout",startArgs).has("error"))
            request=2L to "Okay, well, can you start a workout?"
            val started=spoken("start","control_workout",startArgs)
            assertTrue(started.toString(),started.has("result"))
            assertEquals("Running",Tracker.live.value.status)
            request=3L to "Add a new goal to practice piano"
            val goalArgs=JSONObject().put("title","Practice piano")
            val receipt=spoken("goal","add_goal",goalArgs)
            assertEquals("Practice piano",withContext(Dispatchers.IO){database.store().savedGoal(receipt.getString("goalId"))?.title})
            assertTrue(spoken("retry","add_goal",goalArgs).has("error"))
            request=4L to "Okay, let me know when I start moving"
            val armed=spoken("move","set_run_alert",JSONObject().put("condition","starts_moving"))
            assertFalse(armed.toString(),armed.has("error"))
            fix(30.0)
            SystemClock.sleep(6000)
            fix(30.0001)
            dispatch("Pause")
            SystemClock.sleep(4000)
            dispatch("Resume")
            fix(30.0001)
            val live = { Tracker.live.value }
            val guidance = Tracker.guidance.value
            var words = ""
            var turn = 0L
            val speaker = ResearchSpeaker({0L},{_,_,n -> n},{})
            val turns = GeminiLiveTurns(speaker, {}, {words=it}, {guidance.valid(it,live())},
                {guidance.played(it,live())}, {})
            val tools = CoachTools(database.store(),"River",CoachAccess(training=true),live,
                {guidance},{true},{turn to words},{false},{_,_->error("Unexpected calendar read")})
            val calls = GeminiLiveCalls { id, name, args ->
                withContext(Dispatchers.IO) { tools.call(id,name,args) }
            }
            var seq = 0
            fun say(text:String) {
                turn++
                turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""))
                turns.receive(JSONObject().put("serverContent",JSONObject().put("inputTranscription",JSONObject().put("text",text))))
                turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_END"}}"""))
            }
            suspend fun ask(name:String,args:JSONObject=JSONObject()):JSONObject {
                assertTrue(turns.acceptsTools())
                val reply = CompletableDeferred<JSONObject>()
                val call = JSONObject().put("id","c${++seq}").put("name",name).put("args",args)
                calls.submit(this,call,turns::hasTranscript) { reply.complete(it) }
                return withTimeout(5000) { reply.await() }.getJSONObject("toolResponse")
                    .getJSONArray("functionResponses").getJSONObject(0).getJSONObject("response")
            }
            say("I'm going to try to run a 35-minute 5K, but I want to walk the first mile, jog the second mile, and run the third mile. I need to stay on track the whole time.")
            val state = ask("workout_status")
            assertTrue(state.toString(),state.has("meters"))
            assertTrue(state.getInt("meters") in 9..13)
            assertEquals(6,state.getInt("activeSeconds"))
            assertEquals(10,state.getInt("elapsedSecondsIncludingPauses"))
            say("Remind me in five minutes.")
            val timer = JSONObject("""{"kind":"timer","value":300}""")
            assertTrue(ask("set_run_cue",timer).getString("result").contains("cue-1"))
            say("Tell me when I reach 3K.")
            val distance = JSONObject("""{"kind":"distance","value":3000}""")
            assertTrue(ask("set_run_cue",distance).getString("result").contains("cue-2"))
            assertEquals(2,guidance.cues.activeKinds(live()).size)
            say("Back to my 35-minute 5K.")
            val args = JSONObject("""{"event":"5K","seconds":2100.0,"strategy":"walk_jog_run"}""")
            assertTrue(ask("plan_race",args).getString("error").contains("from now"))
            say("From the start. Count pauses. My fastest is five minutes per kilometer.")
            args.put("origin","start").put("clock","elapsed").put("fastest",300)
            assertTrue(ask("plan_race",args).getString("error").contains("172"))
            say("Run the rest. Walk at ten and jog at seven minutes per kilometer.")
            args.put("runToFinish",true).put("walk",600).put("jog",420)
            assertTrue(ask("plan_race",args).getString("error").contains("limit"))
            assertTrue(ask("start_pacing").has("error"))
            assertNull(guidance.race.plan)
            say("I can walk comfortably at nine minutes per kilometer.")
            val preview = ask("plan_race",args.put("walk",540))
            assertTrue(preview.getString("result").contains("172 m"))
            assertNull(guidance.race.plan)
            say("Start pacing.")
            assertTrue(ask("start_pacing").getBoolean("active"))
            val race = guidance.race.plan!!
            assertEquals(10.0,race.elapsed(live()),0.1)
            assertEquals(live().meters,race.progress(live()),0.01)
            assertEquals("Walk",race.evaluate(live()).stage)
            assertTrue(ask("workout_status").getString("race").contains("Walk"))
            dispatch("Pause")
            assertNull(guidance.next(live()))
            SystemClock.sleep(30000)
            dispatch("Resume")
            fix(30.0001)
            assertTrue(guidance.next(live())!!.text.contains("limit"))
            say("Stop pacing")
            assertTrue(ask("stop_pacing").has("result"))
            assertNull(guidance.race.plan)
            assertEquals("Running",live().status)
        } finally {
            try {
                val id = Tracker.live.value.id
                dispatch("End")
                if (id > 0L) withTimeout(5000) {
                    Data.of(tracker).store().history().first { rows -> rows.any { it.id == id && it.status == "Finished" } }
                    // The real service shares the test app's Room instance with the Trail UI tests.
                    withContext(Dispatchers.IO) {
                        Data.of(tracker).openHelper.writableDatabase.delete("Workout","id = ?",arrayOf<Any>(id))
                    }
                }
            } finally {
                CoachService.state.value=CoachState()
                controller.destroy()
                database.close()
            }
        }
    }

    @Test fun measuredMileTransitionsAndFinal172MetersYieldToSpeechAndPlayOnce() {
        val race = RaceCoach()
        val plan = race.preview(goal,start)
        race.start(plan,start)
        var run = start.copy(meters=MILE_METERS,ms=869000,secondsPerKm=420.0)
        val due = race.next(run)!!
        assertTrue(due.text.startsWith("Jog"))
        var head = 0L
        val speaker = ResearchSpeaker({head},{_,_,n->n},{head=0})
        val turns = GeminiLiveTurns(speaker, {}, {}, {race.next(run)==it}, {race.played(it,run)}, {})
        val requests = mutableListOf<JSONObject>()
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""))
        SystemClock.sleep(2000)
        turns.tick(due,false) { requests.add(it) }
        assertTrue(requests.isEmpty())
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_END"}}"""))
        turns.receive(JSONObject("""{"serverContent":{"turnComplete":true}}"""))
        SystemClock.sleep(2000)
        repeat(2) { turns.tick(race.next(run),false) { requests.add(it) } }
        assertEquals(1,requests.size)
        turns.receive(JSONObject("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQACAAMA"}}]}}}"""))
        head=1L
        turns.receive(JSONObject("""{"voiceActivity":{"type":"ACTIVITY_START"}}"""))
        assertNull(race.next(run))
        run = run.copy(meters=2*MILE_METERS,ms=1545000)
        race.played(race.next(run)!!.also { assertTrue(it.text.startsWith("Run")) },run)
        run = run.copy(meters=3*MILE_METERS,ms=2046000)
        assertEquals(171.968,plan.evaluate(run).remaining,0.001)
        race.played(race.next(run)!!.also { assertTrue(it.text.startsWith("Final stretch")) },run)
        run = run.copy(meters=5000.0,ms=2100000)
        race.recordFix(run)
        run = run.copy(meters=5050.0,ms=2120000)
        race.recordFix(run)
        assertEquals(2100.0,race.plan!!.elapsed(run),0.01)
        race.played(race.next(run)!!.also { assertTrue(it.text.contains("35:00")) },run)
        assertNull(race.next(run))
        assertNull(race.plan)
    }

    @Test fun tenKFromNowCountsActiveTimeAndRejectsStaleRunsAndGpsGaps() {
        val race = RaceCoach()
        val current = start.copy(ms=180000,elapsedMs=300000,meters=500.0)
        val request = RaceRequest("10K",3600,"now","active",320,false)
        val plan = race.preview(request,current)
        assertThrows(IllegalArgumentException::class.java) { race.start(plan,current.copy(id=88)) }
        val next = current.copy(ms=200000,meters=550.0)
        race.start(plan,next)
        val during = next.copy(ms=560000,elapsedMs=900000,meters=1550.0)
        assertEquals(360.0,race.plan!!.elapsed(during),0.01)
        assertEquals(360.0,race.plan!!.evaluate(during).targetPace!!,0.01)
        assertNull(race.next(during.copy(gps="Waiting for GPS")))
        assertTrue(race.next(during)!!.text.contains("9000 m"))
        assertNull(race.next(during.copy(id=24)))
        assertNull(race.plan)
    }
}
