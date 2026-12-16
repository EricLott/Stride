package run.companion

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TrailPostcardTest {
    private val zone=ZoneId.of("America/Chicago")
    private fun run(date:String,meters:Double=200.0,hour:Int=12)=Workout(
        LocalDate.parse(date).atTime(hour,0).atZone(zone).toInstant().toEpochMilli(),600_000,meters,"Finished")

    @Test fun collectionMatchesRecapsOncePerRunAndIgnoresFutureAndIneligibleWorkouts(){
        val one=run("2026-06-01",1050.0)
        val five=run("2026-06-02",5100.0)
        val welcome=run("2026-06-10",800.0)
        val repeat=run("2026-06-11",5100.0)
        val interrupted=run("2026-06-09",11_000.0).copy(status="Interrupted")
        val short=run("2026-06-08",10_500.0).copy(ms=59_999)
        val future=run("2026-06-12",12_000.0)
        val all=listOf(future,repeat,one,welcome,interrupted,short,five,one,welcome)
        val cards=postcardCollection(all,zone,repeat.id)
        assertEquals(listOf(welcome.id,five.id,one.id),cards.map{it.runId})
        for(card in cards)assertEquals(postcardFor(all.first{it.id==card.runId},all,zone),card.postcard)
        assertEquals(cards,postcardCollection(all.reversed(),zone,repeat.id))
        assertEquals(emptyList<EarnedPostcard>(),postcardCollection(all,zone,one.id-1))
    }

    @Test fun highestFirstDistanceBelongsToTheRunThatCrossedIt(){
        val one=run("2026-03-02",1000.0)
        val five=run("2026-03-03",4999.9)
        val ten=run("2026-03-04",10000.0)
        val later=run("2026-03-05",11000.0)
        val history=listOf(later,ten,one,five,ten)
        assertEquals(TrailPostcard.Distance(1),postcardFor(one,history,zone))
        assertNull(postcardFor(five,history,zone))
        assertEquals(TrailPostcard.Distance(10),postcardFor(ten,history,zone))
        assertEquals(postcardFor(ten,emptyList(),zone),postcardFor(ten,history,zone))
        assertNull(postcardFor(later,history,zone))
    }

    @Test fun fiveKAfterAGapGetsOneDistancePostcard(){
        val early=run("2026-03-01",1750.0)
        val five=run("2026-03-10",5000.0)
        assertEquals(TrailPostcard.Distance(5),postcardFor(five,listOf(early),zone))
    }

    @Test fun returnUsesSevenCalendarDaysEvenAcrossAShortSpringForwardNight(){
        val previous=run("2026-03-04",hour=23)
        val sixth=run("2026-03-10",hour=23)
        val seventh=run("2026-03-11",hour=1)
        val ignored=run("2026-03-09",10_000.0).copy(status="Interrupted")
        val short=run("2026-03-10",1000.0).copy(ms=59_999)
        val future=run("2026-04-02",10_000.0)
        val history=listOf(previous,ignored,short,seventh,future)
        assertNull(postcardFor(sixth,history,zone))
        assertEquals(TrailPostcard.Return(LocalDate.parse("2026-03-04")),postcardFor(seventh,history,zone))
        assertNull(postcardFor(seventh,history+sixth,zone))
    }

    @Test fun excludesInterruptedAndShortRunsFromBothSidesOfARecord(){
        val interrupted=run("2026-04-02",6000.0).copy(status="Interrupted")
        val short=run("2026-04-03",7000.0).copy(ms=59_999)
        val today=run("2026-04-15",5100.0)
        assertNull(postcardFor(interrupted,emptyList(),zone))
        assertNull(postcardFor(short,emptyList(),zone))
        assertEquals(TrailPostcard.Distance(5),postcardFor(today,listOf(interrupted,short),zone))
        assertNull(postcardFor(today.copy(meters=999.9),listOf(interrupted,short),zone))
    }
}
