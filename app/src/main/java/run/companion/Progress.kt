package run.companion

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

fun Workout.points():Int {
    if(status!="Finished" || ms<60000)return 0
    return 10+(ms/60000).coerceAtMost(30).toInt()
}

data class Trail(val xp:Int,val thisWeek:Int,val weeks:Int,val lastReward:Int){
    val level get()=1+xp/100
}

fun trail(history:List<Workout>,today:LocalDate,zone:ZoneId):Trail {
    val monday=today.minusDays(today.dayOfWeek.value-1L)
    val eligible=history.distinctBy{it.id}.filter{it.points()>0}.sortedByDescending{it.id}
    val days=eligible.map{Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate()}.toSet()
    val weeks=days.map{it.minusDays(it.dayOfWeek.value-1L)}.toSet()
    var cursor=if(monday in weeks)monday else monday.minusWeeks(1)
    var streak=0
    while(cursor in weeks){streak++;cursor=cursor.minusWeeks(1)}
    return Trail(eligible.sumOf{it.points()},days.count{it>=monday && it<=today},streak,eligible.firstOrNull()?.points()?:0)
}

internal fun milestonesFor(run:Workout,history:List<Workout>,zone:ZoneId):List<String> {
    val earned=run.points()
    if(earned==0)return emptyList()
    val date=Instant.ofEpochMilli(run.id).atZone(zone).toLocalDate()
    val earlier=history.filter{it.id<run.id}
    val before=trail(earlier,date,zone)
    val after=trail(earlier+run,date,zone)
    return buildList {
        if(after.level>before.level)add("Level ${after.level} reached")
        if(before.thisWeek<3 && after.thisWeek>=3)add("Weekly quest complete · 3 active days")
    }
}

internal fun weekActivity(history:List<Workout>,today:LocalDate,zone:ZoneId):List<Pair<LocalDate,Boolean>> {
    val monday=today.minusDays(today.dayOfWeek.value-1L)
    val active=history.asSequence().distinctBy{it.id}.filter{it.points()>0}
        .map{Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate()}.toSet()
    return (0L..6L).map { index ->
        val day=monday.plusDays(index)
        day to (day<=today && day in active)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun TrailCard(history:List<Workout>,expedition:@Composable ()->Unit){
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    val progress=remember(history,today,zone){trail(history,today,zone)}
    val days=remember(history,today,zone){weekActivity(history,today,zone)}
    val dayRuns=remember(history,zone){
        history.distinctBy{it.id}.filter{it.status=="Finished"}.groupBy{Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate()}
    }
    val colors=MaterialTheme.colorScheme
    val locale=Locale.getDefault()
    val shortDate=remember(locale){DateTimeFormatter.ofPattern("MMM d",locale)}
    var selectedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("Your trail",Modifier.semantics{heading()},style=MaterialTheme.typography.headlineLarge)
        expedition()
        StridePanel(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("Level ${progress.level}",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("${100-progress.xp%100} XP to level ${progress.level+1}",style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
                Text("${progress.xp} XP",style=MaterialTheme.typography.titleMedium,
                    modifier=Modifier.clip(RoundedCornerShape(50)).background(colors.primaryContainer).padding(horizontal=12.dp,vertical=7.dp),
                    color=colors.onPrimaryContainer)
            }
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress={ (progress.xp%100)/100f },modifier=Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                color=colors.tertiary,trackColor=colors.surfaceContainerHighest)
            Spacer(Modifier.height(8.dp))
            Text(if(progress.lastReward==0)"Finish one active minute to earn your first XP."
                else "Last qualifying run +${progress.lastReward} XP",style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
        }
        Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text("${days.first().first.format(shortDate)} – ${days.last().first.format(shortDate)}",
                Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge)
            Text((if(progress.thisWeek>=3)"Weekly quest complete" else "${progress.thisWeek} of 3 active days")+
                " · ${progress.weeks}-week streak",style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
        }
        WeekTrail(days,dayRuns,today){day->selectedDay=day.toEpochDay()}
    }
    selectedDay?.let { epoch ->
        val day=LocalDate.ofEpochDay(epoch)
        val runs=dayRuns[day].orEmpty()
        ModalBottomSheet(onDismissRequest={selectedDay=null},
            sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
            shape=RoundedCornerShape(topStart=32.dp,topEnd=32.dp),containerColor=colors.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=24.dp,end=24.dp,bottom=16.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),style=MaterialTheme.typography.headlineSmall)
                if(runs.isNotEmpty()) {
                    Text("${runs.size} saved ${if(runs.size==1)"run" else "runs"} · ${runs.sumOf{it.points()}} XP",
                        style=MaterialTheme.typography.titleMedium)
                    Text("%.2f km · %s active".format(runs.sumOf{it.meters}/1000,duration(runs.sumOf{it.ms})))
                } else Text(when {
                    day>today -> "Upcoming day. Finish a run with one active minute on ${day.dayOfWeek.getDisplayName(TextStyle.FULL,locale)} to complete this stop."
                    day==today -> "Finish a run with one active minute to complete today’s stop."
                    else -> "No completed run was recorded on this day."
                })
                StrideButton("Close",{selectedDay=null},Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun WeekTrail(days:List<Pair<LocalDate,Boolean>>,dayRuns:Map<LocalDate,List<Workout>>,today:LocalDate,onDay:(LocalDate)->Unit) {
    val colors=MaterialTheme.colorScheme
    val locale=Locale.getDefault()
    val dayFormat=remember(locale){DateTimeFormatter.ofPattern("EEEE",locale)}
    val dateFormat=remember(locale){DateTimeFormatter.ofPattern("MMM d",locale)}
    val routeX=listOf(.19f,.75f,.25f,.79f,.19f,.73f,.23f)
    val rowHeight=91.dp*LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.secondaryContainer)) {
        val areaWidth=maxWidth
        Canvas(Modifier.fillMaxWidth().height(rowHeight*days.size)) {
            val band=size.height/days.size
            val ink=colors.onSecondaryContainer
            val nodes=routeX.mapIndexed { index,x->Offset(size.width*x,band*(index+.5f)) }
            nodes.zipWithNext().forEachIndexed { index,(top,bottom) ->
                val curve=Path().apply {
                    moveTo(top.x,top.y)
                    cubicTo(top.x,top.y+band*.60f,bottom.x,bottom.y-band*.60f,bottom.x,bottom.y)
                }
                val upcoming=days[index+1].first>today
                val line=if(upcoming) ink.copy(alpha=.38f) else colors.secondary
                drawPath(curve,line,style=Stroke(5.dp.toPx(),cap=StrokeCap.Round))
                drawPath(curve,colors.secondaryContainer,style=Stroke(1.5.dp.toPx(),cap=StrokeCap.Round,
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),6.dp.toPx()))))
            }
            nodes.forEachIndexed { index,point ->
                val (day,earned)=days[index]
                val radius=17.dp.toPx()
                if(day==today) drawCircle(ink,radius+5.dp.toPx(),point,style=Stroke(1.5.dp.toPx()))
                drawCircle(if(earned) colors.primaryContainer else colors.surface,radius,point)
                drawCircle(ink.copy(alpha=if(day>today).44f else 1f),radius,point,style=Stroke(2.dp.toPx()))
                if(earned) {
                    val check=Path().apply {
                        moveTo(point.x-radius*.43f,point.y)
                        lineTo(point.x-radius*.12f,point.y+radius*.30f)
                        lineTo(point.x+radius*.47f,point.y-radius*.33f)
                    }
                    drawPath(check,colors.onPrimaryContainer,style=Stroke(3.dp.toPx(),cap=StrokeCap.Round))
                } else if(day==today) drawCircle(colors.tertiary,4.dp.toPx(),point)
                else if(day<today) drawLine(ink,Offset(point.x-4.dp.toPx(),point.y),Offset(point.x+4.dp.toPx(),point.y),2.dp.toPx(),StrokeCap.Round)
            }
        }
        Column(Modifier.fillMaxWidth()) {
            days.forEachIndexed { index,(day,earned) ->
                val nodeOnLeft=routeX[index]<.5f
                val gap=26.dp
                val left=if(nodeOnLeft) areaWidth*routeX[index]+gap else 10.dp
                val right=if(nodeOnLeft) 10.dp else areaWidth*(1f-routeX[index])+gap
                val status=when {
                    earned -> "Completed · +${dayRuns[day].orEmpty().sumOf{it.points()}} XP"
                    day>today -> "Upcoming"
                    day==today -> "Open today"
                    else -> "No qualifying run"
                }
                val date=day.format(dayFormat)+" · "+day.format(dateFormat)
                Box(Modifier.fillMaxWidth().height(rowHeight).clickable(role=Role.Button,onClickLabel="View day details"){onDay(day)}
                    .semantics(mergeDescendants=true){},contentAlignment=if(nodeOnLeft) Alignment.CenterStart else Alignment.CenterEnd) {
                    Column(Modifier.fillMaxWidth().padding(start=left,end=right),
                        horizontalAlignment=if(nodeOnLeft) Alignment.Start else Alignment.End) {
                        Text(date,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold,color=colors.onSecondaryContainer)
                        Text(status,style=MaterialTheme.typography.bodySmall,color=colors.onSecondaryContainer)
                    }
                }
            }
        }
    }
}
