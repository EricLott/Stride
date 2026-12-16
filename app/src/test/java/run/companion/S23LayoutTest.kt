package run.companion

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performSemanticsAction
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Render the real activity at Galaxy S23 screen size. Fixtures stay in the test database. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class S23LayoutTest {
    @get:Rule val screen = createAndroidComposeRule<Home>()

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
    fun dayScreens() = render("day")

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-night-xxhdpi")
    fun nightScreens() = render("night")

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
    fun firstFiveKPostcardInSavedRecap() {
        val id=LocalDate.of(2020,1,1).atTime(9,30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking { Data.of(screen.activity).store().save(Workout(id,1_876_000L,5_030.0,"Finished")) }
        openTab("History")
        val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(id))
        val recap = hasText("View recap") and hasAnySibling(hasText(date))
        screen.waitUntil(5000){screen.onAllNodes(recap).fetchSemanticsNodes().isNotEmpty()}
        screen.onNode(recap).performScrollTo().performClick()
        screen.onNodeWithText("Your first 5K in Stride").performScrollTo()
        capture("day","postcard")
    }

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
    fun opensPostcardCollectionAndTheRunThatEarnedIt(){
        val zone=ZoneId.systemDefault()
        fun fixture(day:Int,meters:Double)=Workout(LocalDate.of(2025,9,day)
            .atTime(9,30).atZone(zone).toInstant().toEpochMilli(),600_000,meters,"Finished")
        val back=fixture(14,800.0)
        val store=Data.of(screen.activity).store()
        runBlocking{for(run in listOf(fixture(1,1200.0),fixture(3,5010.0),back))store.save(run)}
        openTab("History")
        val collection=hasText("Postcards (",substring=true) and hasClickAction()
        screen.onNode(collection).performScrollTo().performClick()
        val date=LocalDate.of(2025,9,14).format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
        val card=hasText(date) and hasText("Welcome back") and hasClickAction()
        screen.waitUntil(5000){screen.onAllNodes(card).fetchSemanticsNodes().isNotEmpty()}
        screen.waitForIdle()
        val sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!
        capture("day","postcard-collection",sheet)
        screen.onNode(card).performSemanticsAction(SemanticsActions.OnClick)
        val title=hasText("Run recap")
        screen.waitUntil(5000){screen.onAllNodes(title).fetchSemanticsNodes().isNotEmpty()}
        screen.onNodeWithText("0.80 km").assertExists()
        screen.onNodeWithText("Welcome back").performScrollTo()
    }

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
    fun startsAuroraExpeditionAndUnfoldsTheCompletedPostcard(){
        val database=Data.of(screen.activity)
        val store=database.store()
        val before=runBlocking{store.settings().first().find{it.owner==AURORA_OWNER && it.name==AURORA_DEPARTURE}}
        var fixtureId:Long?=null
        var originalWorkout:Workout?=null
        try{
            if(before!=null)runBlocking{store.clear(AURORA_OWNER,AURORA_DEPARTURE)}
            openTab("Trail")
            screen.onNodeWithText("River to the Aurora").performScrollTo().assertIsDisplayed()
            screen.waitUntil(5000){screen.onAllNodes(hasText("Start expedition")).fetchSemanticsNodes().isNotEmpty()}
            screen.onNodeWithText("Start expedition").performScrollTo().performClick()
            val settings=runBlocking{withTimeout(5000){store.settings().first{it.auroraDeparture()!=null}}}
            val departure=checkNotNull(settings.auroraDeparture())
            screen.onNodeWithText("Postcard complete").assertDoesNotExist()
            val id=departure.startedAt
            assertTrue("The saved run must start on or after departure and by now",id<=System.currentTimeMillis())
            val minutes=departure.minutesPerStop*3L
            originalWorkout=runBlocking{store.history().first().find{it.id==id}}
            fixtureId=id
            runBlocking{store.save(Workout(id,minutes*60_000,minutes*150.0,"Finished"))}
            val complete=hasText("Postcard complete")
            screen.waitUntil(5000){screen.onAllNodes(complete).fetchSemanticsNodes().isNotEmpty()}
            screen.onNode(complete).performScrollTo().assertIsDisplayed()
            capture("day","aurora-expedition")
            screen.onNode(hasText("Aurora lookout") and hasClickAction()).performScrollTo().performClick()
            val inSheet=hasAnyAncestor(isDialog())
            val name=hasText("Aurora lookout") and inSheet
            screen.waitUntil(5000){screen.onAllNodes(name).fetchSemanticsNodes().isNotEmpty()}
            screen.onNode(name).assertIsDisplayed()
            screen.onNode(hasContentDescription("The field duck beneath the northern lights") and inSheet).assertIsDisplayed()
            screen.onNode(hasText("The duck unfolds the map. The green line across the sky follows the same bend as the river.") and inSheet).assertIsDisplayed()
            capture("day","aurora-lookout",org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!)
            screen.onNodeWithText("Fold postcard").performSemanticsAction(SemanticsActions.OnClick)
        }finally{
            runBlocking(kotlinx.coroutines.Dispatchers.IO){
                fixtureId?.let{id->
                    val prior=originalWorkout
                    if(prior!=null)store.save(prior)
                    else database.openHelper.writableDatabase.delete("Workout","id = ?",arrayOf<Any>(id))
                }
                if(before==null)store.clear(AURORA_OWNER,AURORA_DEPARTURE) else store.save(before)
            }
        }
    }

    @Test
    @Config(sdk=[33],qualifiers="w360dp-h780dp-notnight-xxhdpi")
    fun gpsTrackSavingStartsOffAndRequiresSelectionInTrainingSettings(){
        val prefs=screen.activity.getSharedPreferences("connection",0)
        val hadValue=prefs.contains("savePrivateTrack")
        val original=prefs.getBoolean("savePrivateTrack",false)
        try{
            prefs.edit().remove("savePrivateTrack").commit()
            openTab("Settings")
            screen.onNodeWithText("Training").performScrollTo().performClick()
            val toggle=screen.onNodeWithText("Save GPS tracks on this phone")
            toggle.performScrollTo().assertIsOff()
            assertTrue(!prefs.contains("savePrivateTrack"))
            toggle.performClick().assertIsOn()
            assertTrue(prefs.getBoolean("savePrivateTrack",false))
            toggle.performClick().assertIsOff()
            assertTrue(!prefs.getBoolean("savePrivateTrack",true))
        }finally{
            val edit=prefs.edit()
            if(hadValue)edit.putBoolean("savePrivateTrack",original) else edit.remove("savePrivateTrack")
            edit.commit()
        }
    }

    @Test
    @Config(sdk=[33],qualifiers="w360dp-h780dp-notnight-xxhdpi")
    fun followsRecordedCourseFromHistoryAndErasesOnlyItsCoordinates(){
        val db=Data.of(screen.activity)
        val store=db.store()
        val id=LocalDate.of(2019,4,12).atTime(10,42).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val fixture=Workout(id,240_000,420.0,"Finished")
        val track=listOf(LocalTrackPoint(id,1_000,0,0.001,0.001),LocalTrackPoint(id,61_000,0,0.002,0.002))
        val date=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,java.text.DateFormat.SHORT)
            .format(java.util.Date(id))
        val inSheet=hasAnyAncestor(isDialog())
        val course=hasText(date) and hasClickAction() and inSheet
        fun selectFixture(){
            openTab("History")
            screen.onNodeWithText("Routes").performScrollTo().performClick()
            val all=hasText("All routes") and inSheet
            screen.waitUntil(5000){screen.onAllNodes(course).fetchSemanticsNodes().isNotEmpty() ||
                screen.onAllNodes(all).fetchSemanticsNodes().isNotEmpty()}
            if(screen.onAllNodes(all).fetchSemanticsNodes().isNotEmpty())screen.onNode(all).performScrollTo().performClick()
            screen.onNode(course).performScrollTo().performClick()
        }
        check(runBlocking{store.insertCheckpoint(fixture)}!=-1L){"Expected an unused test run ID"}
        try{
            runBlocking{track.forEach{store.saveTrackPoint(it)}}
            selectFixture()
            screen.waitUntil(5000){screen.onAllNodes(hasText("Follow this route") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            screen.onNodeWithText("Follow this route").performScrollTo().performClick()
            val ready=hasText("Start a run to see your position.")
            screen.waitUntil(5000){screen.onAllNodes(ready).fetchSemanticsNodes().isNotEmpty()}
            screen.onNode(ready).performScrollTo().assertIsDisplayed()
            screen.onNodeWithText("Stop following").performScrollTo().performClick()
            selectFixture()
            screen.onNodeWithText("Erase this GPS track").performScrollTo().performClick()
            assertEquals(track,runBlocking{store.trackPoints(id).first()})
            screen.onNodeWithText("Keep track").performScrollTo().performClick()
            assertEquals(track,runBlocking{store.trackPoints(id).first()})
            screen.onNodeWithText("Erase this GPS track").performScrollTo().performClick()
            screen.onNodeWithText("Erase coordinates").performScrollTo().performClick()
            runBlocking{withTimeout(5000){store.trackPoints(id).first{it.isEmpty()}}}
            assertEquals(fixture,runBlocking{store.history().first().single{it.id==id}})
        }finally{
            runBlocking(kotlinx.coroutines.Dispatchers.IO){
                db.openHelper.writableDatabase.delete("Workout","id = ?",arrayOf<Any>(id))
            }
        }
    }

    @Test
    @Config(sdk=[33],qualifiers="w360dp-h780dp-notnight-xxhdpi")
    fun savesWeeklyGoalAndManualRunThroughThePhoneForms(){
        val db=Data.of(screen.activity)
        val store=db.store()
        val original=runBlocking{store.settings().first().goals(LogPeriod.Week)}
        val before=runBlocking{store.history().first().map{it.id}.toSet()}
        fun enter(label:String,value:String){
            screen.onNode(hasText(label) and hasSetTextAction()).performScrollTo().performTextReplacement(value)
        }
        try{
            openTab("Trail")
            screen.onNodeWithText("Personal goals").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val edit=(hasText("Set targets") or hasText("Edit targets")) and hasClickAction()
            screen.waitUntil(5000){screen.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty()}
            screen.onNode(edit).performScrollTo().performClick()
            enter("Distance (km)","12.5")
            enter("Active minutes","90")
            enter("Number of runs","3")
            screen.onNodeWithText("Save targets").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            runBlocking{withTimeout(5000){store.settings().first{it.goals(LogPeriod.Week)==PersonalTargets(12.5,90.0,3)}}}
            screen.onNode(hasText("Close") and hasAnyAncestor(isDialog())).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            openTab("History")
            screen.onNodeWithText("Add or export activities").performScrollTo().performClick()
            screen.onNodeWithText("Add a manual run").performScrollTo().performClick()
            enter("Distance (km)","2.731")
            enter("Active minutes","17")
            enter("Seconds","11")
            screen.onNodeWithText("Save manual run").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            val rows=runBlocking{withTimeout(5000){store.history().first{items->items.any{it.id !in before && it.manual}}}}
            val manual=rows.single{it.id !in before && it.manual}
            assertEquals(2731.0,manual.meters,0.0001)
            assertEquals(1_031_000L,manual.ms)
            screen.waitUntil(5000){screen.onAllNodes(hasText("Manual run recap")).fetchSemanticsNodes().isNotEmpty()}
            screen.onNodeWithText("2.73 km").assertExists()
        }finally{
            runBlocking(kotlinx.coroutines.Dispatchers.IO){
                for(row in store.history().first().filter{it.id !in before && it.manual && it.ms==1_031_000L}){
                    db.openHelper.writableDatabase.delete("Workout","id = ?",arrayOf<Any>(row.id))
                }
                fun field(n:Double?)=n?.let{java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}.orEmpty()
                store.saveGoals(LogPeriod.Week,field(original.km),field(original.minutes),original.frequency?.toString().orEmpty())
            }
        }
    }

    @Test
    @Config(sdk = [33], qualifiers = "w360dp-h780dp-notnight-xxhdpi")
    fun savesMealFromCoachWithoutMicrophoneOrProvider() {
        val store = Data.of(screen.activity).store()
        val original = runBlocking { store.meals().first().map { it.id }.toSet() }
        val food = "Oats with berries"
        val dialog = hasAnyAncestor(isDialog())
        fun enter(label: String, value: String) {
            screen.onNode(hasText(label) and hasSetTextAction() and dialog)
                .performScrollTo().performTextReplacement(value)
        }
        try {
            openTab("Coach")
            screen.onNode(hasText("Meals") and hasClickAction()).performScrollTo().performClick()
            screen.onNodeWithText("Add meal").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            enter("Food or drink", food)
            enter("Portion (optional)", "1 bowl")
            enter("Calories (kcal)", "340")
            screen.onNode(hasText("Save") and hasClickAction() and dialog)
                .assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
            screen.waitUntil(5000) {
                screen.onAllNodes(hasText(food) and !dialog).fetchSemanticsNodes().isNotEmpty()
            }
            screen.onNodeWithText(food).performScrollTo().assertIsDisplayed()
            val meal = runBlocking { store.meals().first().single { it.id !in original && it.food == food } }
            assertEquals("1 bowl", meal.portion)
            assertEquals(340, meal.kcal)
            assertEquals(null, meal.proteinGrams)
            capture("day", "coach-meals")
        } finally {
            runBlocking {
                store.meals().first().filter { it.id !in original && it.food == food }.forEach { store.deleteMeal(it.id) }
            }
        }
    }

    private fun render(mode: String) {
        val store = Data.of(screen.activity).store()
        val now = LocalDate.now().atTime(9, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runBlocking {
            store.save(Setting("App", "profile", "River"))
            store.save(Workout(now - 86_400_000L, 1_876_000L, 5_030.0, "Finished"))
            store.save(Workout(now - 172_800_000L, 1_023_000L, 2_560.0, "Finished"))
        }
        screen.waitUntil(5000) { screen.onAllNodes(hasText("Companion · River")).fetchSemanticsNodes().isNotEmpty() }
        capture(mode, "run")
        for (tab in listOf("Coach", "Trail", "History", "Settings")) {
            openTab(tab)
            capture(mode, tab.lowercase())
        }
        if (mode == "day") {
            for ((companion, name) in listOf("Scout" to "scout", RD_PROFILE to "research")) {
                screen.onNodeWithText(companion).performClick()
                if (companion == RD_PROFILE) screen.onNodeWithText("Use Stride R&D").performSemanticsAction(SemanticsActions.OnClick)
                screen.waitUntil(5000) { screen.onAllNodes(hasText("✓ $companion")).fetchSemanticsNodes().isNotEmpty() }
                openTab("Run")
                capture(mode, name)
                openTab("Settings")
            }
        }
        openTab("Run")
        try {
            Tracker.audio.value = "Listening"
            Tracker.live.value = Live(42, 735000L, 2040.0, "Running", "GPS ±4 m", 355.0, true)
            screen.waitUntil(5000) { screen.onAllNodes(hasText("Pause")).fetchSemanticsNodes().isNotEmpty() }
            capture(mode, "active")
        } finally {
            Tracker.live.value = Live()
            Tracker.audio.value = "Off"
        }
    }

    private fun openTab(tab: String) = screen.onNode(hasText(tab) and hasClickAction()).performClick()

    private fun capture(mode: String, name: String, overlay:android.view.Window?=null) {
        screen.waitForIdle()
        var copyResult = PixelCopy.ERROR_UNKNOWN
        val bitmap = screen.runOnIdle {
            val window = screen.activity.window
            val view = window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { target ->
                PixelCopy.request(window, target, { copyResult = it }, Handler(Looper.getMainLooper()))
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Window pixel copy", PixelCopy.SUCCESS, copyResult)
        if(overlay!=null){
            val sheet=Bitmap.createBitmap(overlay.decorView.width,overlay.decorView.height,Bitmap.Config.ARGB_8888)
            copyResult=PixelCopy.ERROR_UNKNOWN
            screen.runOnIdle{PixelCopy.request(overlay,sheet,{copyResult=it},Handler(Looper.getMainLooper()))}
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Sheet pixel copy",PixelCopy.SUCCESS,copyResult)
            android.graphics.Canvas(bitmap).drawBitmap(sheet,0f,0f,null)
            sheet.recycle()
        }
        assertTrue("Expected a portrait phone viewport; got ${bitmap.width} × ${bitmap.height}",
            bitmap.width >= 1000 && bitmap.height > bitmap.width * 1.8)
        val directory = File("build/outputs/stride-previews")
        directory.mkdirs()
        File(directory, "$mode-$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
