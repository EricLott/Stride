package run.companion

import androidx.room.Room
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class RaceTrainingTest {
    private val monday = LocalDate.of(2026, 12, 14)
    private val zone = ZoneId.of("America/Chicago")
    private val plan = RaceTraining("10K", monday, 8, 21, 30)
    private fun outing(date: LocalDate, minutes: Int, meters: Double = 5000.0) =
        Workout(date.atTime(8, 0).atZone(zone).toInstant().toEpochMilli(), minutes * 60_000L, meters, "Finished")
    private val baseline = (1L..8L).map { outing(monday.minusDays(3 * it), 30) }

    @Test fun plansUseTheChosenDaysAndRequireEnoughTimeForEachDistance() {
        for ((event, weeks) in mapOf("5K" to 6, "10K" to 8, "half" to 12, "marathon" to 16)) {
            val program = plan.copy(event = event, weeks = weeks)
            val review = program.review(baseline, monday, zone)
            assertEquals(weeks, review.blocks.size)
            assertTrue(review.blocks.all { week -> week.map { it.date.dayOfWeek.value } == listOf(1, 3, 5) })
            assertThrows(IllegalArgumentException::class.java) { program.copy(weeks = weeks - 1) }
            assertEquals(program, listOf(Setting("training", "raceProgram", program.encode())).raceTraining())
        }
        assertThrows(IllegalArgumentException::class.java) { plan.copy(days = 127) }
        assertThrows(IllegalArgumentException::class.java) { plan.copy(baseMinutes = 100) }
        assertNull(listOf(Setting("training", "raceProgram", "broken")).raceTraining())
    }

    @Test fun missingHistoryOrARecentExtraRunMeansAnEasierStart() {
        val future = outing(monday.plusDays(2), 90)
        val interrupted = baseline.map { it.copy(status = "Interrupted") }
        val program = plan.copy(event = "marathon", weeks = 18, baseMinutes = 90)
        val review = program.review(interrupted + future, monday, zone)
        assertEquals("Run and walk", review.next?.title)
        assertEquals("15 min", review.next?.target)
        assertEquals("Easy goal check", review.blocks.last().last().title)
        assertEquals(0, review.completed)
        val tired = program.review(baseline + outing(monday.minusDays(1), 45), monday, zone)
        assertTrue(tired.next!!.optional)
        assertEquals("Recovery walk", tired.next?.title)
    }

    @Test fun aShortOrMissedRunCannotStackTodaysWorkOrAdvanceTheNextWeek() {
        val short = outing(monday, 15)
        val twice = listOf(short, short.copy(id = short.id + 1))
        val today = plan.review(baseline + twice, monday, zone)
        assertEquals(0, today.completed)
        assertEquals(monday.plusDays(2), today.next?.date)
        val later = plan.review(baseline + twice, monday.plusWeeks(1), zone)
        assertEquals("24 min", later.next?.target)
        assertTrue(later.guidance.contains("missed"))
        val done = (0L..4L step 2).map { outing(monday.plusDays(it), 30) }
        val reached = plan.review(baseline + done + done, monday.plusWeeks(1), zone)
        assertEquals(3, reached.completed)
        assertEquals("32 min", reached.next?.target)
        assertEquals("33 min", reached.blocks[1].last().target)
    }

    @Test fun taperAndGoalCheckReflectMeasuredEnduranceAndTheCalendarEnds() {
        val finalWeek = monday.plusWeeks(7)
        val workouts = (0L..6L).flatMap { week ->
            listOf(0L, 2L, 4L).map { day -> outing(monday.plusWeeks(week).plusDays(day), 60, 8000.0) }
        }
        val ready = plan.review(baseline + workouts, finalWeek, zone)
        assertEquals("Taper run", ready.next?.title)
        assertEquals("10K goal check", ready.blocks.last().last().title)
        val shorter = plan.review(baseline + workouts.map { it.copy(meters = 5000.0) }, finalWeek, zone)
        assertEquals("Easy goal check", shorter.blocks.last().last().title)
        assertNull(plan.review(workouts, finalWeek.plusWeeks(1), zone).next)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RaceTrainingStorageTest {
    @Test fun saveReplaceAndCancelKeepTheExistingCalendar() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), Data::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = db.store()
            val original = Setting("training", "runCalendar", "2026-12-02/6/21/20")
            val program = RaceTraining("5K", LocalDate.of(2026,12,14), 9, 21, 20)
            store.save(original)
            store.saveRaceTraining(program)
            assertEquals(program, store.settings().first().raceTraining())
            store.saveRaceTraining(program.copy(event = "10K"))
            assertEquals("10K", store.settings().first().raceTraining()?.event)
            store.clear("training", "raceProgram")
            assertEquals(listOf(original), store.settings().first())
        } finally {
            db.close()
        }
    }
}
