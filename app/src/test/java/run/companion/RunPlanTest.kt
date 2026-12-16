package run.companion

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RunPlanTest{
    @Test fun savedPlanKeepsItsStartAndChosenWeekdays(){
        val start=LocalDate.of(2024,2,28)
        val plan=RunPlan(start,2,(1 shl 2) or (1 shl 4),20)
        assertEquals(listOf(start,start.plusDays(2),start.plusWeeks(1),start.plusDays(9)),plan.dates())
        assertEquals(plan,RunPlan.parse(plan.encode()))
        assertNull(RunPlan.parse("2024-02-28/2/0/20"))
    }

    @Test fun loadIncludesOnlyRatedFinishedOutingsAndShowsCoverage(){
        val zone=ZoneId.of("America/Chicago")
        val now=LocalDate.of(2026,12,2)
        val id=now.atStartOfDay(zone).toInstant().toEpochMilli()
        val first=Workout(id,120_000,250.0,"Finished")
        val second=first.copy(id=id+1000)
        val partial=first.copy(id=id+2000,status="Interrupted")
        val last=loadWeeks(listOf(first,first,second,partial), listOf(RunLabels(id,"","",5)),now,zone).last()
        assertEquals(2,last.runs)
        assertEquals(1,last.rated)
        assertEquals(10.0,last.total,.001)
    }

    @Test fun recapUsesOnlyEarlierComparableRuns(){
        val run=Workout(10,1_500_000,5000.0,"Finished")
        val others=(1..3).map{run.copy(id=it.toLong(),ms=1_650_000)}
        assertTrue(runInsight(run,others+run+run.copy(id=11,ms=60_000))!!.contains("30 seconds per km faster"))
        assertNull(runInsight(run,listOf(run)))
    }
}
