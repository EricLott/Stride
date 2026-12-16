package run.companion

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

enum class LogPeriod(val label:String) {
    Week("Week"), Month("Month"), Year("Year");

    fun start(date:LocalDate):LocalDate=when(this){
        Week->date.minusDays(date.dayOfWeek.value-1L)
        Month->date.withDayOfMonth(1)
        Year->date.withDayOfYear(1)
    }

    fun move(start:LocalDate,offset:Long):LocalDate=when(this){
        Week->start.plusWeeks(offset)
        Month->start.plusMonths(offset)
        Year->start.plusYears(offset)
    }
}

internal data class TrainingLogPeriod(
    val start:LocalDate,val next:LocalDate,val previous:LocalDate,
    val daysCompared:Int,val partialDay:Boolean,val runs:List<Workout>,
    val cumulativeKm:List<Double>,val previousKm:List<Double>,
    val totalMeters:Double,val activeMs:Long,val allTimeMs:Long,
    val farthest:Workout?,val longest:Workout?,val earliest:LocalDate?
)

private fun Workout.logMeters()=meters.takeIf{it.isFinite() && it>0} ?: 0.0
private fun Long.localDate(zone:ZoneId)=Instant.ofEpochMilli(this).atZone(zone).toLocalDate()

internal fun trainingLogPeriod(history:List<Workout>,period:LogPeriod,anchor:LocalDate,
                              asOf:Instant,zone:ZoneId):TrainingLogPeriod {
    val now=asOf.atZone(zone)
    val today=now.toLocalDate()
    val start=period.start(minOf(anchor,today))
    val next=period.move(start,1)
    val previous=period.move(start,-1)
    val end=minOf(next,today.plusDays(1))
    val elapsedDays=ChronoUnit.DAYS.between(start,end).toInt()
    val previousDays=ChronoUnit.DAYS.between(previous,start).toInt()
    val days=minOf(elapsedDays,previousDays)
    val partialDay=today<next && days==elapsedDays
    val selectedDaily=DoubleArray(days)
    val previousDaily=DoubleArray(days)
    val finished=history.filter{it.status=="Finished" && it.id in 1L..asOf.toEpochMilli()}
        .distinctBy{it.id}.sortedByDescending{it.id}
    val selected=mutableListOf<Workout>()
    val selectedLimit=if(partialDay)asOf.toEpochMilli()
        else start.plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()-1
    val priorLimit=if(partialDay)previous.plusDays(days-1L).atTime(now.toLocalTime())
        .atZone(zone).toInstant().toEpochMilli()
        else previous.plusDays(days.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()-1
    for(run in finished){
        val day=run.id.localDate(zone)
        if(day>=start && day<end){
            selected.add(run)
            if(run.id<=selectedLimit)selectedDaily[ChronoUnit.DAYS.between(start,day).toInt()]+=run.logMeters()/1000
        }else if(day>=previous && day<start && run.id<=priorLimit){
            previousDaily[ChronoUnit.DAYS.between(previous,day).toInt()]+=run.logMeters()/1000
        }
    }
    return TrainingLogPeriod(start,next,previous,days,partialDay,selected,
        selectedDaily.runningFold(0.0,Double::plus),previousDaily.runningFold(0.0,Double::plus),
        selected.sumOf{it.logMeters()},selected.sumOf{it.ms.coerceAtLeast(0L)},finished.sumOf{it.ms.coerceAtLeast(0L)},
        finished.filter{it.logMeters()>0}.maxByOrNull{it.meters},finished.filter{it.ms>0}.maxByOrNull{it.ms},
        finished.lastOrNull()?.id?.localDate(zone))
}

private fun activeTime(ms:Long):String {
    val minutes=ms.coerceAtLeast(0L)/60_000L
    return when{
        minutes>=60->"${minutes/60} h ${minutes%60} min"
        minutes>0->"$minutes min"
        else->"${ms.coerceAtLeast(0L)/1000L} s"
    }
}

private fun distance(km:Double)="%.2f km".format(km)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrainingLog(history:List<Workout>){
    var open by rememberSaveable{mutableStateOf(false)}
    OutlinedButton(onClick={open=true}){Text("Training log")}
    if(!open)return
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    var selected by rememberSaveable{mutableStateOf(LogPeriod.Week)}
    var anchorDay by rememberSaveable{mutableLongStateOf(today.toEpochDay())}
    val asOf=remember(history,selected,anchorDay,today){Instant.now()}
    val data=remember(history,selected,anchorDay,asOf,zone){
        trainingLogPeriod(history,selected,LocalDate.ofEpochDay(anchorDay),asOf,zone)
    }
    val date=DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    val dateTime=DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM,FormatStyle.SHORT)
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=MaterialTheme.colorScheme.surface){
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal=20.dp),contentPadding=PaddingValues(bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{
                Text("Training log",Modifier.semantics{heading()},style=MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    for(period in LogPeriod.values())FilterChip(selected=selected==period,
                        onClick={
                            if(data.start==selected.start(today))anchorDay=today.toEpochDay()
                            selected=period
                        },label={Text(period.label)})
                }
                val title=when(selected){
                    LogPeriod.Week->"${data.start.format(date)} – ${data.next.minusDays(1).format(date)}"
                    LogPeriod.Month->data.start.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
                    LogPeriod.Year->data.start.year.toString()
                }
                Text(title,style=MaterialTheme.typography.titleMedium)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TextButton(onClick={anchorDay=selected.move(data.start,-1).toEpochDay()},
                        enabled=data.earliest?.let{it<data.start}==true){Text("Previous")}
                    TextButton(onClick={anchorDay=today.toEpochDay()},enabled=data.start!=selected.start(today)){Text("Today")}
                    TextButton(onClick={anchorDay=selected.move(data.start,1).toEpochDay()},
                        enabled=data.next<=today){Text("Next")}
                }
                Text(distance(data.totalMeters/1000),style=MaterialTheme.typography.headlineMedium,
                    fontWeight=FontWeight.Bold)
                Text("${data.runs.size} ${if(data.runs.size==1)"run" else "runs"} · ${activeTime(data.activeMs)} active")
            }
            item{
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Cumulative distance",style=MaterialTheme.typography.titleMedium)
                val days=data.daysCompared.toLong()
                val last=data.start.plusDays(days-1)
                val priorLast=data.previous.plusDays(days-1)
                val cutoff=if(data.partialDay) " through "+asOf.atZone(zone).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)) else ""
                Text("First $days ${if(days==1L)"day" else "days"} of each ${selected.label.lowercase()}$cutoff.",
                    style=MaterialTheme.typography.bodySmall)
                DistanceLines(data.cumulativeKm,data.previousKm)
                Text("${data.start.format(date)} – ${last.format(date)} · ${distance(data.cumulativeKm.last())}",
                    color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodyMedium)
                Text("Previous · ${data.previous.format(date)} – ${priorLast.format(date)} · ${distance(data.previousKm.last())}",
                    color=MaterialTheme.colorScheme.tertiary,style=MaterialTheme.typography.bodyMedium)
            }
            item{
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Personal records",style=MaterialTheme.typography.titleMedium)
                data.farthest?.let{Text("Farthest run · ${distance(it.meters/1000)} · ${it.id.localDate(zone).format(date)}")}
                data.longest?.let{Text("Longest active run · ${activeTime(it.ms)} · ${it.id.localDate(zone).format(date)}")}
                Text("Total active time · ${activeTime(data.allTimeMs)}")
            }
            item{
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Runs this ${selected.label.lowercase()}",style=MaterialTheme.typography.titleMedium)
                if(data.runs.isEmpty())Text("No finished runs in this period.")
            }
            items(data.runs,key={it.id}){run->
                Column{
                    Text(Instant.ofEpochMilli(run.id).atZone(zone).format(dateTime),style=MaterialTheme.typography.labelMedium)
                    Text("${distance(run.logMeters()/1000)} · ${activeTime(run.ms)} active")
                }
            }
            item{StrideButton("Close",{open=false},Modifier.fillMaxWidth())}
        }
    }
}

@Composable
private fun DistanceLines(current:List<Double>,previous:List<Double>){
    val colors=MaterialTheme.colorScheme
    val peak=maxOf(current.last(),previous.last())
    if(peak<=0)return
    Canvas(Modifier.fillMaxWidth().height(78.dp).padding(vertical=8.dp)){
        drawLine(colors.outlineVariant,Offset(0f,size.height),Offset(size.width,size.height))
        fun line(values:List<Double>,color:Color,dashed:Boolean){
            val path=Path()
            values.forEachIndexed{day,value->
                val x=size.width*day/values.lastIndex
                val y=size.height*(1f-(value/peak).toFloat())
                if(day==0)path.moveTo(x,y) else path.lineTo(x,y)
            }
            val dash=if(dashed)PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx())) else null
            drawPath(path,color,style=Stroke(width=2.dp.toPx(),pathEffect=dash))
        }
        line(current,colors.primary,false)
        line(previous,colors.tertiary,true)
    }
}
