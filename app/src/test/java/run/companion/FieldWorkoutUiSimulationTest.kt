package run.companion

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
class FieldWorkoutUiSimulationTest {
    @get:Rule
    val screen = createAndroidComposeRule<Home>()

    private fun openTab(tab: String) {
        screen.onNode(hasText(tab) and hasClickAction()).performClick()
    }

    @Test
    fun liveRunScreenUpdatesWithSpoofedGpsRaceCardAndRouteFollowing() {
        val app = RuntimeEnvironment.getApplication()
        val store = Data.of(app).store()
        val refId = System.currentTimeMillis() - 600_000L
        val createdWorkouts = mutableListOf(refId)
        var sim: GpsWorkoutSimulator? = null
        try {
            GpsWorkoutSimulator.cleanup(app)
            val display = RunDisplay(
                listOf(RunField.DistancePercent, RunField.Duration, RunField.Average, RunField.Current),
                meters = 5000
            )
            val routePoints = listOf(
                LocalTrackPoint(refId, 0L, 0, 37.7749, -122.4194),
                LocalTrackPoint(refId, 300_000L, 0, 37.7749 + 1000.0 / 111_132.954, -122.4194)
            )
            runBlocking(Dispatchers.IO) {
                store.saveRunDisplay("River", RunDisplay(), display)
                store.save(Workout(refId, 300_000L, 1000.0, "Finished"))
                routePoints.forEach { store.saveTrackPoint(it) }
            }

            // Select the recorded route from History -> Routes -> Follow this route.
            openTab("History")
            screen.onNodeWithText("Routes").performScrollTo().performClick()
            val dateLabel = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                .format(java.util.Date(refId))
            val inSheet = hasAnyAncestor(isDialog())
            val courseNode = hasText(dateLabel) and hasClickAction() and inSheet
            screen.waitUntil(5000) {
                screen.onAllNodes(courseNode).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNode(courseNode).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val followBtn = hasText("Follow this route") and isEnabled() and inSheet
            screen.waitUntil(5000) {
                screen.onAllNodes(followBtn).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNode(followBtn).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            screen.waitUntil(5000) {
                screen.onAllNodes(hasText("Start a run to see your position.")).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNodeWithText("Start a run to see your position.").performScrollTo().assertIsDisplayed()

            // Start real Tracker + GpsWorkoutSimulator and start 5K RaceCoach pacing.
            sim = GpsWorkoutSimulator(app, startLat = 37.7749, startLon = -122.4194, startAlt = 20.0)
            val simulator = sim
            val liveRunId = simulator.start(voice = false)
            createdWorkouts.add(liveRunId)
            simulator.emitAnchorFix()
            val racePlan = Tracker.guidance.value.race.preview(
                RaceRequest("5K", 2100, "start", "elapsed", 300, mixed = false),
                Tracker.live.value
            )
            Tracker.guidance.value.race.start(racePlan, Tracker.live.value)

            // Run 1010m North right along the reference route (guarantees >= 1000m -> 20% of 5K).
            simulator.runSegment(1010.0, 360.0, bearingDeg = 0.0, stepSeconds = 2)
            screen.waitForIdle()
            screen.waitUntil(5000) {
                screen.onAllNodes(hasText("20%")).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNodeWithText("20%").performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("5K · 35:00 target").performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("On route").performScrollTo().assertIsDisplayed()

            // Move 140m East off-route and verify live UI banner updates.
            simulator.runSegment(140.0, 360.0, bearingDeg = 90.0, stepSeconds = 2)
            screen.waitForIdle()
            screen.waitUntil(5000) {
                screen.onAllNodes(hasText("Off route · ", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNodeWithText("Off route · ", substring = true).performScrollTo().assertIsDisplayed()

            simulator.endAndAwaitSave()
        } finally {
            sim?.destroy()
            GpsWorkoutSimulator.cleanup(app, createdWorkouts)
        }
    }

    @Test
    fun finishedSimulatedRunDisplaysRecapAndMeasuredSplits() {
        val app = RuntimeEnvironment.getApplication()
        val createdWorkouts = mutableListOf<Long>()
        var sim: GpsWorkoutSimulator? = null
        try {
            GpsWorkoutSimulator.cleanup(app)
            sim = GpsWorkoutSimulator(app, startLat = 37.7749, startLon = -122.4194, startAlt = 20.0)
            val simulator = sim
            val runId = simulator.start(voice = false)
            createdWorkouts.add(runId)
            simulator.emitAnchorFix()
            simulator.runSegment(2200.0, paceSecondsPerKm = 300.0, bearingDeg = 0.0, stepSeconds = 1)
            simulator.endAndAwaitSave()
            assertEquals(0L, Tracker.live.value.id)

            val store = Data.of(app).store()
            val saved = runBlocking(Dispatchers.IO) { store.history().first().single { it.id == runId } }
            assertEquals("Finished", saved.status)
            assertTrue(saved.meters in 2190.0..2220.0)
            val expectedKm = "%.2f km".format(saved.meters / 1000.0)

            screen.waitForIdle()
            openTab("History")
            screen.waitUntil(5000) {
                screen.onAllNodesWithText("View recap").fetchSemanticsNodes().isNotEmpty()
            }
            screen.onAllNodesWithText("View recap")[0].performScrollTo().performClick()

            screen.waitUntil(5000) {
                screen.onAllNodesWithText("Km 1").fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNodeWithText("Run recap").performScrollTo().assertIsDisplayed()
            screen.onNodeWithText(expectedKm).performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("Splits").performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("Km 1").performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("Km 2").performScrollTo().assertIsDisplayed()
        } finally {
            sim?.destroy()
            GpsWorkoutSimulator.cleanup(app, createdWorkouts)
        }
    }
}
