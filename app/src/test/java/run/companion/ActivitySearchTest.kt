package run.companion

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ActivitySearchTest {
    private val zone=ZoneId.of("America/Chicago")
    private val first=Workout(Instant.parse("2026-05-02T04:30:00Z").toEpochMilli(),600000,2200.0,"Finished")
    private val second=first.copy(id=first.id+3_600_000,manual=true)
    private val runs=listOf(second,first,first,first.copy(id=first.id-3,status="Interrupted"))
    private val entry=WorkoutJournalEntry(first.id,"Windy day","Blue pair","Park loop",3,"Morning miles","Recovery")
    @Test fun searchesAcrossWordsFieldsAndInclusiveLocalDates() {
        val may1=LocalDate.of(2026,5,1)
        assertEquals(listOf(first),searchRuns(runs,listOf(entry),"MILES blue windy","Recovery",may1,may1,zone).map { it.run })
        assertEquals(first,searchRuns(runs,listOf(entry),"park loop","",null,null,zone).single().run)
        assertTrue(searchRuns(runs,listOf(entry),"Morning","Race",null,null,zone).isEmpty())
        assertTrue(searchRuns(runs,listOf(entry),"Morning","",may1.plusDays(1),null,zone).isEmpty())
        assertEquals(second,searchRuns(runs,listOf(entry),"manual","",null,null,zone).single().run)
        assertEquals(listOf(second,first),searchRuns(runs,emptyList(),"","",null,null,zone).map { it.run })
    }
    @Test fun titleAndTagAreValidatedWithTheJournal() {
        assertEquals("Morning miles",entry.copy(title=" Morning   miles ").validatedJournal().title)
        assertThrows(IllegalArgumentException::class.java) { entry.copy(tag="unrecognized").validatedJournal() }
        assertThrows(IllegalArgumentException::class.java) { entry.copy(title="a".repeat(101)).validatedJournal() }
    }
}
