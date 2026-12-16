package run.companion

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private data class SplitDetail(val splits:List<MeasuredSplit>,val efforts:List<BestEffort>,val zoneMs:List<Long>)

@Composable internal fun RunAnalysis(run:Workout,store:Store){
    val settings by remember(store){store.settings()}.collectAsState(initial=null)
    val saved=settings ?: return
    val zones=readZones(saved)
    val unit=SplitUnit.values().find{it.name==saved.setting(ANALYSIS_OWNER,"splitUnit")} ?: SplitUnit.KILOMETER
    val scope=rememberCoroutineScope()
    var error by remember{mutableStateOf("")}
    val results=remember(run,store,zones,unit){store.runSegments(run.id).map{rows->
        SplitDetail(measuredSplits(run,rows,unit),measuredBests(rows),zones.timeInZones(rows))
    }.flowOn(Dispatchers.Default)}
    val detail by results.collectAsState(initial=null)
    StridePanel(Modifier.fillMaxWidth()){
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Splits",Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                SplitUnit.values().forEach{choice->
                    FilterChip(selected=unit==choice,onClick={scope.launch{
                        try{store.saveSplitUnit(choice);error=""}catch(_:SQLiteException){error="Could not save the split unit."}
                    }},label={Text(if(choice==SplitUnit.KILOMETER)"Kilometers" else "Miles")})
                }
            }
            if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
            val analysis=detail
            if(analysis==null)Text("Loading splits…")
            else if(analysis.splits.isEmpty())Text("This run has no saved distance samples.",style=MaterialTheme.typography.bodyMedium)
            else{
                val complete=analysis.splits.filter{it.meters==unit.meters && it.elapsedMs!=null}
                val fastest=complete.minByOrNull{it.elapsedMs!!}
                if(fastest!=null && complete.size>1)
                    Text("Fastest split · #${fastest.number} in ${duration(fastest.elapsedMs!!)}",
                        color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold)
                for(split in analysis.splits){
                    val label=when{
                        split.meters==unit.meters -> (if(unit==SplitUnit.KILOMETER)"Km " else "Mile ")+split.number
                        unit==SplitUnit.MILE -> "Final %.2f mi".format(split.meters/unit.meters)
                        else -> "Final ${split.meters.roundToInt()} m"
                    }
                    val ms=split.elapsedMs
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text(label)
                        Text(if(ms==null)"Missing samples" else "${duration(ms)}  ·  ${duration((ms*unit.meters/split.meters).toLong())}/${unit.symbol}")
                    }
                }
                ZoneBreakdown(zones,analysis.zoneMs,store)
                if(analysis.efforts.isNotEmpty()){
                    HorizontalDivider()
                    Text("Best efforts this run",style=MaterialTheme.typography.titleMedium)
                    for(best in analysis.efforts)EffortLine(best,false)
                }
            }
        }
    }
}

@Composable internal fun PersonalBests(store:Store){
    var open by rememberSaveable{mutableStateOf(false)}
    StridePanel(Modifier.fillMaxWidth()){
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text("Personal bests",Modifier.semantics{heading()},style=MaterialTheme.typography.titleLarge)
            TextButton(onClick={open=!open}){Text(if(open)"Hide best efforts" else "View best efforts")}
            if(open){
                val flow=remember(store){store.finishedSegmentRunIds().distinctUntilChanged().map{ids->
                    val fastest=mutableMapOf<EffortDistance,BestEffort>()
                    for(id in ids)for(record in measuredBests(store.runSegments(id).first())){
                        val previous=fastest[record.distance]
                        if(previous==null || record.elapsedMs<previous.elapsedMs)fastest[record.distance]=record
                    }
                    effortDistances.mapNotNull{fastest[it]}
                }.flowOn(Dispatchers.Default)}
                val bests by flow.collectAsState(initial=null)
                val rows=bests
                if(rows==null)Text("Loading best efforts…")
                else if(rows.isEmpty())Text("Record 400 m of continuous GPS distance to set your first best.")
                else{
                    for(best in rows)EffortLine(best,true)
                    Text("Each effort uses a continuous stretch of a finished run. Pauses and GPS gaps end a stretch.",
                        style=MaterialTheme.typography.bodySmall)
                    RaceProjection(store,rows)
                }
            }
        }
    }
}

@Composable private fun ZoneBreakdown(zones:PaceZones,times:List<Long>,store:Store){
    val total=times.sum()
    val scope=rememberCoroutineScope()
    var edit by rememberSaveable{mutableStateOf(false)}
    var fast by rememberSaveable(zones){mutableStateOf(duration(zones.fast*1000L))}
    var steady by rememberSaveable(zones){mutableStateOf(duration(zones.steady*1000L))}
    var error by remember{mutableStateOf("")}
    HorizontalDivider()
    Text("Time in pace zones",style=MaterialTheme.typography.titleMedium)
    Text("Based on time between accepted GPS fixes. Cutoffs use min/km.",style=MaterialTheme.typography.bodySmall)
    val labels=listOf("Fast · up to ${duration(zones.fast*1000L)}","Steady · up to ${duration(zones.steady*1000L)}","Easy · slower")
    for(i in labels.indices){
        val fraction=if(total==0L)0f else times[i].toFloat()/total
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text(labels[i])
            Text("${duration(times[i])} · ${(100*fraction).roundToInt()}%")
        }
        LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth())
    }
    if(edit){
        OutlinedTextField(fast,{fast=it},singleLine=true,label={Text("Fast cutoff (min:sec/km)")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(steady,{steady=it},singleLine=true,label={Text("Steady cutoff (min:sec/km)")},modifier=Modifier.fillMaxWidth())
        TextButton(onClick={scope.launch{
            try{store.savePaceZones(fast,steady);error="";edit=false}
            catch(e:IllegalArgumentException){error=e.message.orEmpty()}
            catch(_:SQLiteException){error="Could not save pace zones."}
        }}){Text("Save zones")}
        if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
    }else TextButton(onClick={edit=true}){Text("Edit pace zones")}
}

@Composable private fun RaceProjection(store:Store,efforts:List<BestEffort>){
    val settings by remember(store){store.settings()}.collectAsState(initial=null)
    val saved=settings ?: return
    val target=predictedDistances.find{it.label==saved.setting(ANALYSIS_OWNER,"target")} ?: predictedDistances.first()
    val scope=rememberCoroutineScope()
    var message by remember(target){mutableStateOf("")}
    var choosing by remember{mutableStateOf(false)}
    val estimate=estimateRace(target,efforts)
    val snapshot=readRaceEstimate(target,saved)
    HorizontalDivider()
    Text("Race estimate",style=MaterialTheme.typography.titleMedium)
    Box{
        OutlinedButton(onClick={choosing=true}){Text("Distance · ${target.label}")}
        DropdownMenu(expanded=choosing,onDismissRequest={choosing=false}){
            for(d in predictedDistances)DropdownMenuItem(text={Text(d.label)},onClick={
                choosing=false
                scope.launch{try{store.saveRaceTarget(d)}catch(_:SQLiteException){message="Could not save race distance."}}
            })
        }
    }
    if(estimate!=null){
        Text("Estimated ${target.label} · ${duration(estimate.elapsedMs)}",fontWeight=FontWeight.Bold)
        Text("From your ${estimate.source.distance.label} in ${duration(estimate.source.elapsedMs)} on "+
            DateFormat.getDateInstance(DateFormat.SHORT).format(Date(estimate.source.runId))+".")
        Text("Uses the Riegel model with an exponent of 1.06. Assumes a race-level effort, similar terrain and conditions, and training for the target distance.",
            style=MaterialTheme.typography.bodySmall)
        if(snapshot!=estimate)TextButton(onClick={scope.launch{
            try{store.saveRaceEstimate(estimate);message=""}catch(_:SQLiteException){message="Could not save estimate."}
        }}){Text("Save estimate")}
    }else Text("Record a continuous best at a nearby distance. Estimates need a measured effort of at least 1 km and project up to four times that distance.")
    if(snapshot!=null)Text("Saved ${target.label} estimate · ${duration(snapshot.elapsedMs)} (from ${snapshot.source.distance.label} in ${duration(snapshot.source.elapsedMs)})")
    if(message.isNotEmpty())Text(message,color=MaterialTheme.colorScheme.error)
}

@Composable private fun EffortLine(effort:BestEffort,showDate:Boolean){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        Text(effort.distance.label)
        val date=if(showDate)"  ·  "+DateFormat.getDateInstance(DateFormat.SHORT).format(Date(effort.runId)) else ""
        Text(duration(effort.elapsedMs)+date,fontWeight=FontWeight.SemiBold)
    }
}
