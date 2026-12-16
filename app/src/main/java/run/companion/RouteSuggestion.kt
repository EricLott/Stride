package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

/** Prefer completed routes that fitted the requested time. Break ties in favor of older outings. */
internal fun suggestedRoutes(history:List<Workout>, minutes:Int):List<Workout>{
    if(minutes !in 1..600)return emptyList()
    val budget=minutes*60_000L
    return history.filter{it.status=="Finished" && !it.manual && it.ms>=60_000 && it.meters.isFinite() && it.meters>0}
        .distinctBy{it.id}.sortedWith(compareBy<Workout>{it.ms>budget}.thenBy{abs(it.ms-budget)}.thenBy{it.id})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RouteSuggestion(store:Store,onFollow:(Long)->Unit){
    var open by rememberSaveable{mutableStateOf(false)}
    OutlinedButton(onClick={open=true}){Text("Suggest a route")}
    if(!open)return
    val rows by remember(store){store.recentRouteWorkouts()}.collectAsState(initial=null)
    var minutes by rememberSaveable{mutableIntStateOf(30)}
    var index by rememberSaveable{mutableIntStateOf(0)}
    val ranked=remember(rows,minutes){suggestedRoutes(rows.orEmpty(),minutes)}
    ModalBottomSheet(onDismissRequest={open=false}){
        Column(Modifier.fillMaxWidth().padding(start=20.dp,end=20.dp,bottom=20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Time for a run?",style=MaterialTheme.typography.headlineSmall)
            Text("Pick a time budget. Stride looks through your last 100 saved routes for a fit.")
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(option in listOf(15,30,45,60)){
                    FilterChip(selected=minutes==option,onClick={minutes=option;index=0},label={Text("$option min")})
                }
            }
            if(rows==null)Text("Loading routes…")
            else if(ranked.isEmpty())Text("Record a run with Save GPS tracks enabled to get a route suggestion.")
            else{
                val run=ranked[index.coerceIn(ranked.indices)]
                Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(run.id)),style=MaterialTheme.typography.titleMedium)
                Text("Last time · ${duration(run.ms)} active · ${"%.2f".format(run.meters/1000)} km")
                if(run.ms>minutes*60_000L)Text("This outing took longer than your time budget.")
                StrideButton("Use this route",{open=false;onFollow(run.id)},Modifier.fillMaxWidth())
                if(ranked.size>1)TextButton(onClick={index=(index+1)%ranked.size}){Text("Try another route")}
            }
            TextButton(onClick={open=false}){Text("Close suggestions")}
        }
    }
}
