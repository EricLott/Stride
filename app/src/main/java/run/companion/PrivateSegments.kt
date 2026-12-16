package run.companion

import android.database.SQLException
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import java.text.DateFormat
import java.util.Date
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GPS_GAP_MS=20_000L
private const val MIN_METERS=200.0
private const val MAX_METERS=20_000.0
private const val ENDPOINT_RADIUS=25.0

internal data class PrivateSegment(val runId:Long,val startMs:Long,val endMs:Long,val name:String){
    val owner get()="private-segments:$runId"
    val key get()="$startMs:$endMs"
    fun setting()=Setting(owner,key,name)
}
internal data class SegmentEffort(val runId:Long,val startMs:Long,val endMs:Long){
    val durationMs get()=endMs-startMs
}

internal fun List<Setting>.privateSegments(runId:Long):List<PrivateSegment> = asSequence()
    .filter{it.owner=="private-segments:$runId" && it.value.isNotBlank() && it.value.length<=48}
    .mapNotNull{row->
        val fields=row.name.split(':')
        if(fields.size!=2)return@mapNotNull null
        val start=fields[0].toLongOrNull() ?: return@mapNotNull null
        val end=fields[1].toLongOrNull() ?: return@mapNotNull null
        if(start<0 || end<=start)null else PrivateSegment(runId,start,end,row.value)
    }.sortedBy{it.startMs}.toList()

private fun LocalTrackPoint.validPosition()=latitude in -90.0..90.0 && longitude in -180.0..180.0
private fun connected(a:LocalTrackPoint,b:LocalTrackPoint)=a.runId==b.runId && a.segment==b.segment &&
    b.activeMs-a.activeMs in 1L..GPS_GAP_MS
private fun separation(a:MapPoint,b:MapPoint)=hypot(a.east-b.east,a.north-b.north)

/** Distances along one uninterrupted recording, measured from one common origin. */
private class SegmentLine(val fixes:List<LocalTrackPoint>,origin:LocalTrackPoint){
    val vertices=fixes.map{projectPoint(it.latitude,it.longitude,origin)}
    val chain=DoubleArray(fixes.size)
    init{for(i in 1 until fixes.size)chain[i]=chain[i-1]+separation(vertices[i-1],vertices[i])}

    fun at(distance:Double):MapPoint{
        if(distance<=0)return vertices.first()
        if(distance>=chain.last())return vertices.last()
        val found=chain.binarySearch(distance)
        if(found>=0)return vertices[found]
        val i=-found-1
        val part=(distance-chain[i-1])/(chain[i]-chain[i-1])
        val a=vertices[i-1]
        val b=vertices[i]
        return MapPoint(a.east+(b.east-a.east)*part,a.north+(b.north-a.north)*part)
    }

    // Pick the closest recorded sample for each continuous visit to an endpoint.
    fun visits(endpoint:MapPoint):List<Int> = buildList{
        var index=-1
        var best=Double.POSITIVE_INFINITY
        for(i in vertices.indices){
            val distance=separation(endpoint,vertices[i])
            if(distance<=ENDPOINT_RADIUS){
                if(distance<best){index=i;best=distance}
            }else if(index>=0){
                add(index);index=-1;best=Double.POSITIVE_INFINITY
            }
        }
        if(index>=0)add(index)
    }
}

internal fun segmentSamples(ref:PrivateSegment,track:List<LocalTrackPoint>):List<LocalTrackPoint>{
    val part=track.asSequence().filter{it.runId==ref.runId && it.activeMs in ref.startMs..ref.endMs}
        .take(ROUTE_SAMPLE_LIMIT+1).toList()
    if(part.size !in 3..ROUTE_SAMPLE_LIMIT || part.first().activeMs!=ref.startMs || part.last().activeMs!=ref.endMs ||
        part.any{!it.validPosition()} || (1 until part.size).any{!connected(part[it-1],part[it])})return emptyList()
    val meters=SegmentLine(part,part.first()).chain.last()
    return if(meters in MIN_METERS..MAX_METERS)part else emptyList()
}

private fun matchingPasses(line:SegmentLine,samples:List<MapPoint>,distance:Double):List<SegmentEffort>{
    val divisions=samples.lastIndex
    val finishes=line.visits(samples.last())
    val results=mutableListOf<SegmentEffort>()
    var usedEnd=-1
    for(start in line.visits(samples.first())){
        if(start<usedEnd)continue
        var idx=finishes.binarySearch(start+2)
        if(idx<0)idx=-idx-1
        for(i in idx until finishes.size){
            val end=finishes[i]
            val length=line.chain[end]-line.chain[start]
            val tolerance=maxOf(35.0,distance*.12)
            if(length>distance+tolerance)break
            if(length<distance-tolerance)continue
            if(samples.indices.all{j->separation(samples[j],line.at(line.chain[start]+length*j/divisions))<=35.0}){
                results.add(SegmentEffort(line.fixes[start].runId,line.fixes[start].activeMs,line.fixes[end].activeMs))
                usedEnd=end
                break
            }
        }
    }
    return results
}

internal fun segmentEfforts(ref:PrivateSegment,recorded:Map<Long,List<LocalTrackPoint>>):List<SegmentEffort>{
    val source=segmentSamples(ref,recorded[ref.runId].orEmpty())
    if(source.isEmpty())return emptyList()
    val origin=source.first()
    val reference=SegmentLine(source,origin)
    val distance=reference.chain.last()
    val divisions=ceil(distance/12.0).toInt()
    val samples=(0..divisions).map{reference.at(distance*it/divisions)}
    val efforts=mutableListOf<SegmentEffort>()
    for((id,points) in recorded){
        if(id==ref.runId)continue
        var start=0
        for(i in 0..points.size){
            val boundary=i==points.size || !points[i].validPosition() || points[i].runId!=id
            val gap=!boundary && i>start && !connected(points[i-1],points[i])
            if(boundary || gap){
                if(i-start>=3)efforts+=matchingPasses(SegmentLine(points.subList(start,i),origin),samples,distance)
                start=if(boundary)i+1 else i
            }
        }
    }
    return efforts.sortedWith(compareBy<SegmentEffort>{it.durationMs}.thenByDescending{it.runId}.thenBy{it.startMs})
}

@Composable internal fun PrivateSegments(track:List<LocalTrackPoint>,recorded:Map<Long,List<LocalTrackPoint>>,store:Store,
                                         partialTrack:Boolean=false,
                                         onFollow:(runId:Long,startMs:Long,endMs:Long)->Unit){
    val runId=track.firstOrNull()?.runId ?: return
    if(runId<=0)return
    val settings by remember(store){store.settings()}.collectAsState(initial=emptyList())
    val saved=remember(settings,runId,partialTrack,track){
        settings.privateSegments(runId).filter{
            !partialTrack || (it.startMs>=track.first().activeMs && it.endMs<=track.last().activeMs)
        }
    }
    var creating by rememberSaveable(runId){mutableStateOf(false)}
    var selected by rememberSaveable(runId){mutableStateOf("")}
    var confirm by rememberSaveable(runId,selected){mutableStateOf(false)}
    var message by rememberSaveable(runId){mutableStateOf("")}
    val scope=rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("My segments",style=MaterialTheme.typography.titleLarge)
        if(creating){
            SegmentEditor(track,store,{creating=false}){ref->creating=false;selected=ref.key;message=""}
        }else{
            OutlinedButton(onClick={creating=true;selected="";message=""},enabled=track.size>=3){Text("Create segment")}
            if(track.size<3)Text("A segment needs at least three GPS samples and 200 m of continuous track.")
            for(ref in saved){
                TextButton(onClick={selected=if(selected==ref.key)"" else ref.key;message=""}){Text(ref.name)}
                if(selected==ref.key){
                    val samples=remember(ref,track){segmentSamples(ref,track)}
                    if(samples.isNotEmpty()){
                        Text("Source effort · ${duration(ref.endMs-ref.startMs)}")
                        TrackDrawing(listOf(samples),false)
                        OutlinedButton(onClick={onFollow(ref.runId,ref.startMs,ref.endMs)}){Text("Follow segment")}
                        val matches by produceState<List<SegmentEffort>?>(null,ref,recorded){
                            value=null
                            value=withContext(Dispatchers.Default){segmentEfforts(ref,recorded)}
                        }
                        val rows=matches
                        if(rows==null)Text("Checking this group’s complete routes…")
                        else if(rows.isEmpty())Text("No matching effort in this group’s other complete routes.")
                        else{
                            Text("This group’s estimated efforts · fastest first",style=MaterialTheme.typography.titleMedium)
                            var limit by rememberSaveable(ref.key){mutableIntStateOf(5)}
                            for(effort in rows.take(limit)){
                                val date=DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(effort.runId))
                                Text("${duration(effort.durationMs)} · $date · at ${duration(effort.startMs)}")
                            }
                            if(rows.size>limit)TextButton(onClick={limit+=5}){Text("Show more efforts")}
                        }
                    }else Text("The source GPS samples are unavailable.")
                    if(confirm){
                        Text("Remove “${ref.name}” from this route?")
                        Row{
                            TextButton(onClick={confirm=false}){Text("Keep segment")}
                            TextButton(onClick={scope.launch{
                                try{store.clear(ref.owner,ref.key);confirm=false;selected=""}
                                catch(_:SQLException){message="Could not remove the segment. Try again."}
                            }}){Text("Remove segment")}
                        }
                    }else TextButton(onClick={confirm=true}){Text("Remove segment")}
                }
            }
            if(message.isNotEmpty())Text(message)
        }
    }
}

@Composable private fun SegmentEditor(track:List<LocalTrackPoint>,store:Store,onCancel:()->Unit,onSaved:(PrivateSegment)->Unit){
    val id=track.first().runId
    val database=Data.of(LocalContext.current)
    var name by rememberSaveable(id){mutableStateOf("")}
    var first by rememberSaveable(id){mutableIntStateOf(0)}
    var last by rememberSaveable(id){mutableIntStateOf(track.lastIndex)}
    var issue by rememberSaveable(id){mutableStateOf("")}
    var saving by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    if(track.size<3)return
    val start=first.coerceIn(0,track.lastIndex-2)
    val end=last.coerceIn(start+2,track.lastIndex)
    val ref=PrivateSegment(id,track[start].activeMs,track[end].activeMs,name.trim())
    val chosen=remember(track,start,end){segmentSamples(ref,track)}
    val km=remember(chosen){if(chosen.isEmpty())0.0 else SegmentLine(chosen,chosen.first()).chain.last()/1000}
    OutlinedTextField(name,{if(it.length<=48)name=it},label={Text("Segment name")},singleLine=true,modifier=Modifier.fillMaxWidth())
    SamplePicker("Start",start,0,end-2,track){first=it}
    SamplePicker("Finish",end,start+2,track.lastIndex,track){last=it}
    if(chosen.isEmpty())Text("Choose 200 m to 20 km within one continuous GPS section.")
    else{
        TrackDrawing(listOf(chosen),false)
        Text("%.2f km · %s active".format(km,duration(ref.endMs-ref.startMs)))
    }
    StrideButton("Save segment",{
        if(!saving){
            saving=true
            scope.launch{
                try{
                    val error=database.withTransaction{
                        when{
                            segmentSamples(ref,store.trackWindow(id,ref.startMs,ref.endMs,ROUTE_SAMPLE_LIMIT+1,0).first()).isEmpty()->
                                "The source track changed. Select the samples again."
                            store.savedSettingValue(ref.owner,ref.key)!=null->"A segment already uses these two samples."
                            else->{store.save(ref.setting());null}
                        }
                    }
                    if(error==null)onSaved(ref) else issue=error
                }catch(_:SQLException){issue="Could not save this segment. Try again."}
                finally{saving=false}
            }
        }
    },Modifier.fillMaxWidth(),enabled=!saving && ref.name.isNotBlank() && chosen.isNotEmpty())
    if(issue.isNotEmpty())Text(issue)
    TextButton(onClick=onCancel,enabled=!saving){Text("Cancel")}
}

@Composable private fun SamplePicker(label:String,index:Int,min:Int,max:Int,track:List<LocalTrackPoint>,change:(Int)->Unit){
    Text("$label · sample ${index+1} of ${track.size} · ${duration(track[index].activeMs)}")
    if(max>min){
        Slider(value=index.toFloat(),onValueChange={change(it.roundToInt().coerceIn(min,max))},
            valueRange=min.toFloat()..max.toFloat())
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TextButton(onClick={change(index-1)},enabled=index>min){Text("Earlier")}
            TextButton(onClick={change(index+1)},enabled=index<max){Text("Later")}
        }
    }
}
