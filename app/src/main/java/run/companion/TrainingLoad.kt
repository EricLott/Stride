package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

internal data class LoadWeek(val start:LocalDate,val total:Double,val rated:Int,val runs:Int)

internal fun loadWeeks(history:List<Workout>,labels:List<RunLabels>,today:LocalDate,zone:ZoneId):List<LoadWeek>{
    val first=today.minusDays(today.dayOfWeek.value-1L).minusWeeks(3)
    val efforts=labels.associate{it.runId to it.exertion}
    val totals=DoubleArray(4)
    val count=IntArray(4)
    val rated=IntArray(4)
    for(run in history.distinctBy{it.id}){
        if(run.status!="Finished")continue
        val date=Instant.ofEpochMilli(run.id).atZone(zone).toLocalDate()
        if(date<first || date>today)continue
        val week=((date.toEpochDay()-first.toEpochDay())/7).toInt()
        count[week]++
        val load=sessionLoad(run.ms,efforts[run.id]) ?: continue
        totals[week]+=load
        rated[week]++
    }
    return (0..3).map{LoadWeek(first.plusWeeks(it.toLong()),totals[it],rated[it],count[it])}
}

@Composable internal fun TrainingLoad(history:List<Workout>,store:Store){
    val labels by remember(store){store.journalLabels()}.collectAsState(emptyList())
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    val weeks=remember(history,labels,today,zone){loadWeeks(history,labels,today,zone)}
    val peak=weeks.maxOf{it.total}.coerceAtLeast(1.0)
    StridePanel(Modifier.fillMaxWidth()){
        Text("Training load",style=MaterialTheme.typography.titleLarge)
        Text("Rate effort in your run journal. Each run contributes active minutes × effort (1–10).",
            style=MaterialTheme.typography.bodyMedium)
        for(week in weeks){
            Spacer(Modifier.height(8.dp))
            Text("Week of ${week.start} · ${week.total.roundToInt()} pts · ${week.rated}/${week.runs} runs rated",
                style=MaterialTheme.typography.labelMedium)
            LinearProgressIndicator(progress={(week.total/peak).toFloat()},modifier=Modifier.fillMaxWidth())
        }
    }
}
