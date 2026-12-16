package run.companion

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TrainingLogTest {
    private val zone=ZoneId.of("America/Chicago")
    private fun instant(local:String)=LocalDateTime.parse(local).atZone(zone).toInstant()
    private fun run(local:String,km:Double,ms:Long=600_000,status:String="Finished")=
        Workout(instant(local).toEpochMilli(),ms,km*1000,status)

    @Test fun partialWeekMatchesWeekdayAndLocalTimeAcrossDaylightSaving(){
        val asOf=instant("2026-03-11T10:30")
        val today=run("2026-03-11T10:30",2.0)
        val prior=run("2026-03-04T10:30",1.0)
        val history=listOf(run("2026-03-02T00:00",0.5),prior,run("2026-03-04T10:31",4.0),
            run("2026-03-08T18:00",10.0),run("2026-03-09T00:00",0.75),today,run("2026-03-11T10:31",8.0))
        val log=trainingLogPeriod(history,LogPeriod.Week,LocalDate.parse("2026-03-11"),asOf,zone)
        assertEquals(LocalDate.parse("2026-03-09"),log.start)
        assertEquals(3,log.daysCompared)
        assertTrue(log.partialDay)
        assertEquals(listOf(0.0,0.75,0.75,2.75),log.cumulativeKm)
        assertEquals(listOf(0.0,0.5,0.5,1.5),log.previousKm)
        assertEquals(2,log.runs.size)
        assertEquals(today,log.runs.first())
    }

    @Test fun marchLogIncludesAllRunsWhileComparisonEndsWhenFebruaryRunsOut(){
        val history=listOf(run("2024-02-29T23:30",1.0),run("2024-03-29T23:30",2.0),
            run("2024-03-31T10:00",4.0),run("2024-04-01T00:00",8.0))
        val anchor=LocalDate.parse("2024-03-07")
        for(asOf in listOf(instant("2024-03-31T12:00"),instant("2024-04-12T12:00"))){
            val log=trainingLogPeriod(history,LogPeriod.Month,anchor,asOf,zone)
            assertEquals(29,log.daysCompared)
            assertFalse(log.partialDay)
            assertEquals(6.0,log.totalMeters/1000,0.0)
            assertEquals(2.0,log.cumulativeKm.last(),0.0)
            assertEquals(1.0,log.previousKm.last(),0.0)
            assertEquals(2,log.runs.size)
        }
    }

    @Test fun newYearAndLeapDayUseTheSameNumberOfLocalDays(){
        val history=listOf(run("2023-01-01T10:00",1.0),run("2023-03-01T12:00",2.0),
            run("2023-03-01T12:01",4.0),run("2024-02-29T11:00",8.0))
        val log=trainingLogPeriod(history,LogPeriod.Year,LocalDate.parse("2024-08-01"),instant("2024-02-29T12:00"),zone)
        assertEquals(LocalDate.parse("2024-01-01"),log.start)
        assertEquals(LocalDate.parse("2025-01-01"),log.next)
        assertEquals(60,log.daysCompared)
        assertEquals(3.0,log.previousKm.last(),0.0)
        assertEquals(8.0,log.cumulativeKm.last(),0.0)
        val jan=trainingLogPeriod(history,LogPeriod.Week,LocalDate.parse("2024-01-01"),instant("2024-01-01T00:00"),zone)
        assertEquals(LocalDate.parse("2023-12-25"),jan.previous)
        assertEquals(1,jan.daysCompared)
        assertEquals(listOf(0.0,0.0),jan.cumulativeKm)
    }

    @Test fun recordsIncludeOnlyFinishedRunsAndKeepTimeWithoutGps(){
        val far=run("2025-01-10T13:00",5.0,1_200_000)
        val longest=run("2025-02-15T12:00",2.0,2_400_000)
        val noGps=run("2025-03-03T09:00",Double.NaN,30_000)
        val history=listOf(far,longest,far,noGps,run("2025-03-03T13:00",30.0,8_000_000,"Interrupted"),
            run("2025-03-19T10:00",100.0,20_000_000))
        val log=trainingLogPeriod(history,LogPeriod.Month,LocalDate.parse("2025-03-18"),instant("2025-03-18T20:00"),zone)
        assertEquals(listOf(noGps),log.runs)
        assertEquals(0.0,log.totalMeters,0.0)
        assertEquals(30_000,log.activeMs)
        assertEquals(3_630_000,log.allTimeMs)
        assertEquals(far,log.farthest)
        assertEquals(longest,log.longest)
        assertEquals(LocalDate.parse("2025-01-10"),log.earliest)
    }

    @Test fun emptyHistoryHasNoRecordsAndPeriodNavigationReverses(){
        val today=LocalDate.parse("2026-12-02")
        for(period in LogPeriod.values()){
            val start=period.start(today)
            assertEquals(start,period.move(period.move(start,-1),1))
            val log=trainingLogPeriod(emptyList(),period,today,Instant.parse("2026-12-02T12:00:00Z"),zone)
            assertNull(log.farthest)
            assertNull(log.longest)
            assertNull(log.earliest)
            assertTrue(log.runs.isEmpty())
            assertTrue(log.cumulativeKm.all{it==0.0})
        }
    }
}
