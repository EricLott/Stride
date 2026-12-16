package run.companion

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private fun routeDate(id:Long):String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT).format(Date(id))
internal const val ROUTE_PAGE_SIZE=4
internal const val ROUTE_SAMPLE_LIMIT=20_000

/** Draw in one local projection. Repeated passes build up ink in the coverage view. */
@Composable internal fun TrackDrawing(tracks:List<List<LocalTrackPoint>>, coverage:Boolean, here:Pair<Double,Double>?=null) {
    val origin=tracks.firstNotNullOfOrNull{it.firstOrNull()} ?: return
    val lines=remember(tracks,origin){
        buildList<List<MapPoint>>{
            for(track in tracks){
                val stride=((track.size+999)/1000).coerceAtLeast(1)
                var line=mutableListOf<MapPoint>()
                for((i,fix) in track.withIndex()){
                    if(i>0 && fix.segment!=track[i-1].segment){
                        if(line.isNotEmpty())add(line)
                        line=mutableListOf()
                    }
                    if(i%stride==0 || i==track.lastIndex)line.add(projectPoint(fix.latitude,fix.longitude,origin))
                }
                if(line.isNotEmpty())add(line)
            }
        }
    }
    val dot=here?.let{projectPoint(it.first,it.second,origin)}
    val bounds=remember(lines){
        doubleArrayOf(lines.minOf{it.minOf{p->p.east}},lines.maxOf{it.maxOf{p->p.east}},
            lines.minOf{it.minOf{p->p.north}},lines.maxOf{it.maxOf{p->p.north}})
    }
    val ink=MaterialTheme.colorScheme.primary
    val accent=MaterialTheme.colorScheme.tertiary
    Box(Modifier.fillMaxWidth().height(178.dp).clip(RoundedCornerShape(16.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)){
        OfflineMapLayer(origin,bounds,Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize().semantics{
            contentDescription=if(coverage)"Personal route coverage. Repeated routes appear darker." else "Saved route outline"
        }){
        val scale=minOf((size.width-32.dp.toPx())/(bounds[1]-bounds[0]).coerceAtLeast(1.0),
            (size.height-32.dp.toPx())/(bounds[3]-bounds[2]).coerceAtLeast(1.0))
        fun xy(p:MapPoint)=Offset((size.width/2+(p.east-(bounds[0]+bounds[1])/2)*scale).toFloat(),
            (size.height/2-(p.north-(bounds[2]+bounds[3])/2)*scale).toFloat())
        for(line in lines){
            val path=Path()
            line.forEachIndexed{i,p->val q=xy(p);if(i==0)path.moveTo(q.x,q.y) else path.lineTo(q.x,q.y)}
            if(line.size==1) drawCircle(ink,2.dp.toPx(),xy(line.first()))
            else drawPath(path,if(coverage)ink.copy(alpha=.36f) else ink,style=Stroke(width=3.dp.toPx()))
        }
        dot?.let{drawCircle(accent,6.dp.toPx(),xy(it))}
    }
    }
}

@Composable private fun routeIndex(store:Store,page:Int):List<RecordedRoute>?=key(store,page){
    val rows by remember{store.routePage(ROUTE_PAGE_SIZE+1,page.toLong()*ROUTE_PAGE_SIZE)}.collectAsState(initial=null)
    rows
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RouteLibrary(history:List<Workout>,store:Store,idle:Boolean,onFollow:(Long,Long,Long)->Unit) {
    var open by rememberSaveable{mutableStateOf(false)}
    var selected by rememberSaveable{mutableLongStateOf(0L)}
    var confirm by rememberSaveable{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    OutlinedButton(onClick={open=true}){Text("Routes")}
    if(!open)return
    var page by rememberSaveable{mutableIntStateOf(0)}
    var comparePage by rememberSaveable(selected,page){mutableIntStateOf(page)}
    var window by rememberSaveable(selected){mutableIntStateOf(0)}
    val index=routeIndex(store,page)
    val visible=index.orEmpty().take(ROUTE_PAGE_SIZE)
    val selectedRow=visible.find{it.runId==selected}
    val oversized=selectedRow!=null && selectedRow.samples>ROUTE_SAMPLE_LIMIT
    val skip=if(oversized)window.toLong()*ROUTE_SAMPLE_LIMIT else 0L
    val compareIndex=if(selectedRow!=null && comparePage!=page)routeIndex(store,comparePage) else index
    val comparison=compareIndex.orEmpty().take(ROUTE_PAGE_SIZE)
    // Finished recordings are immutable. The live index changes when points are added or erased.
    // Keep the selected geometry when the runner changes comparison groups.
    val track=key(store,selectedRow,skip){
        val rows by produceState(emptyList<LocalTrackPoint>()){
            if(selectedRow!=null)value=store.trackWindow(selectedRow.runId,0,Long.MAX_VALUE,ROUTE_SAMPLE_LIMIT,skip).first()
        }
        rows
    }
    val sources=comparison.filter{it.samples<=ROUTE_SAMPLE_LIMIT && it.runId!=selected}
    val others=key(store,sources){
        val rows by produceState<Map<Long,List<LocalTrackPoint>>>(emptyMap()){
            value=sources.associate{row->row.runId to store.trackWindow(row.runId,0,Long.MAX_VALUE,ROUTE_SAMPLE_LIMIT,0).first()}
        }
        rows
    }
    val recorded=remember(others,selected,track){if(track.isEmpty())others else others+(selected to track)}
    val groupLoaded=compareIndex!=null && others.size==sources.size
    val matches=key(recorded,selected,comparePage,groupLoaded){
        val rows by produceState<List<Long>?>(null){
            if(!oversized && track.isNotEmpty() && groupLoaded){
                value=withContext(Dispatchers.Default){
                    others.filterValues{similarRoute(track,it)}.keys.sortedDescending()
                }
            }
        }
        rows
    }
    ModalBottomSheet(onDismissRequest={open=false;confirm=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Private routes",style=MaterialTheme.typography.headlineSmall)
            if(index==null)Text("Loading saved routes…")
            else if(visible.isEmpty() && page==0)Text("Turn on Save GPS tracks in Settings → Training before a run to see your routes here.")
            else {
                Text("Route group ${page+1} · ${visible.size} saved",style=MaterialTheme.typography.titleMedium)
                if(selectedRow!=null)TextButton(onClick={selected=0L;confirm=false}){Text("All routes")}
                if(selectedRow==null){
                    Text("Personal heatmap · this group",style=MaterialTheme.typography.titleMedium)
                    val largeCount=visible.count{it.samples>ROUTE_SAMPLE_LIMIT}
                    if(largeCount>0)Text("Large recordings open in parts. The heatmap and comparisons include the ${visible.size-largeCount} complete routes in this group.")
                    TrackDrawing(recorded.values.toList(),coverage=true)
                    for(row in visible){
                        TextButton(onClick={selected=row.runId;confirm=false;error=""}){Text(routeDate(row.runId))}
                    }
                    Row{
                        TextButton(onClick={page--;selected=0L},enabled=page>0){Text("Newer group")}
                        TextButton(onClick={page++;selected=0L},enabled=index.size>visible.size){Text("Older group")}
                    }
                }else{
                    Text(routeDate(selected),style=MaterialTheme.typography.titleMedium)
                    Text("Compare with group ${comparePage+1} · ${sources.size} other complete routes")
                    Row{
                        TextButton(onClick={comparePage--},enabled=comparePage>0){Text("Compare newer")}
                        TextButton(onClick={comparePage++},enabled=compareIndex.orEmpty().size>ROUTE_PAGE_SIZE){Text("Compare older")}
                    }
                    if(oversized){
                        val last=(selectedRow.samples-1)/ROUTE_SAMPLE_LIMIT
                        Text("Recording part ${window+1} of ${last+1}. Browse up to 20,000 samples per part. You can follow a segment from this part. Whole-route comparison and GPX export require at most 20,000 samples.")
                        Row{
                            TextButton(onClick={window--;confirm=false},enabled=window>0){Text("Previous part")}
                            TextButton(onClick={window++;confirm=false},enabled=window<last){Text("Next part")}
                        }
                    }
                    TrackDrawing(listOf(track),coverage=false)
                    if(!oversized){
                        elevationGainMeters(track)?.let{Text("Estimated ascent · $it m")}
                        remember(track){flatEquivalentPace(track)}?.let{estimate->
                            Text("Estimated flat-ground pace · ${pace(estimate.ms,estimate.equivalentMeters)}")
                            Text("Based on ${"%.2f".format(estimate.measuredMeters/1000)} km with usable elevation.",
                                style=MaterialTheme.typography.bodySmall)
                        }
                        Text(when{
                            matches==null->"Checking this group’s routes…"
                            matches.isEmpty()->"No matching complete route in this group"
                            else->"Similar routes in this group · ${matches.size}"
                        })
                        for(id in matches.orEmpty()){
                            val run=history.firstOrNull{it.id==id} ?: continue
                            TextButton(onClick={page=comparePage;selected=id;confirm=false}){Text("${routeDate(id)} · ${duration(run.ms)}")}
                        }
                        StrideButton("Follow this route",{onFollow(selected,-1,-1);open=false},Modifier.fillMaxWidth(),enabled=track.isNotEmpty())
                    }
                    key(selected,skip){PrivateSegments(track,recorded,store,partialTrack=oversized){id,from,to->onFollow(id,from,to);open=false}}
                    if(idle){
                        if(!confirm)TextButton(onClick={confirm=true}){Text("Erase this GPS track")}
                        else {
                            Text("Erase the coordinates for this run? Your time and distance stay in History.")
                            Row{
                                TextButton(onClick={confirm=false}){Text("Keep track")}
                                TextButton(onClick={scope.launch{
                                    if(Tracker.live.value.id!=0L)return@launch
                                    try{store.eraseTrack(selected);selected=0L;confirm=false}
                                    catch(e:android.database.SQLException){error="Could not erase the track. Try again."}
                                }}){Text("Erase coordinates")}
                            }
                        }
                    }
                }
            }
            GpxCourseFiles(if(oversized)emptyList() else track){id->onFollow(id,-1,-1);open=false}
            OfflineMapFiles()
            if(error.isNotEmpty())Text(error,color=MaterialTheme.colorScheme.error)
            TextButton(onClick={open=false;confirm=false}){Text("Close routes")}
        }
    }
}

@Composable internal fun FollowedRoute(id:Long,from:Long,to:Long,store:Store,live:Live,onStop:()->Unit){
    if(id==0L)return
    val context=LocalContext.current.applicationContext
    val original:List<LocalTrackPoint>? = if(id<0L){
        val imported by produceState<List<LocalTrackPoint>?>(null,id){value=loadImportedCourse(context,id)}
        imported
    }else{
        val recorded by remember(store,id,from,to){store.trackWindow(id,if(from<0)0 else from,
            if(from<0)Long.MAX_VALUE else to,ROUTE_SAMPLE_LIMIT+1,0)}.collectAsState(initial=null)
        recorded
    }
    val track=remember(original,from,to){original?.takeIf{it.size<=ROUTE_SAMPLE_LIMIT}?.let{
        if(from>=0 && id<0)it.filter{p->p.activeMs in from..to} else it
    }}
    val current by Tracker.routeFix.collectAsState()
    var chase by remember(id,from,to,live.id){mutableStateOf(SegmentChase())}
    LaunchedEffect(current?.elapsedRealtimeNanos,live.status,track){
        if(from>=0 && !track.isNullOrEmpty()){
            val fix=current
            if(live.status=="Running" && fix!=null)
                chase=chase.advance(track,fix.latitude,fix.longitude,live.ms)
            else if(!chase.finished)chase=SegmentChase()
        }
    }
    StridePanel(Modifier.fillMaxWidth()){
        Text("Follow route",style=MaterialTheme.typography.titleMedium)
        when {
            (original?.size ?: 0)>ROUTE_SAMPLE_LIMIT -> Text("Open this recording in Routes and choose a segment to follow.")
            track==null -> Text("Loading route…")
            track.isEmpty() -> Text("This route is unavailable.")
            else -> {
                val position=current?.let{it.latitude to it.longitude}
                TrackDrawing(listOf(track),false,position)
                val away=remember(track,position){position?.let{routeDistanceMeters(track,it.first,it.second)}}
                Text(when{
                    live.id==0L -> "Start a run to see your position."
                    away==null -> "Waiting for a GPS fix"
                    away>60 -> "Off route · ${away.roundToInt()} m from the track"
                    else -> "On route"
                })
                if(from>=0 && track.size>=2){
                    Text("Reference segment · ${duration(track.last().activeMs-track.first().activeMs)}")
                    if(chase.startedAt>=0){
                        val currentMs=if(chase.finished)chase.lastAt else live.ms
                        Text((if(chase.finished)"Segment finished" else "Segment time")+" · "+duration((currentMs-chase.startedAt).coerceAtLeast(0)))
                        val reference=track[chase.index.coerceAtMost(track.lastIndex)].activeMs-track.first().activeMs
                        val diff=(chase.lastAt-chase.startedAt)-reference
                        Text("About ${kotlin.math.abs(diff)/1000} s "+if(diff<=0)"ahead of reference" else "behind reference")
                    }else Text("Approach the segment start to compare times.")
                }
            }
        }
        TextButton(onClick=onStop){Text("Stop following")}
    }
}
