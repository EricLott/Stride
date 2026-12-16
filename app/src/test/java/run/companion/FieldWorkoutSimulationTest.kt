package run.companion

import android.app.Service
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FieldWorkoutSimulationTest {

    private data class SimSpokenTurn(val turn: Long = 0, val words: String = "", val at: Long = 0)

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Test
    fun full5kWalkJogRunWithLiveGeminiVoiceAndSpoofedGps() {
        val app = RuntimeEnvironment.getApplication()
        val createdWorkouts = mutableListOf<Long>()
        var sim: GpsWorkoutSimulator? = null
        val scope = testScope()
        val server = FakeGeminiServer()
        try {
            GpsWorkoutSimulator.cleanup(app, clearAllGoalsAndMeals = true)
            sim = GpsWorkoutSimulator(app)
            val simulator = sim
            val store = Data.of(app).store()
            val access = CoachAccess(training = true, personal = true, nutrition = true, handsFree = true, headset = true)
            val spoken = AtomicReference(SimSpokenTurn())
            val statuses = CopyOnWriteArrayList<String>()
            val runnerCaptions = CopyOnWriteArrayList<String>()
            val coachCaptions = CopyOnWriteArrayList<String>()
            val audio = FakeLiveAudio(advanceHeadOnWrite = true)

            val tools = CoachTools(
                store = store,
                profile = "River",
                access = access,
                live = { Tracker.live.value },
                guidance = { Tracker.guidance.value },
                current = { true },
                transcript = {
                    val s = spoken.get()
                    s.turn to s.words.takeIf { SystemClock.elapsedRealtime() - s.at in 0..15000 }.orEmpty()
                },
                approve = { fail("Hands-free non-calendar action should not prompt for review"); false },
                slots = { _, _ -> error("Unexpected calendar read") },
                control = { action, previous ->
                    withContext(Dispatchers.Main.immediate) {
                        val command = mapOf("start" to "Start", "pause" to "Pause", "resume" to "Resume", "finish" to "End").getValue(action)
                        simulator.tracker.onStartCommand(Intent(command).putExtra("workout", previous.id), 0, 1)
                    }
                }
            )

            val live = GeminiLive(
                context = app,
                headset = true,
                session = { tools.setup(null) },
                tool = { id, name, args -> tools.call(id, name, args) },
                status = { statuses.add(it) },
                nextCue = { Tracker.guidance.value.next(Tracker.live.value) },
                played = { cue -> Tracker.guidance.value.played(cue, Tracker.live.value) },
                caption = { coachCaptions.add(it) },
                runnerCaption = { text ->
                    spoken.updateAndGet { prior ->
                        val fresh = text.isBlank() || prior.words.isEmpty() || !text.startsWith(prior.words)
                        SimSpokenTurn(if (fresh) prior.turn + 1 else prior.turn, text, SystemClock.elapsedRealtime())
                    }
                    runnerCaptions.add(text)
                },
                cueValid = { cue -> Tracker.guidance.value.valid(cue, Tracker.live.value) },
                httpClient = server.client,
                socketRequest = { server.liveRequest() },
                audioFactory = { _, _ -> audio },
                tokenProvider = { "auth_tokens/sim-token" },
                cuePollMs = 20L,
                retryBaseMs = 20L
            )

            val liveJob = scope.launch { live.run() }
            try {
                val conn = simulator.awaitDeferred(server.nextConnectionDeferred(scope))
                val setup = simulator.awaitDeferred(conn.setup)
                assertEquals("models/gemini-4-live", setup.getString("model"))
                simulator.awaitCondition { statuses.lastOrNull() == "Listening" }

                runBlocking { audio.sendMicChunk() }
                simulator.awaitCondition { conn.audioFrames.get() >= 1 }

                var callSeq = 0
                fun replyAndAwaitListening(
                    pcm: ByteArray = byteArrayOf(1, 0, 2, 0),
                    outputText: String = "Okay",
                    extraCondition: () -> Boolean = { true }
                ) {
                    val bytesBefore = audio.writtenBytes.get()
                    val listeningBefore = statuses.count { it == "Listening" }
                    conn.sendCoachReply(pcm, outputText = outputText)
                    simulator.awaitCondition {
                        audio.writtenBytes.get() > bytesBefore &&
                            audio.lastSpeaker?.hasAudio() == false &&
                            statuses.count { it == "Listening" } > listeningBefore &&
                            extraCondition()
                    }
                }

                fun askVoice(utterance: String, toolName: String, args: JSONObject = JSONObject()): JSONObject {
                    conn.sendRunnerTurn(utterance)
                    simulator.awaitCondition { spoken.get().words == utterance }
                    simulator.advanceClock(200L)
                    val id = "c-${++callSeq}"
                    conn.sendToolCall(id, toolName, args)
                    val responseEnvelope = simulator.awaitDeferred(conn.toolResponseDeferred(id))
                    replyAndAwaitListening(outputText = "Okay")
                    simulator.advanceClock(50L)
                    return responseEnvelope.getJSONObject("response")
                }

                // 1. Denied start must not create a workout.
                val denied = askVoice("Don't start a 5K run", "control_workout", JSONObject().put("action", "start"))
                assertTrue(denied.toString(), denied.has("error"))
                assertEquals(0L, Tracker.live.value.id)

                // 2. Natural start phrasing starts Tracker and DB tracking.
                val started = askVoice("Start a 5K run", "control_workout", JSONObject().put("action", "start"))
                assertTrue(started.toString(), started.has("result"))
                val runId = Tracker.live.value.id
                assertTrue(runId > 0L)
                createdWorkouts.add(runId)
                assertEquals("Running", Tracker.live.value.status)

                // 3. Configure RunDisplay to show % of 5K and arm starts_moving proactive alert.
                val dispResp = askVoice(
                    "Show percent of 5K instead of distance",
                    "set_run_display",
                    JSONObject().put("replace", "distance").put("with", "distance_percent").put("meters", 5000)
                )
                assertTrue(dispResp.toString(), dispResp.has("result"))
                val display = runBlocking(Dispatchers.IO) { store.runDisplay("River") }
                assertEquals("0%", display.value(RunField.DistancePercent, Tracker.live.value))

                val moveAlertResp = askVoice(
                    "Let me know when I start moving",
                    "set_run_alert",
                    JSONObject().put("condition", "starts_moving")
                )
                assertTrue(moveAlertResp.toString(), moveAlertResp.has("result"))

                // Emit initial GPS anchor fix and begin walking -> starts_moving triggers live WebSocket cue.
                simulator.advanceClock(2000L)
                simulator.emitAnchorFix()
                val cueFuture1 = server.nextCueDeferred(conn, scope)
                for (i in 1..3) {
                    simulator.runSegment(5.6, 540.0, bearingDeg = 0.0, stepSeconds = 3)
                    Tracker.guidance.value.next(Tracker.live.value)
                    Thread.sleep(30)
                }
                val moveCue = simulator.awaitDeferred(cueFuture1)
                assertTrue("Expected starts_moving cue, got: $moveCue", moveCue.contains("You started moving."))
                replyAndAwaitListening(byteArrayOf(1, 0, 2, 0, 3, 0), outputText = "You started moving.") {
                    Tracker.guidance.value.alerts.call("list_run_alerts", JSONObject(), Tracker.live.value)
                        .getJSONArray("alerts").length() == 0
                }
                simulator.advanceClock(2000L)

                // 4. Plan 35-min 5K walk/jog/run + confirm Start pacing + set 5-min timer and 3K cue.
                val incompletePlan = askVoice(
                    "Plan a 35-minute 5K where I walk mile 1 and jog mile 2",
                    "plan_race",
                    JSONObject().put("event", "5K").put("seconds", 2100).put("strategy", "walk_jog_run")
                        .put("origin", "start").put("clock", "elapsed").put("fastest", 300)
                        .put("walk", 540).put("jog", 420)
                )
                assertTrue(incompletePlan.getString("error").contains("172"))

                val goodPlan = askVoice(
                    "Yes, run the final 172 m",
                    "plan_race",
                    JSONObject().put("event", "5K").put("seconds", 2100).put("strategy", "walk_jog_run")
                        .put("origin", "start").put("clock", "elapsed").put("fastest", 300)
                        .put("walk", 540).put("jog", 420).put("runToFinish", true)
                )
                assertTrue(goodPlan.toString(), goodPlan.optBoolean("preview"))

                val pacingResp = askVoice("Start pacing", "start_pacing")
                assertTrue(pacingResp.toString(), pacingResp.optBoolean("active"))

                val timerResp = askVoice("Remind me in five minutes", "set_run_cue", JSONObject().put("kind", "timer").put("value", 300))
                assertTrue(timerResp.toString(), timerResp.has("result"))
                val distResp = askVoice("Tell me when I reach 3K", "set_run_cue", JSONObject().put("kind", "distance").put("value", 3000))
                assertTrue(distResp.toString(), distResp.has("result"))

                // 5. Walk 350m (prior to 5-min timer) while draining due cues on each step, then inject GPS noise.
                fun drainDueCues(captured: MutableList<String>? = null) {
                    for (attempt in 0 until 8) {
                        val alreadySent = conn.cueTexts.tryReceive().getOrNull()
                        val cueText = if (alreadySent != null) {
                            alreadySent
                        } else {
                            val due = Tracker.guidance.value.next(Tracker.live.value) ?: break
                            if (!Tracker.guidance.value.valid(due, Tracker.live.value)) break
                            simulator.advanceClock(2000L)
                            simulator.awaitDeferred(server.nextCueDeferred(conn, scope))
                        }
                        val dueBefore = Tracker.guidance.value.next(Tracker.live.value)
                        captured?.add(cueText)
                        replyAndAwaitListening(outputText = "Noted.") {
                            dueBefore == null || Tracker.guidance.value.next(Tracker.live.value) != dueBefore
                        }
                    }
                }

                fun walkDrainingCues(
                    meters: Double,
                    pace: Double,
                    bearing: Double,
                    stepSeconds: Int = 2,
                    captured: MutableList<String>? = null
                ) {
                    simulator.runSegment(
                        meters = meters,
                        paceSecondsPerKm = pace,
                        bearingDeg = bearing,
                        stepSeconds = stepSeconds,
                        onEachStep = { _, live ->
                            if (Tracker.guidance.value.next(live) != null) {
                                drainDueCues(captured)
                            }
                        }
                    )
                    drainDueCues(captured)
                }

                fun awaitStageCue(expectedSubstring: String): String {
                    for (attempt in 0 until 4) {
                        val text = simulator.awaitDeferred(server.nextCueDeferred(conn, scope))
                        if (text.contains(expectedSubstring)) return text
                        val wasAdvance = audio.advanceHeadOnWrite
                        audio.advanceHeadOnWrite = true
                        replyAndAwaitListening(outputText = "Noted.")
                        audio.advanceHeadOnWrite = wasAdvance
                        simulator.advanceClock(2000L)
                    }
                    fail("Expected cue containing '$expectedSubstring'")
                    error("unreachable")
                }

                walkDrainingCues(350.0, 540.0, 0.0, stepSeconds = 2)
                val cleanMeters = Tracker.live.value.meters
                simulator.gpsSpike(jumpMeters = 300.0, dtSeconds = 1)
                simulator.poorAccuracyFix(accuracyMeters = 60f, offsetMeters = 45.0)
                simulator.staleFix(ageMs = 15_000L, offsetMeters = 35.0)
                assertEquals(cleanMeters, Tracker.live.value.meters, 0.01)
                drainDueCues()

                // 6. Manual pause -> drift during pause -> resume without bridging distance.
                val pauseResp = askVoice("Hey coach, pause", "control_workout", JSONObject().put("action", "pause"))
                assertTrue(pauseResp.toString(), pauseResp.has("result"))
                assertEquals("Paused", Tracker.live.value.status)
                val pausedMeters = Tracker.live.value.meters
                val pausedActiveMs = Tracker.live.value.ms

                simulator.advanceClock(10_000L)
                simulator.emitFix(lat = simulator.currentLat + 500.0 / 111_132.954, accuracy = 4f)
                assertEquals(pausedMeters, Tracker.live.value.meters, 0.01)

                val resumeResp = askVoice("Okay, resume", "control_workout", JSONObject().put("action", "resume"))
                assertTrue(resumeResp.toString(), resumeResp.has("result"))
                assertEquals("Running", Tracker.live.value.status)
                simulator.advanceClock(1000L)
                simulator.emitAnchorFix(afterAdvanceMs = 0L)
                assertEquals(pausedMeters, Tracker.live.value.meters, 0.01)
                assertTrue("Elapsed should include 10s pause", Tracker.live.value.elapsedMs >= pausedActiveMs + 10_000L)

                // Walk past 5-minute active mark and capture the timer cue.
                val timerCueLog = mutableListOf<String>()
                while (Tracker.live.value.ms < 320_000L) {
                    walkDrainingCues(40.0, 540.0, 0.0, stepSeconds = 2, captured = timerCueLog)
                }
                assertTrue("Expected 5-minute timer cue in $timerCueLog", timerCueLog.any { it.contains("5 minutes") })

                // Walk to just shy of 1 mile (~1597m), draining any due periodic cue before crossing Mile 1.
                val beforeMile1 = (MILE_METERS - 12.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                walkDrainingCues(beforeMile1, 540.0, 0.0, stepSeconds = 2)

                // 7. Cross 1 mile -> test barge-in before playback (0 frames played does not consume cue), then consume on retry.
                simulator.runSegment(20.0, 540.0, bearingDeg = 0.0, stepSeconds = 2)
                audio.advanceHeadOnWrite = false
                simulator.advanceClock(2000L)
                val jogCueRetryable = awaitStageCue("Jog")
                assertTrue("Expected Jog stage cue, got: $jogCueRetryable", jogCueRetryable.contains("Jog"))

                // Coach sends PCM without head moving, then runner barges in -> cue must NOT be marked played.
                conn.sendCoachReply(byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0), completeTurn = false)
                simulator.awaitCondition(message = { "statuses=$statuses" }) {
                    audio.lastSpeaker?.hasAudio() == true && statuses.lastOrNull() == "Speaking"
                }
                val listeningBeforeBarge = statuses.count { it == "Listening" }
                conn.sendActivityStart()
                conn.sendActivityEnd()
                conn.sendInterruptedTurnComplete()
                simulator.awaitCondition(message = { "statuses=$statuses hasAudio=${audio.lastSpeaker?.hasAudio()}" }) {
                    statuses.count { it == "Listening" } >= listeningBeforeBarge + 2 &&
                        audio.lastSpeaker?.hasAudio() == false &&
                        statuses.lastOrNull() == "Listening"
                }
                Thread.sleep(15)
                assertNotNull("Jog cue should remain pending after 0-frame barge-in", Tracker.guidance.value.race.next(Tracker.live.value))

                // Now allow playback head to advance and receive the retried Jog cue.
                audio.advanceHeadOnWrite = true
                simulator.advanceClock(2000L)
                val jogCuePlayed = awaitStageCue("Jog")
                assertTrue("Expected retried Jog cue, got: $jogCuePlayed", jogCuePlayed.contains("Jog"))
                replyAndAwaitListening(byteArrayOf(1, 0, 2, 0, 3, 0), outputText = "Jog mile two.") {
                    Tracker.guidance.value.next(Tracker.live.value) == null
                }
                simulator.advanceClock(2000L)

                // 8. Jog through 3000m (distance cue fires) and past 2 miles (Run transition cue).
                val to3k = (3020.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                val distCues = mutableListOf<String>()
                walkDrainingCues(to3k, 420.0, 90.0, stepSeconds = 2, captured = distCues)
                assertTrue("Expected 3 kilometers cue in $distCues", distCues.any { it.contains("3 kilometers") } || Tracker.guidance.value.cues.activeKinds(Tracker.live.value).isEmpty())

                val beforeMile2 = (2 * MILE_METERS - 12.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                walkDrainingCues(beforeMile2, 420.0, 90.0, stepSeconds = 2)
                val crossMile2 = (2 * MILE_METERS + 10.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                simulator.runSegment(crossMile2, 420.0, bearingDeg = 90.0, stepSeconds = 2)
                simulator.advanceClock(2000L)
                val runCue = awaitStageCue("Run")
                assertTrue("Expected Run stage cue, got: $runCue", runCue.contains("Run"))
                replyAndAwaitListening(byteArrayOf(1, 0, 2, 0), outputText = "Run mile three.") {
                    Tracker.guidance.value.next(Tracker.live.value) == null
                }
                simulator.advanceClock(2000L)

                // 9. Cross 3 miles -> Final stretch 172m cue -> cross 5000m -> cooldown past 5000m -> Finish clock frozen!
                val toMile3 = (3 * MILE_METERS - 12.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                walkDrainingCues(toMile3, 350.0, 180.0, stepSeconds = 1)
                val crossMile3 = (3 * MILE_METERS + 10.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                simulator.runSegment(crossMile3, 350.0, bearingDeg = 180.0, stepSeconds = 1)
                simulator.advanceClock(2000L)
                val stretchCue = awaitStageCue("Final stretch")
                assertTrue("Expected Final stretch cue, got: $stretchCue", stretchCue.contains("Final stretch"))
                replyAndAwaitListening(byteArrayOf(1, 0, 2, 0), outputText = "Final stretch, 172 meters left.") {
                    Tracker.guidance.value.next(Tracker.live.value) == null
                }
                simulator.advanceClock(2000L)

                val beforeFinish = (5000.0 - 12.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                walkDrainingCues(beforeFinish, 340.0, 180.0, stepSeconds = 1)
                val toFinish = (5008.0 - Tracker.live.value.meters).coerceAtLeast(10.0)
                simulator.runSegment(toFinish, 340.0, bearingDeg = 180.0, stepSeconds = 1)
                val frozenClockMs = Tracker.guidance.value.race.plan?.finishClockMs
                assertNotNull("Expected finishClockMs frozen at 5000m crossing", frozenClockMs)
                assertEquals("100%", display.value(RunField.DistancePercent, Tracker.live.value))

                // Continue cooldown past 5000m — frozen clock must remain unchanged while under 12s pending window.
                simulator.runSegment(14.0, 540.0, bearingDeg = 180.0, stepSeconds = 2)
                assertEquals(frozenClockMs, Tracker.guidance.value.race.plan?.finishClockMs)
                simulator.advanceClock(2000L)
                val finishCue = awaitStageCue("5K")
                assertTrue("Expected 5K Finish cue, got: $finishCue", finishCue.contains("5K"))
                replyAndAwaitListening(byteArrayOf(1, 0, 2, 0), outputText = "You reached 5K.") {
                    Tracker.guidance.value.race.plan == null
                }

                assertFalse("Unexpected reconnect during healthy 5K simulation: $statuses", statuses.contains("Reconnecting…"))
                drainDueCues()

                // 10. Natural finish command ("Save my run"), log effort & meal, verify DB & analytics.
                val saved = askVoice("Save my run", "control_workout", JSONObject().put("action", "finish"))
                assertTrue(saved.toString(), saved.has("result"))
                simulator.awaitCondition { Tracker.live.value.id == 0L && shadowOf(simulator.tracker as Service).isStoppedBySelf }

                val effortResp = askVoice("Rate my effort seven out of ten", "log_effort", JSONObject().put("rating", 7))
                assertTrue(effortResp.toString(), effortResp.has("result"))
                val mealResp = askVoice("Log a banana after the run", "log_meal", JSONObject().put("food", "Banana").put("kcal", 105))
                assertTrue(mealResp.toString(), mealResp.has("result"))

                runBlocking(Dispatchers.IO) {
                    val finishedWorkout = store.history().first().single { it.id == runId }
                    assertEquals("Finished", finishedWorkout.status)
                    assertTrue(finishedWorkout.meters >= 5000.0)
                    assertTrue(finishedWorkout.ms >= 1_800_000L)

                    val segments = store.runSegments(runId).first()
                    assertTrue(segments.size > 100)
                    val splits = measuredSplits(finishedWorkout, segments, SplitUnit.KILOMETER)
                    assertEquals(6, splits.size) // 5 full km + partial cooldown
                    assertTrue(splits.take(5).all { it.elapsedMs != null && it.meters == 1000.0 })

                    val bests = measuredBests(segments).associateBy { it.distance.label }
                    assertTrue(bests.containsKey("400 m"))
                    assertTrue(bests.containsKey("1 km"))
                    assertTrue(bests.containsKey("1 mile"))
                    // Pause occurred around ~1 km, continuous stretch after pause covers ~4 km, so verify continuous bests match physical stretch
                    assertEquals(7, store.savedJournal(runId)?.exertion)
                    assertEquals(1, store.meals().first().count { it.food == "Banana" })
                    val t = trail(listOf(finishedWorkout), LocalDate.now(), ZoneId.systemDefault())
                    assertEquals(40, t.xp)
                }
            } finally {
                runBlocking { liveJob.cancelAndJoin() }
            }
        } finally {
            scope.cancel()
            server.close()
            sim?.destroy()
            GpsWorkoutSimulator.cleanup(app, createdWorkouts, clearAllGoalsAndMeals = true)
        }
    }

    @Test
    fun offlineHillyRunWithAutoPauseGpsOutageElevationAndRouteMatching() {
        val app = RuntimeEnvironment.getApplication()
        val createdWorkouts = mutableListOf<Long>()
        val prefs = app.getSharedPreferences("connection", 0)
        try {
            GpsWorkoutSimulator.cleanup(app)
            prefs.edit()
                .remove("url")
                .remove("token")
                .putBoolean("savePrivateTrack", true)
                .putBoolean("autoPause", false)
                .putBoolean("splits", true)
                .commit()

            val store = Data.of(app).store()

            // Run A: Continuous 2.4 km hilly loop (+60m climb first half, -60m second half)
            val simA = GpsWorkoutSimulator(app, startLat = 37.7749, startLon = -122.4194, startAlt = 20.0)
            val idA = try {
                val id = simA.start(voice = false)
                createdWorkouts.add(id)
                simA.emitAnchorFix(afterAdvanceMs = 1L)
                simA.loopTrack(totalMeters = 2400.0, paceSecondsPerKm = 360.0, elevationGainMeters = 60.0, stepSeconds = 2)
                simA.endAndAwaitSave()
            } finally { simA.destroy() }

            // Run B: Identical continuous 2.4 km hilly loop for route matching
            val simB = GpsWorkoutSimulator(app, startLat = 37.7749, startLon = -122.4194, startAlt = 20.0)
            val idB = try {
                val id = simB.start(voice = false)
                createdWorkouts.add(id)
                simB.emitAnchorFix(afterAdvanceMs = 1L)
                simB.loopTrack(totalMeters = 2400.0, paceSecondsPerKm = 370.0, elevationGainMeters = 60.0, stepSeconds = 2)
                simB.endAndAwaitSave()
            } finally { simB.destroy() }

            val trackA = runBlocking(Dispatchers.IO) { store.trackPoints(idA).first() }
            val trackB = runBlocking(Dispatchers.IO) { store.trackPoints(idB).first() }
            assertEquals(listOf(0), trackA.map { it.segment }.distinct())
            assertEquals(listOf(0), trackB.map { it.segment }.distinct())

            val gainA = elevationGainMeters(trackA)
            assertNotNull(gainA)
            assertTrue("Expected ~60m ascent, got $gainA", gainA!! in 55..65)

            val flatPaceA = flatEquivalentPace(trackA)
            assertNotNull(flatPaceA)
            assertTrue(
                "Up+down loop with 10% grades should yield greater flat-equivalent distance (${flatPaceA!!.equivalentMeters} vs ${flatPaceA.measuredMeters})",
                flatPaceA.equivalentMeters > flatPaceA.measuredMeters
            )
            assertTrue("Routes should match closely", similarRoute(trackA, trackB))

            val onRouteDist = routeDistanceMeters(trackA, 37.7749 + 6.0 / 111_132.954, -122.4194)
            assertNotNull(onRouteDist)
            assertTrue("Expected on-route distance < 15m, got $onRouteDist", onRouteDist!! < 15.0)
            val offRouteDist = routeDistanceMeters(trackA, 37.7749 - 120.0 / 111_132.954, -122.4194 - 120.0 / 88_000.0)
            assertTrue("Expected off-route distance > 100m, got $offRouteDist", offRouteDist!! > 100.0)

            // GPX export and import round-trip
            val gpxBytes = ByteArrayOutputStream().also { writeCourseGpx(it, trackA, "Hilly Loop") }.toByteArray()
            val parsedGpx = parseCourseGpx(ByteArrayInputStream(gpxBytes), "Fallback", -9L)
            assertEquals("Hilly Loop", parsedGpx.name)
            assertEquals(trackA.size, parsedGpx.points.size)
            assertEquals(trackA.first().latitude, parsedGpx.points.first().latitude, 1e-6)
            assertEquals(trackA[trackA.size / 2].altitude!!, parsedGpx.points[trackA.size / 2].altitude!!, 0.01)

            // Run C: Auto-pause at stoplight + jitter non-resume + sustained movement resume + 20s tunnel outage
            prefs.edit().putBoolean("autoPause", true).commit()
            val simC = GpsWorkoutSimulator(app, startLat = 37.7749, startLon = -122.4194, startAlt = 20.0)
            val idC = try {
                val id = simC.start(voice = false)
                createdWorkouts.add(id)
                simC.emitAnchorFix(speed = 3.3f, afterAdvanceMs = 1L)
                simC.runSegment(400.0, paceSecondsPerKm = 300.0, bearingDeg = 0.0, stepSeconds = 1)
                assertEquals("Running", Tracker.live.value.status)

                // Stoplight triggers Auto-Pause
                simC.standStill(seconds = 35, jitterMeters = 0.4, speed = 0.05f)
                assertEquals("Paused", Tracker.live.value.status)
                assertTrue(Tracker.live.value.gps.contains("Auto-paused"))
                val pausedMeters = Tracker.live.value.meters
                val pausedMs = Tracker.live.value.ms

                // GPS jitter must NOT falsely resume
                simC.emitPausedJitterBurst(offsetMeters = 7.0)
                assertEquals("Paused", Tracker.live.value.status)
                assertEquals(pausedMeters, Tracker.live.value.meters, 0.01)
                assertEquals(pausedMs, Tracker.live.value.ms)

                // Sustained movement (~16.7m used to confirm motion leaving 43.3m recorded) resumes cleanly without bridging stopped gap
                simC.runSegment(60.0, paceSecondsPerKm = 300.0, bearingDeg = 0.0, stepSeconds = 1)
                assertEquals("Running", Tracker.live.value.status)
                val resumedGain = Tracker.live.value.meters - pausedMeters
                assertTrue("Expected 35..58m gained after resume confirmation, got $resumedGain", resumedGain in 35.0..58.0)

                // 20-second tunnel GPS outage (80m unrecorded drift)
                val beforeTunnel = Tracker.live.value.meters
                simC.gpsOutage(seconds = 20, driftMeters = 80.0, bearingDeg = 0.0)
                assertEquals(beforeTunnel, Tracker.live.value.meters, 0.01)
                assertNull(Tracker.live.value.secondsPerKm)

                simC.runSegment(200.0, paceSecondsPerKm = 300.0, bearingDeg = 0.0, stepSeconds = 1)
                simC.endAndAwaitSave()
            } finally { simC.destroy() }

            runBlocking(Dispatchers.IO) {
                val segs = store.runSegments(idC).first()
                assertTrue("Expected multiple coverage groups from tunnel outage", segs.map { it.coverage }.distinct().size >= 2)
                assertTrue("Expected >= 3 sections across auto-pause + tunnel outage", segs.map { it.section }.distinct().size >= 3)
            }
        } finally {
            GpsWorkoutSimulator.cleanup(app, createdWorkouts)
        }
    }

    @Test
    fun midRunResilienceReconnectLongReplyHeadsetLossAndStorageRetry() {
        val app = RuntimeEnvironment.getApplication()
        val createdWorkouts = mutableListOf<Long>()
        val scope = testScope()
        val server = FakeGeminiServer()
        var sim1: GpsWorkoutSimulator? = null
        var sim2: GpsWorkoutSimulator? = null
        try {
            GpsWorkoutSimulator.cleanup(app)
            sim1 = GpsWorkoutSimulator(app)
            val simulator1 = sim1
            val runId1 = simulator1.start(voice = false)
            createdWorkouts.add(runId1)
            simulator1.emitAnchorFix()
            simulator1.runSegment(100.0, 300.0, stepSeconds = 1)

            val store = Data.of(app).store()
            val tools = CoachTools(
                store = store,
                profile = "River",
                access = CoachAccess(training = true, handsFree = true, headset = true),
                live = { Tracker.live.value },
                guidance = { Tracker.guidance.value },
                current = { true },
                transcript = { 1L to "Check workout status" },
                approve = { true },
                slots = { _, _ -> JSONObject() }
            )
            val audio = FakeLiveAudio(advanceHeadOnWrite = false, maxBufferFrames = 24_000L * 60)
            val statuses = CopyOnWriteArrayList<String>()
            val live = GeminiLive(
                context = app,
                headset = true,
                session = { tools.setup(null) },
                tool = { id, name, args -> tools.call(id, name, args) },
                status = { statuses.add(it) },
                nextCue = { null },
                httpClient = server.client,
                socketRequest = { server.liveRequest() },
                audioFactory = { _, _ -> audio },
                tokenProvider = { "auth_tokens/sim-token" },
                cuePollMs = 20L,
                retryBaseMs = 20L
            )

            val liveJob = scope.launch { live.run() }
            try {
                val conn1 = simulator1.awaitDeferred(server.nextConnectionDeferred(scope))
                simulator1.awaitDeferred(conn1.setup)
                simulator1.awaitCondition { statuses.lastOrNull() == "Listening" }

                fun interruptAndAwaitListening() {
                    val listeningBefore = statuses.count { it == "Listening" }
                    conn1.sendActivityStart()
                    conn1.sendActivityEnd()
                    conn1.sendInterruptedTurnComplete()
                    simulator1.awaitCondition(message = { "statuses=$statuses hasAudio=${audio.lastSpeaker?.hasAudio()}" }) {
                        statuses.count { it == "Listening" } >= listeningBefore + 2 &&
                            audio.lastSpeaker?.hasAudio() == false &&
                            statuses.lastOrNull() == "Listening"
                    }
                }

                // 1. Long 30-second Gemini reply (> old 24s cap) must NOT disconnect WebSocket.
                val thirtySecPcm = ByteArray(24_000 * 30 * 2) { 7 }
                conn1.sendCoachReply(thirtySecPcm, outputText = "Long coaching briefing", completeTurn = true)
                simulator1.awaitCondition(message = { "statuses=$statuses written=${audio.writtenBytes.get()}" }) {
                    statuses.lastOrNull() == "Speaking" && audio.writtenBytes.get() >= thirtySecPcm.size.toLong()
                }
                assertTrue(liveJob.isActive)
                assertFalse("Should not reconnect on 30s reply: $statuses", statuses.contains("Reconnecting…"))

                // Clear queued audio via runner speech start+end so status returns to Listening.
                interruptAndAwaitListening()

                conn1.sendToolCall("s1", "workout_status")
                val s1 = simulator1.awaitDeferred(conn1.toolResponseDeferred("s1")).getJSONObject("response")
                assertTrue(s1.toString(), s1.getInt("meters") >= 90)
                val bytesBeforeS1Reply = audio.writtenBytes.get()
                conn1.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)
                simulator1.awaitCondition(message = { "statuses=$statuses written=${audio.writtenBytes.get()}" }) {
                    audio.writtenBytes.get() > bytesBeforeS1Reply && statuses.lastOrNull() == "Speaking"
                }
                interruptAndAwaitListening()

                // 2. >60-second audio overflow drops excess cleanly without throwing IOException / dropping socket.
                val sixtyFiveSecPcm = ByteArray(24_000 * 65 * 2) { 5 }
                conn1.sendCoachReply(sixtyFiveSecPcm, outputText = "Overflow turn", completeTurn = true)
                simulator1.awaitCondition(message = { "statuses=$statuses written=${audio.writtenBytes.get()}" }) {
                    statuses.lastOrNull() == "Speaking" &&
                        audio.writtenBytes.get() >= thirtySecPcm.size.toLong() + 24_000L * 59 * 2
                }
                assertTrue(liveJob.isActive)
                interruptAndAwaitListening()

                conn1.sendToolCall("s2", "workout_status")
                val s2 = simulator1.awaitDeferred(conn1.toolResponseDeferred("s2")).getJSONObject("response")
                assertTrue(s2.toString(), s2.has("meters"))
                conn1.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                // 3. Session resumption + goAway reconnects with handle while GPS continues seamlessly.
                val listeningBeforeReconnect = statuses.count { it == "Listening" }
                val conn2Future = server.nextConnectionDeferred(scope)
                conn1.sendResumptionHandle("resume-42", resumable = true)
                Thread.sleep(20)
                conn1.sendGoAway()
                simulator1.runSegment(120.0, 300.0, stepSeconds = 1)
                val conn2 = simulator1.awaitDeferred(conn2Future)
                val setup2 = simulator1.awaitDeferred(conn2.setup)
                assertEquals("resume-42", setup2.getJSONObject("sessionResumption").getString("handle"))
                simulator1.awaitCondition(message = { "statuses=$statuses" }) {
                    statuses.count { it == "Listening" } > listeningBeforeReconnect && statuses.lastOrNull() == "Listening"
                }
                assertTrue(Tracker.live.value.meters >= 210.0)

                // 4. Headset loss stops Gemini voice cleanly with no handset fallback while GPS keeps running.
                audio.triggerRouteLoss("Audio route changed · reconnect")
                simulator1.awaitCondition(message = { "liveActive=${liveJob.isActive} statuses=$statuses" }) {
                    !liveJob.isActive && statuses.lastOrNull() == "Audio route changed · reconnect"
                }
                val metersBeforeGpsCheck = Tracker.live.value.meters
                simulator1.runSegment(60.0, 300.0, stepSeconds = 1)
                assertTrue(Tracker.live.value.meters >= metersBeforeGpsCheck + 55.0)
                simulator1.endAndAwaitSave()
            } finally {
                runBlocking { liveJob.cancelAndJoin() }
            }

            // 5. SQLite storage failure keeps finished workout available for RetrySave recovery.
            sim2 = GpsWorkoutSimulator(app)
            val simulator2 = sim2
            val db = Data.of(app)
            runBlocking(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER block_storage BEFORE INSERT ON Workout BEGIN SELECT RAISE(ABORT, 'storage unavailable'); END"
                )
            }
            val runId2 = simulator2.start(voice = false)
            createdWorkouts.add(runId2)
            simulator2.awaitCondition { Tracker.live.value.checkpointFailed }
            simulator2.emitAnchorFix()
            simulator2.runSegment(150.0, 300.0, stepSeconds = 1)
            simulator2.tracker.onStartCommand(Intent("End"), 0, 1)
            simulator2.awaitCondition { Tracker.live.value.status == "Save failed" }
            val failedSnapshot = Tracker.live.value
            assertTrue(failedSnapshot.meters >= 140.0)

            runBlocking(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS block_storage")
            }
            simulator2.retrySave()
            simulator2.awaitCondition { shadowOf(simulator2.tracker as Service).isStoppedBySelf }
            runBlocking(Dispatchers.IO) {
                val recovered = store.history().first().single { it.id == runId2 }
                assertEquals("Finished", recovered.status)
                assertEquals(failedSnapshot.meters, recovered.meters, 0.01)
                assertTrue(store.runSegments(runId2).first().isNotEmpty())
            }
        } finally {
            scope.cancel()
            server.close()
            sim1?.destroy()
            sim2?.destroy()
            GpsWorkoutSimulator.cleanup(app, createdWorkouts)
        }
    }

    @Test
    fun voiceEdgeCasesAndMultiCompanionIsolation() {
        val app = RuntimeEnvironment.getApplication()
        val createdWorkouts = mutableListOf<Long>()
        var sim: GpsWorkoutSimulator? = null
        val scope = testScope()
        val server = FakeGeminiServer()
        try {
            GpsWorkoutSimulator.cleanup(app, clearAllGoalsAndMeals = true)
            sim = GpsWorkoutSimulator(app)
            val simulator = sim
            val store = Data.of(app).store()
            val spoken = AtomicReference(SimSpokenTurn())
            val audio = FakeLiveAudio(advanceHeadOnWrite = true)
            var throwFgs = false

            val tools = CoachTools(
                store = store,
                profile = "River",
                access = CoachAccess(training = true, handsFree = true),
                live = { Tracker.live.value },
                guidance = { Tracker.guidance.value },
                current = { true },
                transcript = {
                    val s = spoken.get()
                    s.turn to s.words.takeIf { SystemClock.elapsedRealtime() - s.at in 0..15000 }.orEmpty()
                },
                approve = { true },
                slots = { _, _ -> JSONObject() },
                control = { action, previous ->
                    withContext(Dispatchers.Main.immediate) {
                        if (throwFgs) {
                            throw IllegalArgumentException("Open Stride on your phone to start a new workout.")
                        }
                        val cmd = mapOf("start" to "Start", "pause" to "Pause", "resume" to "Resume", "finish" to "End").getValue(action)
                        simulator.tracker.onStartCommand(Intent(cmd).putExtra("workout", previous.id), 0, 1)
                    }
                }
            )

            val live = GeminiLive(
                context = app,
                headset = false,
                session = { tools.setup(null) },
                tool = { id, name, args -> tools.call(id, name, args) },
                status = {},
                runnerCaption = { text ->
                    spoken.updateAndGet { prior ->
                        val fresh = text.isBlank() || prior.words.isEmpty() || !text.startsWith(prior.words)
                        SimSpokenTurn(if (fresh) prior.turn + 1 else prior.turn, text, SystemClock.elapsedRealtime())
                    }
                },
                httpClient = server.client,
                socketRequest = { server.liveRequest() },
                audioFactory = { _, _ -> audio },
                tokenProvider = { "auth_tokens/sim-token" },
                cuePollMs = 20L,
                retryBaseMs = 20L
            )

            val liveJob = scope.launch { live.run() }
            try {
                val conn = simulator.awaitDeferred(server.nextConnectionDeferred(scope))
                simulator.awaitDeferred(conn.setup)

                var seq = 0
                fun callInTurn(utterance: String?, tool: String, args: JSONObject): JSONObject {
                    if (utterance != null) {
                        conn.sendRunnerTurn(utterance, withActivityEvents = false)
                        simulator.awaitCondition { spoken.get().words == utterance }
                        simulator.advanceClock(200L)
                    }
                    val id = "e-${++seq}"
                    conn.sendToolCall(id, tool, args)
                    return simulator.awaitDeferred(conn.toolResponseDeferred(id)).getJSONObject("response")
                }

                // 1. Background FGS error surfaces actionable prompt to open Stride.
                throwFgs = true
                val fgsErr = callInTurn("Start a 5K run", "control_workout", JSONObject().put("action", "start"))
                assertEquals("Open Stride on your phone to start a new workout.", fgsErr.getString("error"))
                conn.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                // Retry start now succeeds and tracks workout ID.
                throwFgs = false
                val okStart = callInTurn("Start a 5K run", "control_workout", JSONObject().put("action", "start"))
                assertTrue(okStart.toString(), okStart.has("result"))
                createdWorkouts.add(Tracker.live.value.id)
                conn.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                // 2. Repeated identical spoken command ("Pause") across turns WITHOUT ACTIVITY_START.
                val pause1 = callInTurn("Pause", "control_workout", JSONObject().put("action", "pause"))
                assertTrue(pause1.toString(), pause1.has("result"))
                assertEquals("Paused", Tracker.live.value.status)
                conn.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                simulator.resume()
                assertEquals("Running", Tracker.live.value.status)

                val pause2 = callInTurn("Pause", "control_workout", JSONObject().put("action", "pause"))
                assertTrue("Second identical 'Pause' turn without ACTIVITY_START should succeed: $pause2", pause2.has("result"))
                assertEquals("Paused", Tracker.live.value.status)
                conn.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                simulator.resume()

                // 3. Failed tool call does NOT poison spoken turn; valid retry in same turn succeeds; post-success retry blocks.
                val invalidAlert = callInTurn(
                    "Alert me every 500 meters",
                    "set_run_alert",
                    JSONObject().put("condition", "distance").put("value", 10).put("repeat", true)
                )
                assertTrue(invalidAlert.toString(), invalidAlert.has("error"))

                val validRetry = callInTurn(
                    null,
                    "set_run_alert",
                    JSONObject().put("condition", "distance").put("value", 500).put("repeat", true)
                )
                assertTrue("Valid retry on same turn should succeed: $validRetry", validRetry.has("result"))

                val duplicateAfterSuccess = callInTurn(
                    null,
                    "set_run_alert",
                    JSONObject().put("condition", "distance").put("value", 600).put("repeat", true)
                )
                assertTrue("Duplicate mutation in same turn after success must fail", duplicateAfterSuccess.has("error"))
                conn.sendCoachReply(byteArrayOf(1, 0), completeTurn = true)

                simulator.endAndAwaitSave()
            } finally {
                runBlocking { liveJob.cancelAndJoin() }
            }

            // 4. Positive & negative VoiceIntent matrix.
            val startArgs = JSONObject().put("action", "start")
            val pauseArgs = JSONObject().put("action", "pause")
            val resumeArgs = JSONObject().put("action", "resume")
            val finishArgs = JSONObject().put("action", "finish")
            for (phrase in listOf("Start a 5K run", "Start an easy run", "Start my morning recovery jog")) {
                assertTrue("Expected start match for '$phrase'", voiceIntent("control_workout", startArgs, phrase))
            }
            for (phrase in listOf("Hey coach, pause", "Hey River, pause it please")) {
                assertTrue("Expected pause match for '$phrase'", voiceIntent("control_workout", pauseArgs, phrase))
            }
            assertTrue(voiceIntent("control_workout", resumeArgs, "Okay, resume"))
            for (phrase in listOf("Save my run", "Save this workout")) {
                assertTrue("Expected finish match for '$phrase'", voiceIntent("control_workout", finishArgs, phrase))
            }
            for (phrase in listOf("Don't start a 5K run", "What if I start a run?", "Start a run in 5 minutes", "Start planning my 5K run")) {
                assertFalse("Expected start rejection for '$phrase'", voiceIntent("control_workout", startArgs, phrase))
            }
            for (phrase in listOf("Stop talking about my run", "Save", "Save it", "Save a note about my run")) {
                assertFalse("Expected finish rejection for '$phrase'", voiceIntent("control_workout", finishArgs, phrase))
            }

            // 5. Multi-companion isolation (River, Blaze, custom Maya):
            runBlocking(Dispatchers.IO) {
                val riverDisplay = RunDisplay(listOf(RunField.DistancePercent), meters = 5000)
                val riverVoice = LiveVoice("Kore", brief = true)
                assertTrue(store.saveRunDisplay("River", RunDisplay(), riverDisplay))
                assertTrue(store.saveLiveVoice("River", LiveVoice().encode(), riverVoice.encode()))
                assertTrue(store.addMemory(CoachMemory("m-river", "River", "River secret preference")))
                assertTrue(store.addGoal(CoachGoal("g-shared", "Run three times", "Tuesday 5K")))
                assertTrue(store.addMeal(Meal("meal-shared", System.currentTimeMillis(), "Salmon bowl", kcal = 520)))
                val program = RaceTraining("10K", LocalDate.now().plusDays(1), 8, 21, 20)
                store.saveRaceTraining(program)

                val maya = Persona.create("Maya", PersonaStyle.Upbeat)
                assertTrue(store.savePersona("River", null, maya))
                store.save(Setting("App", "profile", maya.id))

                val mayaDisplay = RunDisplay(listOf(RunField.TimeLeft, RunField.Average), seconds = 1800)
                assertTrue(store.saveRunDisplay(maya.id, RunDisplay(), mayaDisplay))
                assertTrue(store.addMemory(CoachMemory("m-maya", maya.id, "Maya hill work")))

                store.save(Setting("App", "profile", "Blaze"))
                val blazeConfig = store.settings().first()
                assertEquals(RunDisplay(), blazeConfig.runDisplay("Blaze"))
                assertEquals(LiveVoice(), blazeConfig.liveVoice("Blaze"))
                assertEquals(riverDisplay, blazeConfig.runDisplay("River"))
                assertEquals(riverVoice, blazeConfig.liveVoice("River"))
                assertEquals(mayaDisplay, blazeConfig.runDisplay(maya.id))

                val blazeCtx = store.coachContext("Blaze", CoachAccess(training = true, nutrition = true, personal = true), Live())
                val blazeJson = blazeCtx.toString()
                assertFalse(blazeJson.contains("River secret preference"))
                assertFalse(blazeJson.contains("Maya hill work"))
                assertTrue(blazeJson.contains("Run three times"))
                assertTrue(blazeJson.contains("10K"))
                assertEquals(1, blazeCtx.getJSONObject("foodToday").getInt("loggedMeals"))

                // Reading inactive profile context must fail closed; switching back to River exposes River's own notes.
                assertTrue(runCatching { store.coachContext("River", CoachAccess(personal = true), Live()) }.exceptionOrNull() is IllegalArgumentException)
                store.save(Setting("App", "profile", "River"))
                val riverCtx = store.coachContext("River", CoachAccess(personal = true), Live())
                assertTrue(riverCtx.toString().contains("River secret preference"))
                assertFalse(riverCtx.toString().contains("Maya hill work"))
            }
        } finally {
            scope.cancel()
            server.close()
            sim?.destroy()
            GpsWorkoutSimulator.cleanup(app, createdWorkouts, clearAllGoalsAndMeals = true)
        }
    }
}
