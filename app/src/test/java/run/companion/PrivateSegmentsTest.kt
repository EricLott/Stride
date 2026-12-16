package run.companion

import org.junit.Assert.*
import org.junit.Test

class PrivateSegmentsTest{
    private val path=listOf(0 to 0,50 to 0,100 to 0,150 to 0,150 to 50,150 to 100,150 to 150)
    private fun track(id:Long,xy:List<Pair<Int,Int>>,step:Long=10_000)=xy.mapIndexed{i,(x,y)->
        LocalTrackPoint(id,i*step,0,y/111_195.0,x/111_195.0)
    }
    private val source=track(91,path)
    private val segment=PrivateSegment(91,0,60_000,"Park bend")

    @Test fun retainsOnlyReferencesAndCannotUseAnErasedSource(){
        val row=segment.setting()
        assertEquals(Setting("private-segments:91","0:60000","Park bend"),row)
        assertEquals(listOf(segment),listOf(row,row.copy(name="0:x"),row.copy(name="4:2")).privateSegments(91))
        assertTrue(listOf(row).privateSegments(92).isEmpty())
        val similar=track(92,path)
        assertTrue(segmentEfforts(segment,mapOf(92L to similar)).isEmpty())
        assertTrue(segmentSamples(segment,source.drop(1)).isEmpty())
    }

    @Test fun findsEffortInsideALongerRunAcrossDifferentSamplingRates(){
        val fine=mutableListOf(-50 to 0)
        for((a,b) in path.zipWithNext()){
            fine+=a
            fine+=(a.first+b.first)/2 to (a.second+b.second)/2
        }
        fine+=path.last()
        fine+=150 to 200
        val other=track(92,fine.map{(x,y)->(x+3) to (y+2)},step=5000)
        val efforts=segmentEfforts(segment,mapOf(91L to source,92L to other))
        assertEquals(listOf(SegmentEffort(92,5000,65_000)),efforts)
        assertEquals(60_000L,efforts.single().durationMs)
    }

    @Test fun rejectsReversedTracksADifferentBendAndMissingCoverage(){
        val reverse=track(92,path.reversed())
        val wrongBend=track(93,path.map{(x,y)->y to x})
        val paused=track(94,path).mapIndexed{i,p->p.copy(segment=if(i>=3)1 else 0)}
        val stale=track(95,path).mapIndexed{i,p->p.copy(activeMs=p.activeMs+if(i>=3)30_000 else 0)}
        assertTrue(segmentEfforts(segment,mapOf(91L to source,92L to reverse,93L to wrongBend,
            94L to paused,95L to stale)).isEmpty())
        assertTrue(segmentSamples(segment.copy(runId=94),paused).isEmpty())
        assertTrue(segmentSamples(segment.copy(runId=95,endMs=90_000),stale).isEmpty())
    }

    @Test fun restrictsSelectionToRecordedTimesAndAUsefulLength(){
        assertTrue(segmentSamples(segment,source).isNotEmpty())
        assertTrue(segmentSamples(segment.copy(endMs=20_000),source).isEmpty())
        assertTrue(segmentSamples(segment.copy(startMs=5000),source).isEmpty())
        val repeatedBoundary=source+source.last().copy(segment=1)
        assertTrue(segmentSamples(segment,repeatedBoundary).isEmpty())
        val bad=source.toMutableList().apply{set(2,get(2).copy(latitude=Double.NaN))}
        assertTrue(segmentSamples(segment,bad).isEmpty())
    }

    @Test fun keepsSeparateForwardLapsAndExcludesTheReverseReturn(){
        val laps=track(96,path+path.reversed().drop(1)+path.drop(1))
        assertEquals(listOf(SegmentEffort(96,0,60_000),SegmentEffort(96,120_000,180_000)),
            segmentEfforts(segment,mapOf(91L to source,96L to laps)))
    }
}
