package run.companion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val tabs = listOf("Run" to R.drawable.navigation_run, "Coach" to R.drawable.navigation_coach, "Trail" to R.drawable.navigation_trail,
    "History" to R.drawable.navigation_journal, "Settings" to R.drawable.navigation_settings)

@Composable internal fun StrideDock(current:String, open:(String)->Unit) {
    val colors=MaterialTheme.colorScheme
    val haptic=LocalHapticFeedback.current
    NavigationBar(containerColor=colors.surface,tonalElevation=2.dp,windowInsets=WindowInsets(0,0,0,0)) {
        for ((name,icon) in tabs) NavigationBarItem(
            selected=current==name, onClick={if(current!=name)haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove);open(name)},
            icon={Icon(painterResource(icon),null,Modifier.size(24.dp))},
            label={Text(name,fontWeight=if(current==name)FontWeight.ExtraBold else FontWeight.SemiBold)},
            colors=NavigationBarItemDefaults.colors(indicatorColor=StrideColors.Lime,selectedIconColor=StrideColors.Ink,
                selectedTextColor=colors.onSurface,unselectedIconColor=colors.onSurfaceVariant,
                unselectedTextColor=colors.onSurfaceVariant)
        )
    }
}

@Composable internal fun RouteEntrance(destination:String,modifier:Modifier,content:@Composable ()->Unit) {
    key(destination){
        val progress=remember{Animatable(0f)}
        LaunchedEffect(Unit){progress.animateTo(1f,spring(dampingRatio=0.88f,stiffness=Spring.StiffnessMediumLow))}
        Box(modifier.graphicsLayer{alpha=0.78f+0.22f*progress.value;translationY=(1-progress.value)*8.dp.toPx()}) { content() }
    }
}

@Composable internal fun RunMasthead() {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Image(painterResource(R.drawable.stride),null,Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)))
            Text("Stride",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Black,fontStyle=FontStyle.Italic)
        }
        Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEE, MMM d",Locale.getDefault())),
            style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable internal fun ReadyCard(profile:String,onStart:()->Unit){
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(StrideColors.Ink)){
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min=208.dp)){
            Canvas(Modifier.matchParentSize()){
                val w=size.width;val h=size.height
                drawCircle(Color(0xff2B4551),w*.34f,Offset(w*.80f,h*.65f))
                for (i in 0..3) {
                    val line=Path().apply{moveTo(-.1f*w,(.76f+i*.105f)*h)
                        cubicTo(.24f*w,(.46f+i*.15f)*h,.51f*w,(1.28f+i*.08f)*h,1.08f*w,(.71f+i*.10f)*h)}
                    drawPath(line,Color(0xff52716C),style=Stroke(1.5.dp.toPx()))
                }
            }
            CompanionArt(profile,Modifier.align(Alignment.BottomEnd).width(maxWidth*.52f).height(170.dp))
            Column(Modifier.align(Alignment.TopStart).padding(20.dp).fillMaxWidth(.58f),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("Companion · "+profile,color=StrideColors.Lime,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold)
                Text("Ready to run",Modifier.semantics{heading()},fontSize=42.sp,lineHeight=43.sp,
                    fontWeight=FontWeight.Black,letterSpacing=(-1.6).sp,color=StrideColors.Cream)
            }
        }
        Box(Modifier.padding(start=16.dp,end=16.dp,bottom=16.dp,top=8.dp)){
            StrideButton("Start run",onStart,Modifier.fillMaxWidth())
        }
    }
}

@Composable internal fun WeekSummary(runs:List<Workout>,onTrail:()->Unit){
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    val days=remember(runs,today,zone){weekActivity(runs,today,zone)}
    StridePanel{
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Text("This week",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.ExtraBold)
            TextButton(onClick=onTrail){Text("View trail")}
        }
        val count=days.count{it.second}
        Text(if(count>=3)"Weekly goal reached" else "$count of 3 active days",style=MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            for ((day,done) in days){
                val current=day==today
                val fill=when{done->StrideColors.Lime;current->MaterialTheme.colorScheme.onSurface;else->MaterialTheme.colorScheme.surfaceVariant}
                val ink=when{done->StrideColors.Ink;current->MaterialTheme.colorScheme.surface;else->MaterialTheme.colorScheme.onSurfaceVariant}
                val dayDescription=day.format(DateTimeFormatter.ofPattern("EEEE, MMMM d",Locale.getDefault()))+
                    when{done->", active day";current->", today";day.isAfter(today)->", upcoming";else->", no qualifying run"}
                Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.weight(1f).clearAndSetSemantics{contentDescription=dayDescription}){
                    Text(day.dayOfWeek.getDisplayName(TextStyle.NARROW,Locale.getDefault()),style=MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.size(28.dp).background(fill,RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center){
                        Text(if(done)"✓" else day.dayOfMonth.toString(),color=ink,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable internal fun LiveMetrics(profile:String,live:Live,audio:String,display:RunDisplay=RunDisplay()){
    val main=display.layout.first()
    Column(Modifier.fillMaxWidth().background(StrideColors.Ink,RoundedCornerShape(24.dp)).padding(20.dp)){
        Text("$profile   ·   ${live.status}",color=StrideColors.Lime,style=MaterialTheme.typography.labelLarge)
        if(main!=RunField.Distance){
            Text(display.label(main),color=StrideColors.Cream.copy(alpha=.84f),style=MaterialTheme.typography.labelLarge)
        }
        val value=display.value(main,live)
        Text(value,color=StrideColors.Cream,style=if(value.length>8) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayLarge,
            fontWeight=FontWeight.Black)
        if(display.layout.size>1){
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color=StrideColors.Cream.copy(alpha=.25f))
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(metric in display.layout.drop(1).take(2)){
                    RunMetric(display.label(metric),display.value(metric,live),Modifier.weight(1f))
                }
            }
            display.layout.getOrNull(3)?.let{metric->
                Spacer(Modifier.height(12.dp))
                RunMetric(display.label(metric),display.value(metric,live))
            }
        }
    }
    val voiceStatus=if(audio.startsWith("Voice ",ignoreCase=true))audio else "Voice "+audio
    Text(live.gps+"    •    "+voiceStatus,style=MaterialTheme.typography.bodyMedium)
}

@Composable private fun RunMetric(label:String,value:String,modifier:Modifier=Modifier){
    Column(modifier){
        Text(label,color=StrideColors.Cream.copy(alpha=.84f),style=MaterialTheme.typography.labelMedium)
        Text(value,color=StrideColors.Lime,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.ExtraBold)
    }
}

@Composable internal fun RunActions(status:String,onPauseResume:()->Unit,onFinish:()->Unit,onRetry:()->Unit){
    Surface(color=MaterialTheme.colorScheme.background){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            when(status){
                "Running","Paused"->{
                    StrideButton(if(status=="Paused")"Resume" else "Pause",onPauseResume,Modifier.weight(1f))
                    OutlinedButton(onClick=onFinish,modifier=Modifier.weight(1f).heightIn(min=52.dp),
                        shape=RoundedCornerShape(16.dp)){Text("Finish & save")}
                }
                "Saving"->Text("Saving your run…",modifier=Modifier.padding(8.dp))
                "Save failed"->StrideButton("Retry save",onRetry,Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable internal fun HistoryHeading(runs:List<Workout>){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Run journal",Modifier.semantics{heading()},style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Black)
        val completed=runs.filter{it.status=="Finished"}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for (summary in listOf("${completed.size} "+if(completed.size==1)"run" else "runs", "${completed.sumOf{it.points()}} XP")){
                Text(summary,Modifier.background(MaterialTheme.colorScheme.secondaryContainer,RoundedCornerShape(16.dp))
                    .padding(horizontal=12.dp,vertical=6.dp),color=MaterialTheme.colorScheme.onSecondaryContainer,
                    style=MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable internal fun EmptyHistory(profile:String,onRun:()->Unit){
    StridePanel(modifier=Modifier.fillMaxWidth()){
        CompanionArt(profile,Modifier.fillMaxWidth().height(112.dp),animated=false)
        Text("Your first run will appear here.",style=MaterialTheme.typography.titleMedium)
        TextButton(onClick=onRun){Text("Go to run")}
    }
}

@Composable internal fun RecentRun(run:Workout,open:()->Unit){
    StridePanel(Modifier.fillMaxWidth()){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer,RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center){
                Icon(painterResource(R.drawable.navigation_journal),null,Modifier.size(23.dp),tint=MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Column(Modifier.weight(1f)){
                Text("Last run",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text("%.2f km · %s".format(run.meters/1000,duration(run.ms)),style=MaterialTheme.typography.titleMedium)
            }
            TextButton(onClick=open){Text("Recap")}
        }
    }
}

@Composable internal fun SettingSections(current:String,open:(String)->Unit){
    val colors=MaterialTheme.colorScheme
    val haptic=LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceVariant).padding(4.dp)){
        for (section in listOf("Companion","Training","Audio")) {
            val active=section==current
            Surface(
                selected=active, onClick={if(!active)haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove);open(section)},
                modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(14.dp),
                color=if(active)colors.surface else Color.Transparent,
                contentColor=if(active)colors.onSurface else colors.onSurfaceVariant
            ){Box(contentAlignment=Alignment.Center){Text(section,style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.Bold)}}
        }
    }
}
