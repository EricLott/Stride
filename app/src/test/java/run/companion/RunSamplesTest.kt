package run.companion

import org.junit.Assert.*
import org.junit.Test

class RunSamplesTest {
    private fun segment(start:Int,end:Int,from:Int,to:Int,section:Int=0,coverage:Int=0,id:Long=10)=
        RunSegment(id,to*1000L,from*1000L,start.toDouble(),end.toDouble(),section,coverage)
    private fun workout(meters:Int,seconds:Int)=Workout(10,seconds*1000L,meters.toDouble(),"Finished")

    @Test fun kilometerCrossingsUseActiveTimeAndIncludeTheFinalMeasuredPart(){
        val rows=listOf(segment(0,500,5,155),segment(500,1250,155,455))
        val splits=measuredSplits(workout(1250,470),rows)
        assertEquals(listOf(355000L,100000L),splits.map{it.elapsedMs})
        assertEquals(250.0,splits.last().meters,0.0)
        assertTrue(measuredSplits(workout(1250,470),emptyList()).isEmpty())
    }
    @Test fun kilometerMaySpanAPauseButAContinuousBestEffortCannot(){
        val rows=listOf(segment(0,520,0,156),segment(520,1040,158,314,section=1))
        assertEquals(302000L,measuredSplits(workout(1040,314),rows).first().elapsedMs)
        assertEquals(listOf("400 m"),measuredBests(rows).map{it.distance.label})
    }
    @Test fun gpsGapSkipsTheBrokenSplitAndLaterCompleteKilometersStillCount(){
        val rows=listOf(segment(0,450,0,150),segment(450,2100,215,710,section=1,coverage=1))
        val splits=measuredSplits(workout(2100,720),rows)
        assertEquals(listOf(null,300000L,30000L),splits.map{it.elapsedMs})
        assertNull(measuredBests(rows).firstOrNull{it.distance.label=="5 km"})
        assertEquals(300000L,measuredBests(rows).first{it.distance.label=="1 km"}.elapsedMs)
    }
    @Test fun fastestWindowCanStartInsideAnIntervalAndEndExactlyOnAGpsFix(){
        val rows=listOf(segment(0,150,0,150),segment(150,430,150,318),
            segment(430,660,318,341),segment(660,950,341,631))
        val best=measuredBests(rows).single()
        assertEquals("400 m",best.distance.label)
        assertEquals(260.0,best.startMeters,0.00001)
        assertEquals(125000L,best.elapsedMs)
    }
    @Test fun effortsNeverJoinRunsAndCanReachMarathonDistance(){
        val first=segment(0,399,0,120)
        assertTrue(measuredBests(listOf(first,segment(399,798,120,240,id=11))).isEmpty())
        val recorded=measuredBests(listOf(segment(0,42200,0,12660,id=12)))
        assertEquals(effortDistances,recorded.map{it.distance})
        assertEquals(12658500L,recorded.last().elapsedMs)
        assertEquals(12L,recorded.last().runId)
    }
    @Test fun imperialSplitsInterpolateAtOneInternationalMile(){
        val rows=listOf(segment(0,2000,0,600))
        val splits=measuredSplits(workout(2000,600),rows,SplitUnit.MILE)
        assertEquals(listOf(482803L,117197L),splits.map{it.elapsedMs})
        assertEquals(390.656,splits.last().meters,0.000001)
    }
    @Test fun editablePaceZonesCountOnlyObservedActiveIntervals(){
        val rows=listOf(segment(0,100,0,30),segment(100,200,85,123,section=1,coverage=1),
            segment(200,300,123,166,section=1,coverage=1))
        assertEquals(listOf(30000L,38000L,43000L),PaceZones(300,390).timeInZones(rows))
        assertEquals(345,parsePaceCutoff("5:45"))
        assertThrows(IllegalArgumentException::class.java){parsePaceCutoff("6:90")}
        assertThrows(IllegalArgumentException::class.java){PaceZones(400,380)}
    }
    @Test fun raceEstimateNeedsANearbyDifferentDistanceAndUsesSavedInputs(){
        val marathon=predictedDistances.last()
        val ten=predictedDistances.first{it.label=="10 km"}
        val five=predictedDistances.first()
        val effort=BestEffort(five,10,1_500_000L,500.0)
        assertNull(estimateRace(marathon,listOf(effort)))
        assertNull(estimateRace(five,listOf(effort)))
        val estimate=estimateRace(ten,listOf(effort))!!
        assertEquals(3_127_397L,estimate.elapsedMs)
        val saved=Setting(ANALYSIS_OWNER,"estimate:10 km","5 km|10|1500000|500.0|${estimate.elapsedMs}")
        assertEquals(estimate,readRaceEstimate(ten,listOf(saved)))
        assertNull(readRaceEstimate(ten,listOf(saved.copy(value=saved.value+"0"))))
    }
}
