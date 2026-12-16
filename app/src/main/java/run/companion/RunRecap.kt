package run.companion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun RunRecap(run:Workout,history:List<Workout>,celebrate:Boolean=false,onHistory:()->Unit) {
    val zone=ZoneId.systemDefault()
    val milestones=remember(run,history,zone){milestonesFor(run,history,zone)}
    val postcard=remember(run,history,zone){postcardFor(run,history,zone)}
    val colors=MaterialTheme.colorScheme
    val haptics=LocalHapticFeedback.current
    val context=LocalContext.current
    val burst=remember(run.id){Animatable(1f)}
    var celebrated by rememberSaveable(run.id){mutableStateOf(false)}
    LaunchedEffect(run.id,celebrate) {
        if(celebrate && !celebrated) {
            celebrated=true
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            burst.snapTo(0f)
            burst.animateTo(1f,tween(750,easing=LinearEasing))
        }
    }
    StridePanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(if(run.manual)"Manual run recap" else "Run recap",Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge,
                                color=colors.onPrimaryContainer,fontWeight=FontWeight.Bold)
                            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(run.id)),
                                style=MaterialTheme.typography.bodySmall,color=colors.onPrimaryContainer)
                        }
                        FinishFlag(Modifier.size(44.dp))
                    }
                    Text("%.2f km".format(run.meters/1000),style=MaterialTheme.typography.displaySmall,
                        color=colors.onPrimaryContainer,fontWeight=FontWeight.Black)
                }
                if(burst.value<1f)Confetti(burst.value,Modifier.matchParentSize())
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                RecapMetric("Active time",duration(run.ms),Modifier.weight(1f))
                RecapMetric("Average pace",pace(run.ms,run.meters),Modifier.weight(1f))
            }
            HorizontalDivider(color=colors.outlineVariant)
            Text("${run.points()} XP earned",color=colors.onSurface,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
            remember(run,history){runInsight(run,history)}?.let{insight->
                Text(insight,style=MaterialTheme.typography.bodyMedium,color=colors.onSurface)
            }
            milestones.forEach { milestone -> Text(milestone,style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant) }
            if(postcard!=null)TrailPostcardCard(postcard)
            StrideButton("View history",onHistory,Modifier.fillMaxWidth())
            TextButton(onClick={
                val summary="%.2f km in %s · Average pace %s".format(run.meters/1000,duration(run.ms),pace(run.ms,run.meters))
                val send=android.content.Intent(android.content.Intent.ACTION_SEND)
                    .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,summary)
                context.startActivity(android.content.Intent.createChooser(send,"Share run summary"))
            }){Text("Share time and distance")}
        }
    }
}

@Composable
private fun RecapMetric(title:String,value:String,modifier:Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(title,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
    }
}

@Composable
private fun FinishFlag(modifier:Modifier) {
    val colors=MaterialTheme.colorScheme
    Canvas(modifier.clip(CircleShape).background(colors.onPrimaryContainer).padding(9.dp)) {
        val pole=Offset(size.width*.28f,size.height*.12f)
        drawLine(colors.primaryContainer,pole,Offset(pole.x,size.height*.9f),strokeWidth=2.dp.toPx(),cap=StrokeCap.Round)
        val flag=Path().apply {
            moveTo(pole.x,pole.y)
            lineTo(size.width*.88f,size.height*.23f)
            lineTo(pole.x,size.height*.52f)
            close()
        }
        drawPath(flag,colors.primaryContainer)
    }
}

@Composable
private fun Confetti(progress:Float,modifier:Modifier) {
    val colors=MaterialTheme.colorScheme
    val confetti=listOf(colors.onPrimaryContainer,colors.tertiary,colors.secondary)
    Canvas(modifier.clipToBounds()) {
        val source=Offset(size.width*.83f,size.height*.35f)
        repeat(17){i->
            val angle=(i/17f*2*PI).toFloat()
            val distance=(26+i%4*12).dp.toPx()*progress
            val position=Offset(source.x+cos(angle)*distance,source.y+sin(angle)*distance+32.dp.toPx()*progress*progress)
            val tip=position+Offset(cos(angle+progress*2)*4.dp.toPx(),sin(angle+progress*2)*4.dp.toPx())
            drawLine(confetti[i%confetti.size],position,tip,alpha=1f-progress,strokeWidth=2.dp.toPx(),cap=StrokeCap.Round)
        }
    }
}
