package run.companion

import kotlin.math.abs
import kotlin.math.roundToInt

/** Choose one observation that can be checked against the runner's own finished activities. */
internal fun runInsight(run:Workout,history:List<Workout>):String?{
    if(run.status!="Finished" || run.ms<60_000 || !run.meters.isFinite() || run.meters<200)return null
    val prior=history.filter{it.id<run.id && it.status=="Finished" && it.ms>=60_000 && it.meters.isFinite() && it.meters>=200}
        .distinctBy{it.id}.sortedByDescending{it.id}
    if(prior.isEmpty())return null
    val longest=prior.maxOf{it.meters}
    if(run.meters-longest>=100)return "Your longest saved run so far. You covered ${"%.2f".format((run.meters-longest)/1000)} km beyond your previous longest."
    val comparable=prior.filter{abs(it.meters/run.meters-1)<=.1}.take(5)
    if(comparable.size<3)return null
    val paces=comparable.map{it.ms/it.meters}.sorted()
    val typical=(paces[(paces.size-1)/2]+paces[paces.size/2])/2
    val difference=(run.ms/run.meters-typical).roundToInt()
    val baseline="your last ${paces.size} runs within 10% of this distance"
    return if(abs(difference)<3)"Your average pace was within 2 seconds per km of the median for $baseline."
        else "Your average pace was ${abs(difference)} seconds per km ${if(difference<0)"faster" else "slower"} than the median for $baseline."
}
