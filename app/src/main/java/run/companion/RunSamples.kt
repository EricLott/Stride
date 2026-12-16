package run.companion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToLong

internal data class EffortDistance(val label:String,val meters:Double)
internal val effortDistances=listOf(
    EffortDistance("400 m",400.0), EffortDistance("1 km",1000.0), EffortDistance("1 mile",1609.344),
    EffortDistance("5 km",5000.0), EffortDistance("10 km",10000.0),
    EffortDistance("Half marathon",21097.5), EffortDistance("Marathon",42195.0)
)
internal data class BestEffort(val distance:EffortDistance,val runId:Long,val elapsedMs:Long,val startMeters:Double)
internal data class MeasuredSplit(val number:Int,val meters:Double,val elapsedMs:Long?)

private const val METER_EPSILON=0.000001

/** Groups in distance order; no estimate is ever made over an unrecorded distance or GPS gap. */
private fun measuredSections(rows:List<RunSegment>,allowPauses:Boolean):List<List<RunSegment>> {
    val chunks=mutableListOf<MutableList<RunSegment>>()
    var previous:RunSegment?=null
    for(row in rows){
        val valid=row.startMs>=0 && row.endMs>row.startMs && row.startMeters.isFinite() &&
            row.endMeters.isFinite() && row.startMeters>=0 && row.endMeters>row.startMeters
        if(!valid){previous=null;continue}
        val p=previous
        val adjacent=p!=null && p.runId==row.runId && p.coverage==row.coverage &&
            abs(p.endMeters-row.startMeters)<METER_EPSILON && p.endMs<=row.startMs &&
            (if(p.section==row.section) p.endMs==row.startMs else allowPauses)
        if(!adjacent)chunks.add(mutableListOf())
        chunks.last().add(row)
        previous=row
    }
    return chunks
}

/** Queries arrive in increasing distance order so each cursor traverses its section only once. */
private class CrossingTime(private val rows:List<RunSegment>){
    private var index=0
    fun at(meters:Double):Double{
        while(index<rows.lastIndex && meters>rows[index].endMeters+METER_EPSILON)index++
        val row=rows[index]
        val fraction=((meters-row.startMeters)/(row.endMeters-row.startMeters)).coerceIn(0.0,1.0)
        return row.startMs+fraction*(row.endMs-row.startMs)
    }
}

internal enum class SplitUnit(val meters:Double,val symbol:String){
    KILOMETER(1000.0,"km"), MILE(1609.344,"mi")
}

internal fun measuredSplits(run:Workout,rows:List<RunSegment>,unit:SplitUnit=SplitUnit.KILOMETER):List<MeasuredSplit>{
    if(rows.isEmpty() || !run.meters.isFinite() || run.meters<=0)return emptyList()
    val width=unit.meters
    val count=ceil(run.meters/width).toInt()
    val result=(1..count).map{n->MeasuredSplit(n,minOf(width,run.meters-(n-1)*width),null)}.toMutableList()
    for(chunk in measuredSections(rows,allowPauses=true)){
        val first=chunk.first()
        val last=chunk.last()
        val cursor=CrossingTime(chunk)
        val n0=ceil((first.startMeters-METER_EPSILON)/width).toInt().coerceAtLeast(0)
        val n1=minOf(count,ceil(last.endMeters/width).toInt())
        for(n in n0 until n1){
            val start=n*width
            val finish=minOf(start+width,run.meters)
            if(finish>last.endMeters+METER_EPSILON)break
            val from=if(n==0 && first.coverage==0 && first.startMeters==0.0)0.0 else cursor.at(start)
            val to=cursor.at(finish)
            if(to>from)result[n]=result[n].copy(elapsedMs=(to-from).roundToLong())
        }
    }
    return result
}

internal fun measuredBests(rows:List<RunSegment>):List<BestEffort>{
    val best=mutableMapOf<EffortDistance,BestEffort>()
    for(chunk in measuredSections(rows,allowPauses=false)){
        val first=chunk.first()
        val last=chunk.last()
        for(distance in effortDistances){
            val length=distance.meters
            if(last.endMeters-first.startMeters+METER_EPSILON<length)continue
            val ends=CrossingTime(chunk)
            val starts=CrossingTime(chunk)
            fun consider(start:Double,elapsed:Double){
                val ms=elapsed.roundToLong()
                val current=best[distance]
                if(ms>0 && (current==null || ms<current.elapsedMs))
                    best[distance]=BestEffort(distance,first.runId,ms,start)
            }
            // With linear interpolation, a fastest window has at least one end on a sample.
            for(row in chunk){
                if(row.startMeters+length<=last.endMeters+METER_EPSILON)
                    consider(row.startMeters,ends.at(row.startMeters+length)-row.startMs)
                val start=row.endMeters-length
                if(start>=first.startMeters-METER_EPSILON)
                    consider(start.coerceAtLeast(first.startMeters),row.endMs-starts.at(start))
            }
        }
    }
    return effortDistances.mapNotNull{best[it]}
}
