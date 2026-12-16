package run.companion

import kotlin.math.roundToLong

internal class Splits {
    private var completed=0
    private var previousCrossingMs=0L

    fun crossing(before:Double,after:Double,startMs:Long,endMs:Long):String? {
        val km=(after/1000).toInt()
        if(km<=completed || after<=before)return null
        val fraction=((km*1000.0-before)/(after-before)).coerceIn(0.0,1.0)
        val crossingMs=startMs+((endMs-startMs)*fraction).roundToLong()
        val seconds=((crossingMs-previousCrossingMs).coerceAtLeast(0)/1000.0).roundToLong()
        completed=km
        previousCrossingMs=crossingMs
        val mins=seconds/60
        val secs=seconds%60
        val elapsed=listOfNotNull(
            if(mins>0)"$mins "+if(mins==1L)"minute" else "minutes" else null,
            if(secs>0 || mins==0L)"$secs "+if(secs==1L)"second" else "seconds" else null
        ).joinToString(" ")
        return "Kilometer $km. Split time $elapsed."
    }
}
