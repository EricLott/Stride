package run.companion

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong

internal const val ANALYSIS_OWNER="training:run-analysis"
internal data class PaceZones(val fast:Int=300,val steady:Int=390){
    init {require(fast in 60..3599 && steady in fast+1..3600){"Set a faster first cutoff and a slower second cutoff between 1:00 and 60:00/km."}}
    fun timeInZones(rows:List<RunSegment>):List<Long>{
        val times=LongArray(3)
        for(row in rows){
            val delta=row.endMeters-row.startMeters
            val ms=row.endMs-row.startMs
            if(!delta.isFinite() || delta<=0 || ms<=0)continue
            val pace=ms/delta // milliseconds per meter == seconds per kilometer
            val zone=when{pace<=fast->0;pace<=steady->1;else->2}
            times[zone]+=ms
        }
        return times.toList()
    }
}
internal fun readZones(settings:List<Setting>):PaceZones {
    val values=settings.setting(ANALYSIS_OWNER,"zones").split("|")
    return runCatching{PaceZones(values[0].toInt(),values[1].toInt())}.getOrDefault(PaceZones())
}
internal fun parsePaceCutoff(value:String):Int{
    val match=Regex("""(\d{1,2}):([0-5]\d)""").matchEntire(value.trim())
    require(match!=null){"Enter each pace as minutes:seconds, for example 5:30."}
    return match.groupValues[1].toInt()*60+match.groupValues[2].toInt()
}
internal suspend fun Store.savePaceZones(fast:String,steady:String){
    val zones=PaceZones(parsePaceCutoff(fast),parsePaceCutoff(steady))
    save(Setting(ANALYSIS_OWNER,"zones","${zones.fast}|${zones.steady}"))
}
internal suspend fun Store.saveSplitUnit(unit:SplitUnit)=save(Setting(ANALYSIS_OWNER,"splitUnit",unit.name))
internal val predictedDistances=effortDistances.filter{it.meters>=5000}
internal data class RaceEstimate(val target:EffortDistance,val source:BestEffort,val elapsedMs:Long)

internal fun estimateRace(target:EffortDistance,efforts:List<BestEffort>):RaceEstimate?{
    if(target !in predictedDistances)return null
    val source=efforts.filter{
        val ratio=target.meters/it.distance.meters
        it.distance in effortDistances && it.distance!=target && it.distance.meters>=1000 &&
            ratio in 0.5..4.0 && it.elapsedMs>0 && it.runId>0
    }.minByOrNull{abs(ln(target.meters/it.distance.meters))} ?: return null
    val projected=(source.elapsedMs*(target.meters/source.distance.meters).pow(1.06)).roundToLong()
    return RaceEstimate(target,source,projected)
}

internal suspend fun Store.saveRaceTarget(target:EffortDistance){
    require(target in predictedDistances)
    save(Setting(ANALYSIS_OWNER,"target",target.label))
}
internal suspend fun Store.saveRaceEstimate(estimate:RaceEstimate){
    require(estimate==estimateRace(estimate.target,listOf(estimate.source)))
    val source=estimate.source
    val value=listOf(source.distance.label,source.runId,source.elapsedMs,source.startMeters,estimate.elapsedMs).joinToString("|")
    save(Setting(ANALYSIS_OWNER,"estimate:${estimate.target.label}",value))
}
internal fun readRaceEstimate(target:EffortDistance,settings:List<Setting>):RaceEstimate?{
    val fields=settings.setting(ANALYSIS_OWNER,"estimate:${target.label}").split("|")
    if(fields.size!=5)return null
    val distance=effortDistances.find{it.label==fields[0]} ?: return null
    val runId=fields[1].toLongOrNull() ?: return null
    val ms=fields[2].toLongOrNull() ?: return null
    val start=fields[3].toDoubleOrNull()?.takeIf{it.isFinite() && it>=0} ?: return null
    val result=estimateRace(target,listOf(BestEffort(distance,runId,ms,start))) ?: return null
    return result.takeIf{it.elapsedMs==fields[4].toLongOrNull()}
}
