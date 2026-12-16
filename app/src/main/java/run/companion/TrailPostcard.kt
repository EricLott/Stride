package run.companion

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal sealed interface TrailPostcard {
    data class Distance(val kilometers:Int):TrailPostcard
    data class Return(val previousDate:LocalDate):TrailPostcard
}

internal fun postcardFor(run:Workout,history:List<Workout>,zone:ZoneId):TrailPostcard? {
    if(run.points()==0)return null
    val prior=history.filter{it.id<run.id && it.points()>0}
    val previousBest=prior.filter{it.meters.isFinite()}.maxOfOrNull{it.meters} ?: 0.0
    return awardFor(run,previousBest,prior.maxOfOrNull{it.id},zone)
}

private fun awardFor(run:Workout,previousBest:Double,previousId:Long?,zone:ZoneId):TrailPostcard? {
    if(run.meters.isFinite()){
        for(km in listOf(10,5,1)){
            val meters=km*1000
            if(run.meters>=meters && previousBest<meters)return TrailPostcard.Distance(km)
        }
    }
    val lastDate=previousId?.let{Instant.ofEpochMilli(it).atZone(zone).toLocalDate()} ?: return null
    val date=Instant.ofEpochMilli(run.id).atZone(zone).toLocalDate()
    return if(date.toEpochDay()-lastDate.toEpochDay()>=7)TrailPostcard.Return(lastDate) else null
}

internal data class EarnedPostcard(val runId:Long,val postcard:TrailPostcard)

internal fun postcardCollection(history:List<Workout>,zone:ZoneId,asOf:Long):List<EarnedPostcard> {
    val runs=history.filter{it.id<=asOf && it.points()>0}.distinctBy{it.id}.sortedBy{it.id}
    var previous:Long?=null
    var best=0.0
    return buildList {
        for(run in runs){
            awardFor(run,best,previous,zone)?.let{add(EarnedPostcard(run.id,it))}
            previous=run.id
            if(run.meters.isFinite())best=maxOf(best,run.meters)
        }
        reverse()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistoryPostcards(history:List<Workout>,canOpenRecap:Boolean,onRecap:(Long)->Unit){
    var open by rememberSaveable{mutableStateOf(false)}
    val zone=ZoneId.systemDefault()
    val cards=remember(history,zone,open){postcardCollection(history,zone,System.currentTimeMillis())}
    OutlinedButton(onClick={open=true}){Text("Postcards (${cards.size})")}
    if(!open)return
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=MaterialTheme.colorScheme.surface,shape=RoundedCornerShape(topStart=32.dp,topEnd=32.dp)){
        Column(Modifier.fillMaxWidth().padding(start=20.dp,end=20.dp,bottom=16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("Your postcards",Modifier.semantics{heading()},style=MaterialTheme.typography.headlineSmall)
            if(cards.isEmpty()){
                Text("Record a 1 km run lasting at least a minute to earn your first distance postcard.",
                    style=MaterialTheme.typography.bodyMedium)
            }else{
                LazyColumn(Modifier.weight(1f,fill=false),verticalArrangement=Arrangement.spacedBy(10.dp)){
                    items(cards,key={it.runId}){card->
                        val date=Instant.ofEpochMilli(card.runId).atZone(zone).toLocalDate()
                            .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                        val openRecap={open=false;onRecap(card.runId)}
                        TrailPostcardCard(card.postcard,date,openRecap.takeIf{canOpenRecap})
                    }
                }
            }
            StrideButton("Close",{open=false},Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun TrailPostcardCard(postcard:TrailPostcard,label:String="Trail postcard",onClick:(()->Unit)?=null) {
    val colors=MaterialTheme.colorScheme
    val shape=RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(colors.secondaryContainer)
        .border(1.dp,colors.outlineVariant,shape)
        .then(if(onClick!=null)Modifier.clickable(role=Role.Button,onClickLabel="View run recap",onClick=onClick) else Modifier)
        .padding(12.dp).semantics(mergeDescendants=true){},
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
        Canvas(Modifier.size(74.dp,60.dp).clip(RoundedCornerShape(8.dp)).background(colors.onSecondaryContainer)) {
            val w=size.width
            val h=size.height
            val distance=(postcard as? TrailPostcard.Distance)?.kilometers ?: 0
            val peak=when(distance){10->.19f;5->.31f;else->.43f}
            drawCircle(colors.secondaryContainer,w*.105f,Offset(w*.78f,h*.22f))
            val mountains=Path().apply{
                moveTo(0f,h*.68f)
                lineTo(w*.31f,h*peak)
                lineTo(w*.55f,h*.57f)
                lineTo(w*.73f,h*.38f)
                lineTo(w,h*.62f)
                lineTo(w,h)
                lineTo(0f,h)
                close()
            }
            drawPath(mountains,colors.secondaryContainer)
            val trail=Path().apply{
                moveTo(w*.2f,h)
                cubicTo(w*.34f,h*.80f,w*.83f,h*.85f,w*.60f,h*.71f)
                quadraticTo(w*.45f,h*.62f,w*.59f,h*.56f)
            }
            drawPath(trail,colors.onSecondaryContainer,style=Stroke(width=2.dp.toPx(),cap=StrokeCap.Round))
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
            Text(label,style=MaterialTheme.typography.labelMedium,color=colors.onSecondaryContainer)
            Text(when(postcard){
                is TrailPostcard.Distance->"Your first ${postcard.kilometers}K in Stride"
                is TrailPostcard.Return->"Welcome back"
            },style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=colors.onSecondaryContainer)
            if(postcard is TrailPostcard.Return){
                val date=postcard.previousDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                Text("You last logged a minute or more on $date.",style=MaterialTheme.typography.bodySmall,color=colors.onSecondaryContainer)
            }
        }
        if(onClick!=null)Text("›",Modifier.clearAndSetSemantics{},style=MaterialTheme.typography.titleLarge,color=colors.onSecondaryContainer)
    }
}
