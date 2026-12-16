package run.companion

import android.Manifest
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33],qualifiers="w411dp-h891dp")
class HomeRecoveryTest {
    @get:Rule val screen=createAndroidComposeRule<Home>()

    @Test fun trailStopOpensItsActualRunTotals() {
        val store=Data.of(screen.activity).store()
        val today=java.time.LocalDate.now()
        val id=today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        kotlinx.coroutines.runBlocking { store.save(Workout(id,600000,2000.0,"Finished")) }
        screen.onNodeWithText("Trail").performClick()
        val stop=screen.onNodeWithText("Completed · +20 XP")
        screen.waitUntil(5000){screen.onAllNodesWithText("Completed · +20 XP").fetchSemanticsNodes().isNotEmpty()}
        stop.performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        // The sheet enters in a separate window and can still be moving on the first frame.
        screen.waitUntil(5000){screen.onNodeWithText("1 saved run · 20 XP").isDisplayed()}
        screen.onNodeWithText("1 saved run · 20 XP").assertIsDisplayed()
        screen.onNodeWithText("2.00 km · 10:00 active").assertIsDisplayed()
        screen.onNodeWithText("Close").assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        screen.onNodeWithText("1 saved run · 20 XP").assertDoesNotExist()
    }

    @Test fun researchProfileRequiresExplicitSelection() {
        screen.onNodeWithText("Settings").performClick()
        screen.onNodeWithText(RD_PROFILE).performClick()
        screen.onNodeWithText("Use Stride R&D?").assertIsDisplayed()
        screen.onNodeWithText("Cancel").assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        screen.onNodeWithText("Use Stride R&D?").assertDoesNotExist()
        screen.onNodeWithText("✓ River").assertExists()
        screen.onNodeWithText(RD_PROFILE).performClick()
        screen.onNodeWithText("Use Stride R&D").assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        screen.onNodeWithText("Use Stride R&D?").assertDoesNotExist()
        screen.waitUntil(5000){screen.onAllNodesWithText("✓ "+RD_PROFILE).fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("Run").performClick()
        screen.onNodeWithText("Companion · "+RD_PROFILE).assertExists()
    }

    @Test fun interruptedRunTranscriptShowsBookmarkAndPriorReply() {
        val store=Data.of(screen.activity).store()
        kotlinx.coroutines.runBlocking {
            store.save(Workout(51803,35000,73.0,"Interrupted"))
            store.saveTranscript(TranscriptEntry(51803,"a","coach","Testing voice.",7000))
            store.saveTranscript(TranscriptEntry(51803,"b","runner","Mark that.",10000,true))
        }
        screen.onNodeWithText("History").performClick()
        screen.waitUntil(5000){screen.onAllNodesWithText("View transcript").fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("View transcript").performScrollTo().performClick()
        screen.waitUntil(5000){screen.onAllNodesWithText("Bookmarks (1)").fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("Bookmarks (1)").performClick()
        screen.onNodeWithText("Testing voice.").assertIsDisplayed()
        screen.onNodeWithText("0:10 · You · Bookmark").assertIsDisplayed()
        screen.onNodeWithText("Export text").assertIsEnabled()
        screen.runOnUiThread{screen.activity.onBackPressedDispatcher.onBackPressed()}
        screen.onNodeWithText("History").assertIsSelected()
        screen.waitUntil(5000){screen.onAllNodesWithText("View transcript").fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("View transcript").assertExists()
    }

    @Test fun permissionRecoveryOpensStrideSettings(){
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        Tracker.startError.value="Enable precise location, then tap Start run again."
        screen.onNodeWithText("Open app settings").performScrollTo().performClick()
        val intent=shadowOf(screen.activity).nextStartedActivity
        Assert.assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,intent.action)
        Assert.assertEquals("package:"+screen.activity.packageName,intent.dataString)
        Assert.assertEquals(0L,Tracker.live.value.id)
    }

    @Test fun profileDraftSurvivesRecreationAndProfileSwitch(){
        screen.onNodeWithText("Settings").performClick()
        val river=screen.onNode(hasSetTextAction() and hasText("Instructions · River"))
        river.performScrollTo().performTextInput("Keep my splits brief")
        screen.activityRule.scenario.recreate()
        river.assert(hasText("Keep my splits brief"))
        // Scroll the page first. The profile tiles are inside their own horizontal scroller.
        screen.onNodeWithText("Preferences").performScrollTo().assertIsDisplayed()
        screen.onNodeWithText("Scout").assertIsDisplayed().performClick()
        val scout=screen.onNode(hasSetTextAction() and hasText("Instructions · Scout"))
        screen.waitUntil(5000){screen.onAllNodes(hasSetTextAction() and hasText("Instructions · Scout")).fetchSemanticsNodes().isNotEmpty()}
        scout.performScrollTo().assert(hasText("Keep my splits brief").not())
        scout.performTextInput("Mention cadence")
        screen.onNodeWithText("Preferences").performScrollTo().assertIsDisplayed()
        screen.onNodeWithText("River").assertIsDisplayed().performClick()
        screen.waitUntil(5000){screen.onAllNodes(hasSetTextAction() and hasText("Instructions · River")).fetchSemanticsNodes().isNotEmpty()}
        river.assert(hasText("Keep my splits brief"))
    }

    @Test fun historyRecoversOrphanWithoutInterruptingActiveRun(){
        val store=Data.of(screen.activity).store()
        val orphan=Workout(401,132000,430.0,"Running")
        val active=Workout(402,35000,85.0,"Running")
        val previousXp=kotlinx.coroutines.runBlocking { store.history().first().filterNot { it.id==orphan.id || it.id==active.id }.sumOf{it.points()} }
        kotlinx.coroutines.runBlocking{store.save(orphan);store.save(active)}
        Tracker.live.value=Live(id=active.id,status="Running")
        try{
            screen.activityRule.scenario.recreate()
            screen.onNodeWithText("History").performClick()
            val summary="%.2f km   ·   %s   ·   %s".format(0.43,"2:12","Interrupted")
            screen.waitUntil(5000){screen.onAllNodesWithText(summary).fetchSemanticsNodes().isNotEmpty()}
            screen.onNodeWithText(summary).performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("%.2f km   ·   %s   ·   %s".format(0.085,"0:35","Running")).assertExists()
            screen.onNodeWithText("Trail").performClick()
            screen.onNodeWithText("$previousXp XP").assertExists()
        }finally{Tracker.live.value=Live()}
    }
    @Config(sdk=[33],qualifiers="w360dp-h640dp")
    @Test fun unfinishedSaveCanBeRetriedAfterReopeningRunScreen(){
        val app=RuntimeEnvironment.getApplication()
        Tracker.live.value=Live(id=1894,ms=180_000,meters=555.0,status="Save failed")
        try{
            screen.activityRule.scenario.recreate()
            screen.onNodeWithText("Retry save").assertIsDisplayed().performClick()
            Assert.assertEquals("RetrySave",shadowOf(app).nextStartedService.action)
            screen.onNodeWithText("Finish & save").assertDoesNotExist()
            screen.onNodeWithText("Resume").assertDoesNotExist()
        }finally{Tracker.live.value=Live()}
    }

    @Config(sdk=[33],qualifiers="w320dp-h480dp")
    @Test fun activeRunControlsStayPutWhenMetricsWrapOnASmallScreen(){
        Tracker.live.value=Live(id=1895,ms=60_000,meters=100.0,status="Running",gps="GPS ±3 m")
        try{
            val pause=screen.onNodeWithText("Pause").assertIsDisplayed()
            val startBounds=pause.getUnclippedBoundsInRoot()
            Tracker.live.value=Tracker.live.value.copy(ms=3_600_000,gps="Waiting for movement or GPS")
            screen.waitForIdle()
            screen.onNodeWithText("Waiting for movement or GPS    •    Voice Off").performScrollTo()
            Assert.assertEquals(startBounds,pause.assertIsDisplayed().getUnclippedBoundsInRoot())
            screen.onNodeWithText("Finish & save").assertIsDisplayed()
        }finally{Tracker.live.value=Live()}
    }

    @Test fun savedRunOpensARecapWithActualMetrics(){
        val store=Data.of(screen.activity).store()
        val run=Workout(9123,660000,2000.0,"Finished")
        kotlinx.coroutines.runBlocking{store.save(run)}
        screen.onNodeWithText("History").performClick()
        screen.waitUntil(5000){screen.onAllNodesWithText("View recap").fetchSemanticsNodes().isNotEmpty()}
        screen.onAllNodesWithText("View recap").onLast().performScrollTo().performClick()
        screen.onNodeWithText("Run recap").assertExists()
        screen.onNodeWithText("2.00 km").assertExists()
        screen.onNodeWithText("11:00").assertExists()
        screen.onNodeWithText("5:30/km").assertExists()
        screen.onNodeWithText("21 XP earned").assertExists()
        screen.activityRule.scenario.recreate()
        screen.waitUntil(5000){screen.onAllNodesWithText("View history").fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("View history").performScrollTo().performClick()
        screen.onNodeWithText("History").assertIsSelected()
    }

    @Test fun audioSettingsAreReachableAndTrainingDraftSurvives(){
        screen.onNodeWithText("Settings").performClick()
        screen.onNodeWithText("Training").performClick()
        val goal=screen.onNode(hasSetTextAction() and hasText("Goal · All"))
        goal.performScrollTo().performTextInput("Jog for twenty minutes")
        screen.onNodeWithText("Audio").performScrollTo().performClick()
        screen.onNodeWithText("Speak kilometer splits in offline mode").assertIsDisplayed()
        screen.onNodeWithText("Training").performScrollTo().performClick()
        goal.assert(hasText("Jog for twenty minutes"))
    }
    @Test fun fitbitCanBeSelectedWithVoiceDisabled(){
        screen.onNodeWithText("Settings").performClick()
        screen.onNodeWithText("Audio").performClick()
        val voice=screen.onNodeWithText("Start legacy voice with a run")
        val watch=screen.onNodeWithText("Show Versa 2 heart rate")
        voice.performScrollTo().assertIsOn().performClick().assertIsOff()
        watch.performScrollTo().assertIsOff().performClick().assertIsOn()
        screen.onNodeWithText("Save connection").performScrollTo().assertIsNotEnabled()
        screen.onNodeWithText("Enter your Fitbit relay HTTPS address.").assertExists()
        // Credentials remain user-entered and are never needed to run GPS.
        watch.performScrollTo().performClick()
        screen.onNodeWithText("Save connection").performScrollTo().performClick()
        screen.onNodeWithText("Run").assertIsSelected()
        val prefs=screen.activity.getSharedPreferences("connection",0)
        Assert.assertFalse(prefs.getBoolean("voiceEnabled",true))
        Assert.assertFalse(prefs.getBoolean("fitbitHeartRate",true))
    }

    @Test fun gpsRecoveryOpensDeviceLocationSettings(){
        val app=RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(android.location.LocationManager::class.java)).setProviderEnabled("gps",false)
        Tracker.startError.value="Turn on device location, then tap Start run again."
        screen.onNodeWithText("Open location settings").performScrollTo().performClick()
        Assert.assertEquals(Settings.ACTION_LOCATION_SOURCE_SETTINGS,shadowOf(screen.activity).nextStartedActivity.action)
    }
}
