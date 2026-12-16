package run.companion

import android.Manifest
import androidx.room.Room
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CoachActionsTest {
    private lateinit var db: Data
    private lateinit var store: Store
    private val proposals = mutableListOf<CoachProposal>()
    private var active = true
    private var accept = false
    private var beforeApproval: suspend () -> Unit = {}
    private val tomorrow get() = LocalDate.now().plusDays(1)

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Data::class.java)
            .allowMainThreadQueries().build()
        store = db.store()
    }

    @After fun close() = db.close()

    private fun coach(
        access: CoachAccess,
        profile: String = "River",
        slots: suspend (LocalDate, Int) -> JSONObject = { _, _ -> throw AssertionError("Unexpected calendar read") }
    ): CoachTools {
        val guidance = RunGuidance()
        return CoachTools(store, profile, access, live = { Live() }, guidance = { guidance },
            current = { active }, transcript = { 0L to "" }, approve = {
                proposals.add(it)
                beforeApproval()
                accept
            }, slots = slots)
    }

    @Test fun agreedGoalsOutcomesAndNotesInformTheNextSession() = runBlocking {
        val access = CoachAccess(personal = true)
        val agent = coach(access)
        val goal = JSONObject().put("title","Read more").put("nextStep","Read a chapter after work")
        assertTrue(agent.call("no","add_goal",goal).has("error"))
        assertTrue(store.coachGoals().first().isEmpty())
        accept = true
        val id = agent.call("yes","add_goal",goal).getString("goalId")
        assertTrue(proposals.last().detail.contains("Read a chapter after work"))
        val update = JSONObject().put("goalId",id).put("completed",false)
            .put("nextStep","Read one page at lunch").put("note","Evening shift")
        assertTrue(agent.call("step","check_in",update).has("result"))
        assertTrue(agent.call("memory","remember",JSONObject().put("text","Prefer lunch breaks")).has("result"))
        val context = coach(access).call("refresh","get_context",JSONObject()).getJSONObject("personal")
        val saved = context.getJSONArray("goals").getJSONObject(0)
        assertEquals(id,saved.getString("id"))
        assertEquals(1,saved.getInt("skipped"))
        assertEquals("Read one page at lunch",saved.getString("next"))
        val checkIn = context.getJSONArray("checkIns").getJSONObject(0)
        assertEquals("Read a chapter after work",checkIn.getString("tried"))
        assertEquals("Evening shift",checkIn.getString("note"))
        assertEquals("Prefer lunch breaks",context.getJSONArray("approvedMemories").getString(0))
        store.save(Setting("App","profile","Scout"))
        assertTrue(agent.call("stale","get_context",JSONObject()).has("error"))
        val scout = coach(access,"Scout").call("fresh","get_context",JSONObject()).getJSONObject("personal")
        assertEquals(1,scout.getJSONArray("goals").length())
        assertEquals(0,scout.getJSONArray("approvedMemories").length())
    }

    @Test fun mealReviewHonorsDeclinesAndMissingNutrients() = runBlocking {
        val agent = coach(CoachAccess(nutrition = true))
        val meal = JSONObject().put("food","Porridge").put("portion","1 bowl").put("kcal",350)
        assertTrue(agent.call("no","log_meal",meal).has("error"))
        assertTrue(store.meals().first().isEmpty())
        assertTrue(proposals.single().detail.contains("350 kcal"))
        accept = true
        assertTrue(agent.call("yes","log_meal",meal).has("result"))
        assertTrue(agent.call("snack","log_meal",JSONObject().put("food","Apple")).has("result"))
        assertTrue(agent.call("invalid","log_meal",meal.put("kcal",-1)).has("error"))
        assertEquals(3,proposals.size)
        val report = agent.call("review","meal_log",JSONObject())
        assertEquals(2,report.getInt("loggedMeals"))
        assertEquals(1,report.getInt("kcalCoverage"))
        assertEquals(350,report.getInt("estimatedKcalTotal"))
        assertEquals(0,report.getInt("proteinCoverage"))
        assertTrue(report.isNull("estimatedProteinGramsTotal"))
        val context = agent.call("context","get_context",JSONObject())
        assertEquals(2,context.getJSONObject("foodToday").getInt("loggedMeals"))
        assertFalse(context.has("personal"))
        assertFalse(context.has("workout"))
    }

    @Test fun deniedSourcesAndStaleApprovalsCannotReadOrWrite() = runBlocking {
        val restricted = coach(CoachAccess())
        store.addMemory(CoachMemory("old","River","Private note"))
        store.addMeal(Meal("entry",System.currentTimeMillis(),"Private meal"))
        store.save(Setting("All","Goal","Private workout target"))
        val context = restricted.call("context","get_context",JSONObject())
        assertFalse(context.toString().contains("Private"))
        for (name in listOf("remember","log_meal","meal_log","workout_status","find_time","plan_time")) {
            assertTrue(restricted.call(name,name,JSONObject()).has("error"))
        }
        assertTrue(proposals.isEmpty())
        val agent = coach(CoachAccess(personal = true, nutrition = true))
        accept = true
        beforeApproval = { store.save(Setting("App","profile","Scout")) }
        assertTrue(agent.call("late","log_meal",JSONObject().put("food","Do not save")).has("error"))
        assertEquals(1,store.meals().first().size)
        store.save(Setting("App","profile","River"))
        beforeApproval = { active = false }
        assertTrue(agent.call("ended","remember",JSONObject().put("text","Do not save")).has("error"))
        assertEquals(1,store.memories("River").first().size)
    }

    @Test fun freeWindowsExcludeOverlapsAndRequireCalendarAccess() = runBlocking {
        val minute = 60_000L
        val busy = listOf(55L to 75L, 25L to 45L, 40L to 60L, 110L to 140L)
            .map { it.first*minute to it.second*minute }
        assertEquals(listOf(0L to 25*minute,75*minute to 110*minute),availableSlots(0,120*minute,busy,20))
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CALENDAR)
        val request = JSONObject().put("date",tomorrow.toString()).put("minutes",20)
        val noGrant = coach(CoachAccess(calendar = true)) { date, minutes -> app.freeTime(date,minutes) }
        assertTrue(noGrant.call("denied","find_time",request).has("error"))
        var reads = 0
        val agent = coach(CoachAccess(calendar = true)) { day, minutes ->
            reads++
            assertEquals(tomorrow,day)
            assertEquals(20,minutes)
            JSONObject().put("availableBetween07And22","08:00–09:00")
        }
        assertEquals("08:00–09:00",agent.call("slots","find_time",request).getString("availableBetween07And22"))
        request.put("date",tomorrow.plusDays(20).toString())
        assertTrue(agent.call("outside","find_time",request).has("error"))
        assertEquals(1,reads)
    }

    @Test fun calendarDraftUsesOnlyTheApprovedStepWithoutReadingEvents() = runBlocking {
        val goal = CoachGoal("goal","Private goal","Read one page")
        store.addGoal(goal)
        val agent = coach(CoachAccess(personal = true))
        val time = tomorrow.atTime(10,30)
        val args = JSONObject().put("goalId",goal.id).put("localTime",time.toString()).put("minutes",15)
        assertTrue(agent.call("decline","plan_time",args).has("error"))
        accept = true
        assertTrue(agent.call("draft","plan_time",args).has("result"))
        val draft = proposals.last().calendar!!
        assertEquals(goal.nextStep,draft.title)
        assertEquals(time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),draft.atMs)
        assertEquals(15,draft.minutes)
        assertFalse(proposals.last().detail.contains(goal.title))
        assertEquals(goal,store.savedGoal(goal.id))
    }

    @Test fun effortFlowsBackIntoTrainingWithoutExposingPrivateJournalDetails() = runBlocking {
        val id = System.currentTimeMillis()-300000
        store.save(Workout(id,240000,590.0,"Finished"))
        store.writeJournal(WorkoutJournalEntry(id,note="Private note",loopName="Private route"))
        val agent = coach(CoachAccess(training=true))
        val args = JSONObject().put("rating",7)
        assertTrue(agent.call("no","log_effort",args).has("error"))
        assertNull(store.savedJournal(id)?.exertion)
        accept = true
        assertTrue(agent.call("yes","log_effort",args).has("result"))
        assertEquals("Private note",store.savedJournal(id)?.note)
        val result = agent.call("after","get_context",JSONObject()).getJSONObject("training")
        assertFalse(result.toString().contains("Private"))
        assertEquals(7,result.getJSONObject("lastSevenDays").getJSONArray("effortRatings").getInt(0))
        assertEquals(4,result.getJSONObject("lastSevenDays").getInt("minutes"))
        assertEquals(0,result.getJSONObject("priorSevenDays").getInt("minutes"))
    }

    @Test fun approvedProgramIsPersistedAndOnlyTrainingContextCanSeeIt() = runBlocking {
        val agent = coach(CoachAccess(training = true))
        val start = tomorrow
        val request = JSONObject().put("event","5K").put("start",start.toString())
            .put("weeks",6).put("weekdays","1,3,5").put("baseMinutes",15)
        assertTrue(agent.call("decline","training_program",request).has("error"))
        assertNull(store.settings().first().raceTraining())
        accept = true
        assertTrue(agent.call("accept","training_program",request).has("result"))
        val saved = RaceTraining("5K",start,6,21,15)
        assertEquals(saved,store.settings().first().raceTraining())
        val context = agent.call("check","get_context",JSONObject()).getJSONObject("training")
        assertTrue(context.getString("raceTraining").contains("5K"))
        assertFalse(coach(CoachAccess()).call("denied","get_context",JSONObject()).has("training"))
        assertTrue(agent.call("duplicate-day","training_program",request.put("weekdays","1,1,3")).has("error"))
        assertEquals(saved,store.settings().first().raceTraining())
    }
}
