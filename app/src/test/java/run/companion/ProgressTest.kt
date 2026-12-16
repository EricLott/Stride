package run.companion

import java.time.*
import org.junit.Test
import org.junit.Assert.assertEquals

class ProgressTest{
    val zone=ZoneId.of("America/Chicago")
    val today=LocalDate.of(2026,12,2)
    fun run(days:Long,minute:Int=0,status:String="Finished")=Workout(today.plusDays(days).atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli(),600000,900.0,status)
    @Test fun retriesAndSameDayFinishes(){
        val first=run(0)
        val result=trail(listOf(first,first,run(0,30),run(-7),run(-1,status="Paused"),run(-2,status="Interrupted")),today,zone)
        assertEquals(60,result.xp);assertEquals(1,result.thisWeek);assertEquals(2,result.weeks)
    }
    @Test fun currentWeekAllowsRest(){
        assertEquals(1,trail(listOf(run(-7)),today,zone).weeks)
        assertEquals(0,trail(listOf(run(-14)),today,zone).weeks)
    }
    @Test fun trailNodesShowOnlyEarnedDaysWithinThisLocalWeek(){
        val history=listOf(run(-9),run(-2),run(-1,status="Interrupted"),run(0),run(0,20),run(1))
        val nodes=weekActivity(history,today,zone)
        assertEquals(today.minusDays(2),nodes.first().first)
        assertEquals(today.plusDays(4),nodes.last().first)
        assertEquals(listOf(true,false,true,false,false,false,false),nodes.map{it.second})
        assertEquals(trail(history,today,zone).thisWeek,nodes.count{it.second})
    }
    @Test fun recapAwardsOnlyMilestonesCrossedByThatRun(){
        val monday=run(-2)
        val tuesday=run(-1)
        val earlier=listOf(run(-10),run(-8),monday,tuesday)
        val wednesday=run(0)
        val next=run(0,20)
        val history=earlier+listOf(wednesday,next)
        assertEquals(listOf("Level 2 reached","Weekly quest complete · 3 active days"),
            milestonesFor(wednesday,history,zone))
        assertEquals(emptyList<String>(),milestonesFor(next,history,zone))
        assertEquals(emptyList<String>(),milestonesFor(tuesday,history,zone))
        assertEquals(emptyList<String>(),milestonesFor(wednesday.copy(status="Interrupted"),history,zone))
    }

    @Test fun thresholds(){
        assertEquals(0,run(0).copy(ms=59999).points())
        assertEquals(11,run(0).copy(ms=60000).points())
        assertEquals(40,run(0).copy(ms=6000000).points())
    }
}
