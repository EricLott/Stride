package run.companion

import android.content.Context
import androidx.room.Room
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class AuroraExpeditionTest {
    private fun run(id:Long, minutes:Int, status:String="Finished") =
        Workout(id, minutes * 60_000L, 0.0, status)

    @Test fun targetUsesOnlyTheLatestFiveEligibleFinishesBeforeDeparture() {
        val history = listOf(run(6, 40), run(4, 13), run(1, 2), run(5, 10), run(2, 60), run(3, 10),
            run(2, 60), run(7, 60, "Paused"), run(8, 0), run(10, 1), run(11, 1))
        // Latest five eligible durations are 60, 10, 13, 10, 40. Half of 13 rounds to 7.
        assertEquals(7, auroraMinutesPerStop(history, 10))
    }

    @Test fun evenMedianFallbackAndClamps() {
        assertEquals(5, auroraMinutesPerStop(listOf(run(3, 20, "Interrupted")), 4))
        assertEquals(8, auroraMinutesPerStop(listOf(run(1, 6), run(2, 26)), 4))
        assertEquals(3, auroraMinutesPerStop(listOf(run(1, 1)), 4))
        assertEquals(12, auroraMinutesPerStop(listOf(run(2, 200)), 4))
    }

    @Test fun finishedTimeCarriesAcrossRunsAndStopsAtThirdPanel() {
        val departure = AuroraDeparture(10, 5)
        val first = run(10, 2).copy(ms=150_001)
        val history = listOf(run(1, 20), first, first, run(11, 4), run(12, 6, "Running"),
            run(13, 6, "Interrupted"), run(14, 0).copy(ms=59_999), run(15, 1),
            run(16, 1).copy(ms=Long.MAX_VALUE))
        assertEquals(0L, auroraActiveMillis(history, departure, 9))
        assertEquals(390_001L, auroraActiveMillis(history, departure, 14))
        assertEquals(450_001L, auroraActiveMillis(history, departure, 15))
        assertEquals(900_000L, auroraActiveMillis(history, departure, 16))
    }

    @Test fun readRejectsInvalidOrUnrelatedGameState() {
        for (value in listOf("", "5", "1:4:7", "-1:5", "5:0", "5:13", "9223372036854775808:6")) {
            assertNull(listOf(Setting(AURORA_OWNER, AURORA_DEPARTURE, value)).auroraDeparture())
        }
        assertNull(listOf(Setting("River", AURORA_DEPARTURE, "10:5")).auroraDeparture())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[33])
class AuroraDepartureStoreTest {
    @Test fun normalStartRepairsOnlyTheDamagedDeparture() = runBlocking {
        val context:Context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, Data::class.java).allowMainThreadQueries().build()
        try {
            val store = db.store()
            val unrelated = Setting("River", AURORA_DEPARTURE, "keep me")
            store.save(unrelated)
            store.save(Setting(AURORA_OWNER, AURORA_DEPARTURE, "80:47"))
            assertNull(store.settings().first().auroraDeparture())
            val replacement = AuroraDeparture(90, 5)
            store.startAuroraExpedition(replacement)
            store.startAuroraExpedition(AuroraDeparture(95, 8))
            val rows = store.settings().first()
            assertEquals(replacement, rows.auroraDeparture())
            assertEquals(unrelated, rows.single { it.owner == "River" })
        } finally { db.close() }
    }

    @Test fun competingStartsSaveOneDepartureAcrossReopen() = runBlocking {
        val context:Context = RuntimeEnvironment.getApplication()
        val name = "aurora-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, Data::class.java, name).allowMainThreadQueries().build()
        val first = AuroraDeparture(30, 6)
        val second = AuroraDeparture(31, 12)
        try {
            val database = open()
            val saved = try {
                val store = database.store()
                listOf(first, second).map { async { store.startAuroraExpedition(it) } }.awaitAll()
                val winner = store.settings().first().auroraDeparture()
                check(winner == first || winner == second)
                winner
            } finally { database.close() }
            val reopened = open()
            try {
                val store = reopened.store()
                store.startAuroraExpedition(AuroraDeparture(100, 3))
                assertEquals(saved, store.settings().first().auroraDeparture())
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }
}
