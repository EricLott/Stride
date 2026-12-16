package run.companion

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CoachDataTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun withStore(block: suspend (Store) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, Data::class.java).allowMainThreadQueries().build()
        try { block(db.store()) } finally { db.close() }
    }

    @Test fun mealRetriesDateBoundariesAndConflictingEdits() = withStore { store ->
        val breakfast = Meal("m1", 100, "Oatmeal", "1 bowl", proteinGrams = 8)
        assertTrue(store.addMeal(breakfast))
        assertTrue(store.addMeal(breakfast))
        assertFalse(store.addMeal(breakfast.copy(food = "Conflicting retry")))
        val lunch = Meal("m2", 200, "Salad", kcal = 320)
        assertTrue(store.addMeal(lunch))
        assertEquals(listOf(lunch, breakfast), store.meals().first())
        assertEquals(listOf(breakfast), store.mealsBetween(100, 200).first())
        val edited = breakfast.copy(kcal = 230)
        assertTrue(store.editMeal(breakfast, edited))
        assertFalse(store.editMeal(breakfast, breakfast.copy(kcal = 420)))
        assertTrue(store.deleteMeal(breakfast.id))
        assertFalse(store.editMeal(edited, breakfast))
        assertEquals(listOf(lunch), store.meals().first())
    }

    @Test fun malformedEntriesLeaveNoRows() = withStore { store ->
        val meal = Meal("m", 100, "Toast")
        val invalid = listOf(
            meal.copy(food = " "), meal.copy(id = ""), meal.copy(atMs = 0),
            meal.copy(kcal = -1), meal.copy(proteinGrams = 1001), meal.copy(portion = "x".repeat(81))
        )
        for (row in invalid) {
            assertTrue(runCatching { store.addMeal(row) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching {
            store.addGoal(CoachGoal("g", "Train", " ", done = 1))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            store.addMemory(CoachMemory("note", "All", "Do not share"))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(store.meals().first().isEmpty())
        assertTrue(store.coachGoals().first().isEmpty())
        assertTrue(store.memories("All").first().isEmpty())
    }

    @Test fun concurrentCheckInsCannotAdvanceOneStepTwice() = withStore { store ->
        val goal = CoachGoal("goal", "Run consistently", "Lay out shoes", 100)
        assertTrue(store.addGoal(goal))
        assertTrue(store.addGoal(goal))
        val attempts = listOf(
            GoalCheckIn("a", goal.id, true, "Jog for 10 minutes", "Shoes ready", 200),
            GoalCheckIn("b", goal.id, true, "Walk for 5 minutes", "Shoes ready", 201)
        )
        val results = coroutineScope { attempts.map { async { store.checkIn(it, goal) } }.awaitAll() }
        assertEquals(1, results.count { it })
        val winner = attempts[results.indexOf(true)]
        assertTrue(store.checkIn(winner, goal))
        assertFalse(store.checkIn(winner.copy(completed = false), goal))
        val after = store.coachGoals().first().single()
        assertEquals(winner.nextStep, after.nextStep)
        assertEquals(1, after.done)
        assertEquals(0, after.skipped)
        assertEquals(goal.nextStep, store.checkIns(goal.id).first().single().priorStep)
        assertFalse(store.editGoal(goal, goal.copy(title = "Stale edit")))
        val skipped = GoalCheckIn("skip", goal.id, false, "Try a shorter route", "Rain", 300)
        assertTrue(store.checkIn(skipped, after))
        assertEquals(winner.nextStep, store.recentCheckIns(1).first().single().priorStep)
        val latest = store.coachGoals().first().single()
        assertEquals(1, latest.skipped)
        assertEquals(1, latest.done)
        assertTrue(store.editGoal(latest, latest.copy(nextStep = "Walk indoors")))
        assertFalse(store.checkIn(skipped.copy(id = "late"), latest))
        assertTrue(store.deleteGoal(goal.id))
        assertTrue(store.recentCheckIns(10).first().isEmpty())
    }

    @Test fun switchedProfileCannotChangeAnEarlierCompanionsNotes() = withStore { store ->
        val river = CoachMemory("same", "River", "Prefer brief cues")
        val scout = CoachMemory("same", "Scout", "Give encouragement")
        assertTrue(store.addMemory(river))
        assertTrue(store.addMemory(river))
        assertFalse(store.addMemory(scout))
        store.save(Setting("App", "profile", "Scout"))
        assertTrue(store.addMemory(scout))
        assertFalse(store.addMemory(river.copy(id = "stale")))
        assertFalse(store.editMemory(river, river.copy(text = "Wrong profile")))
        assertFalse(store.deleteMemory("River", river.id))
        assertEquals(listOf(river), store.memories("River").first())
        assertEquals(listOf(scout), store.memories("Scout").first())
        assertTrue(store.memories(RD_PROFILE).first().isEmpty())
        val updated = scout.copy(text = "Keep it short")
        assertTrue(store.editMemory(scout, updated))
        assertFalse(store.editMemory(scout, scout.copy(text = "Stale note")))
        assertTrue(store.deleteMemory("Scout", scout.id))
        assertEquals(river, store.savedMemory("River", river.id))
    }

    @Test fun upgradeFrom019PreservesPrivateRunDataAndReopensWithCoachRecords() = runBlocking {
        val name = "coach-${UUID.randomUUID()}.db"
        val existing = object : SupportSQLiteOpenHelper.Callback(4) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE Workout (id INTEGER NOT NULL PRIMARY KEY, ms INTEGER NOT NULL,
                    meters REAL NOT NULL, status TEXT NOT NULL)""")
                db.execSQL("""CREATE TABLE Setting (owner TEXT NOT NULL, name TEXT NOT NULL,
                    value TEXT NOT NULL, PRIMARY KEY(owner,name))""")
                Data.TRANSCRIPTS.migrate(db)
                Data.TRANSCRIPT_RECEIPTS.migrate(db)
                Data.JOURNAL_AND_SEGMENTS.migrate(db)
                db.execSQL("INSERT INTO Workout VALUES(7,60000,123.0,'Finished',0)")
                db.execSQL("INSERT INTO WorkoutJournalEntry VALUES(7,'First run','Blue','Park',4,'Easy','Morning')")
                db.execSQL("INSERT INTO LocalTrackPoint VALUES(7,1000,1,1.0,2.0,NULL)")
                db.execSQL("INSERT INTO Setting VALUES('App','profile','Scout')")
                db.execSQL("INSERT INTO Setting VALUES('All','Goal','Run weekly')")
                db.execSQL("INSERT INTO Setting VALUES('Scout','Memory','Early runs')")
                db.execSQL("INSERT INTO TranscriptEntry VALUES(7,'note','runner','Bookmark',1000,1)")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unexpected upgrade")
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(existing).build()
        fun open() = Room.databaseBuilder(context, Data::class.java, name)
            .addMigrations(*Data.MIGRATIONS).allowMainThreadQueries().build()
        try {
            FrameworkSQLiteOpenHelperFactory().create(config).use { it.writableDatabase }
            val meal = Meal("meal", 100, "Oats")
            val goal = CoachGoal("goal", "Consistency", "Run on Saturday")
            val memory = CoachMemory("note", "Scout", "Weekends work best")
            val migrated = open()
            try {
                val store = migrated.store()
                assertEquals(Workout(7, 60000, 123.0, "Finished"), store.history().first().single())
                assertEquals("First run", store.savedJournal(7)?.note)
                assertEquals("Run weekly", store.savedSettingValue("All", "Goal"))
                assertEquals("Early runs", store.savedSettingValue("Scout", "Memory"))
                assertTrue(store.transcript(7).first().single().marked)
                assertEquals(1, store.trackPoints(7).first().size)
                assertTrue(store.addMeal(meal))
                assertTrue(store.addGoal(goal))
                assertTrue(store.addMemory(memory))
            } finally { migrated.close() }
            val reopened = open()
            try {
                assertEquals(listOf(meal), reopened.store().meals().first())
                assertEquals(listOf(goal), reopened.store().coachGoals().first())
                assertEquals(listOf(memory), reopened.store().memories("Scout").first())
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }
}
