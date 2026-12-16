package run.companion

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun TranscriptEntry.label():String = when(role) {
    "runner" -> "You"
    "coach" -> RD_PROFILE
    "event" -> "Voice event"
    else -> "Marker"
}

internal fun TranscriptEntry.transcriptHeading():String =
    listOfNotNull(duration(atMs), label(), "Bookmark".takeIf { marked }).joinToString(" · ")

@Composable internal fun RunDeliveryStatus(store:Store,runId:Long){
    val context=LocalContext.current
    val url=context.getSharedPreferences("connection",0).getString("url","").orEmpty()
    val enabled=TranscriptDelivery.enabled(context,url)
    val target=TranscriptDelivery.destination(url)
    if(!enabled || target==null){
        Text("Desktop transcript sync is off.",style=MaterialTheme.typography.bodyMedium)
        return
    }
    val counts by remember(store,target,runId){store.runDeliveryCounts(target,runId)}
        .collectAsState(initial=null)
    val stage=counts ?: return
    Text(when{
        stage.total==0 -> "Waiting for the first transcript entry."
        stage.received==stage.total -> "Desktop received all ${stage.total} entries for this run."
        else -> "Desktop received ${stage.received} of ${stage.total} entries for this run."
    },style=MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun TranscriptReview(store:Store,runId:Long,onBack:()->Unit) {
    val rows by remember(store,runId){store.transcript(runId)}.collectAsState(emptyList())
    val bookmarks = remember(rows){rows.indices.filter { rows[it].marked }}
    val date = remember(runId){DateFormat.getDateTimeInstance().format(Date(runId))}
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selectedMark by rememberSaveable{mutableIntStateOf(-1)}
    var exportStatus by remember{mutableStateOf("")}
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri:Uri? ->
        if(uri!=null)scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val entries = store.transcript(runId).first()
                    val output = context.contentResolver.openOutputStream(uri,"wt") ?: throw IOException()
                    output.bufferedWriter().use { writer ->
                        writer.appendLine("$RD_PROFILE · $date")
                        for(entry in entries) {
                            writer.appendLine()
                            writer.appendLine(entry.transcriptHeading())
                            writer.appendLine(entry.text)
                        }
                    }
                }
                exportStatus="Transcript exported."
            } catch (_:IOException) {
                exportStatus="Could not save the file. Choose another location and try again."
            } catch (_:SecurityException) {
                exportStatus="Stride could not write to that location."
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal=20.dp)) {
        TextButton(onClick=onBack){Text("Back to history")}
        Text("Run transcript",style=MaterialTheme.typography.headlineLarge)
        Text(date,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        RunDeliveryStatus(store,runId)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            if(bookmarks.isNotEmpty())TextButton(onClick={
                selectedMark=(selectedMark+1)%bookmarks.size
                val index=bookmarks[selectedMark]
                val precedingTurn=(index-1 downTo 0).firstOrNull { rows[it].role=="runner" || rows[it].role=="coach" }
                scope.launch { list.scrollToItem(precedingTurn ?: index) }
            }) {
                Text(if(selectedMark in bookmarks.indices)"Bookmark ${selectedMark+1} of ${bookmarks.size}" else "Bookmarks (${bookmarks.size})")
            }
            TextButton(enabled=rows.isNotEmpty(),onClick={export.launch("Stride-transcript-$runId.txt")}){Text("Export text")}
        }
        if(exportStatus.isNotEmpty())Text(exportStatus,style=MaterialTheme.typography.labelLarge)
        LazyColumn(state=list,modifier=Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(rows,key={"${it.itemId}/${it.role}"}) { entry ->
                val colors=MaterialTheme.colorScheme
                val fill=when{entry.marked->colors.primaryContainer;entry.role=="runner"->colors.secondaryContainer;else->colors.surface}
                val ink=when{entry.marked->colors.onPrimaryContainer;entry.role=="runner"->colors.onSecondaryContainer;else->colors.onSurface}
                Column(Modifier.fillMaxWidth().background(fill,RoundedCornerShape(16.dp)).padding(16.dp)) {
                    Text(entry.transcriptHeading(),style=MaterialTheme.typography.labelLarge,color=ink)
                    Spacer(Modifier.height(4.dp))
                    Text(entry.text,color=ink,style=MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}
