package run.companion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class AuroraStop(val title:String, val illustration:String, val story:String, val alignment:Alignment)

private val auroraStops = listOf(
    AuroraStop("Riverbank", "River the otter at a sunlit trailhead",
        "River left a damp paw print on the map. Follow the current until you find the red bridge.", Alignment.CenterStart),
    AuroraStop("Red bridge", "Scout the fox crossing a red footbridge",
        "Scout is halfway across when the river catches the last orange light. Upstream, something green is stirring.", Alignment.Center),
    AuroraStop("Aurora lookout", "The field duck beneath the northern lights",
        "The duck unfolds the map. The green line across the sky follows the same bend as the river.", Alignment.CenterEnd)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AuroraPostcard(history:List<Workout>, departure:AuroraDeparture?, canStart:Boolean,
                           onStart:(AuroraDeparture)->Unit, startError:String) {
    val minutes = departure?.minutesPerStop ?: remember(history){auroraMinutesPerStop(history, System.currentTimeMillis())}
    val active = remember(history, departure){departure?.let{auroraActiveMillis(history, it, System.currentTimeMillis())} ?: 0L}
    val stopMillis = minutes * 60_000L
    val earned = (active / stopMillis).toInt()
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    val mutedInk = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    val painting = painterResource(R.drawable.river_to_aurora)
    val colors = MaterialTheme.colorScheme

    StridePanel(Modifier.fillMaxWidth()) {
        Text("River to the Aurora", Modifier.semantics{heading()}, style=MaterialTheme.typography.titleLarge, fontWeight=FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(when {
            departure == null -> "Unfold a three-part trail postcard."
            earned == auroraStops.size -> "Postcard complete"
            else -> "$earned of ${auroraStops.size} scenes unfolded"
        }, style=MaterialTheme.typography.bodyMedium, color=colors.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHighest)) {
            auroraStops.forEachIndexed { index, stop ->
                val open = index < earned
                val teaser = departure == null && index == 0
                Column(Modifier.weight(1f).then(if(open) Modifier.clickable(role=Role.Button, onClickLabel="Open scene") { selected=index } else Modifier)) {
                    Image(painting, null, Modifier.fillMaxWidth().aspectRatio(1f).alpha(if(open || teaser) 1f else .27f),
                        contentScale=ContentScale.Crop, alignment=stop.alignment, colorFilter=if(open || teaser) null else mutedInk)
                    Text(stop.title, Modifier.padding(6.dp), style=MaterialTheme.typography.labelMedium,
                        color=colors.onSurface)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when {
            departure == null -> {
                Text("Reveal a scene every $minutes active minutes. Saved runs of one minute or longer count.",
                    style=MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                StrideButton("Start expedition", {
                    onStart(AuroraDeparture(System.currentTimeMillis(), minutes))
                }, Modifier.fillMaxWidth(), enabled=canStart)
                if(startError.isNotEmpty()) Text(startError, color=colors.error)
            }
            earned < auroraStops.size -> {
                LinearProgressIndicator(progress={ (active % stopMillis).toFloat() / stopMillis }, modifier=Modifier.fillMaxWidth())
                val remaining = ((earned + 1) * stopMillis - active + 59_999) / 60_000
                Spacer(Modifier.height(8.dp))
                Text("$remaining active ${if(remaining==1L) "minute" else "minutes"} to ${auroraStops[earned].title}. Progress adds up across saved runs.",
                    style=MaterialTheme.typography.bodyMedium)
            }
            else -> Text("Tap a scene to read its field note.", style=MaterialTheme.typography.bodyMedium)
        }
    }
    if(selected in 0 until earned) {
        val stop=auroraStops[selected]
        ModalBottomSheet(onDismissRequest={selected=-1}, sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,bottom=20.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(stop.title, Modifier.semantics{heading()}, style=MaterialTheme.typography.headlineSmall)
                Image(painting, stop.illustration, Modifier.align(Alignment.CenterHorizontally).widthIn(max=440.dp)
                    .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                    contentScale=ContentScale.Crop, alignment=stop.alignment)
                Text(stop.story, style=MaterialTheme.typography.bodyLarge)
                StrideButton("Fold postcard", {selected=-1}, Modifier.fillMaxWidth())
            }
        }
    }
}
