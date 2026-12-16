package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun WorkoutJournal(run:Workout, history:List<Workout>, store:Store) {
    val saved by remember(store,run.id) {
        store.runJournal(run.id).map { it ?: WorkoutJournalEntry(run.id) }
    }.collectAsState(initial=null)
    val labels by remember(store) { store.journalLabels() }.collectAsState(emptyList())
    val entry = saved ?: return
    var editing by rememberSaveable(run.id) { mutableStateOf(false) }
    var showAll by rememberSaveable(run.id) { mutableStateOf(false) }
    val previous = remember(history,labels,entry.loopName,run.id) {
        priorNamedLoopRuns(run,entry.loopName,history,labels)
    }
    StridePanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Run journal",Modifier.semantics { heading() },style=MaterialTheme.typography.titleLarge)
            if (entry.title.isNotEmpty()) Text(entry.title,style=MaterialTheme.typography.titleMedium)
            if (entry.tag.isNotEmpty()) Text(entry.tag,style=MaterialTheme.typography.labelLarge)
            if (entry.note.isNotEmpty()) Text(entry.note)
            if (entry.shoe.isNotEmpty()) Text("Shoes · ${entry.shoe}")
            sessionLoad(run.ms,entry.exertion)?.let { load ->
                Text("Training load · %.1f units".format(load),style=MaterialTheme.typography.titleMedium)
                Text("%.2f active min × %d/10 perceived exertion".format(run.ms/60_000.0,entry.exertion),
                    style=MaterialTheme.typography.bodySmall)
            }
            if (entry.loopName.isNotEmpty()) {
                Text("Named loop · ${entry.loopName}",style=MaterialTheme.typography.titleMedium)
                if (previous.isEmpty()) Text("First finished run with this loop name.",style=MaterialTheme.typography.bodySmall)
                else {
                    Text("This run · ${loopMetrics(run)}")
                    val dates = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
                    for (prior in if (showAll) previous else previous.take(3)) {
                        Text("${dates.format(Date(prior.id))} · ${loopMetrics(prior)}",style=MaterialTheme.typography.bodySmall)
                    }
                    if (previous.size>3) TextButton(onClick={showAll=!showAll}) {
                        Text(if (showAll) "Show fewer runs" else "Show all ${previous.size} previous runs")
                    }
                }
            }
            TextButton(onClick={editing=true}) {
                Text(if (entry==WorkoutJournalEntry(run.id)) "Add journal entry" else "Edit journal")
            }
            JournalPhotos(run.id,store)
        }
    }
    if (editing) JournalEditor(entry,store) { editing=false }
}

private fun loopMetrics(run:Workout) = "%.2f km · %s active · %s".format(run.meters/1000,duration(run.ms),pace(run.ms,run.meters))

@Composable
private fun JournalEditor(entry:WorkoutJournalEntry, store:Store, close:()->Unit) {
    // Freeze the original draft so a second editor cannot silently replace its changes.
    val baseNote = rememberSaveable { entry.note }
    val baseShoe = rememberSaveable { entry.shoe }
    val baseLoop = rememberSaveable { entry.loopName }
    val baseExertion = rememberSaveable { entry.exertion ?: 0 }.takeIf { it != 0 }
    val baseTitle=rememberSaveable { entry.title }
    val baseTag=rememberSaveable { entry.tag }
    val original = WorkoutJournalEntry(entry.runId,baseNote,baseShoe,baseLoop,baseExertion,baseTitle,baseTag)
    var title by rememberSaveable { mutableStateOf(baseTitle) }
    var tag by rememberSaveable { mutableStateOf(baseTag) }
    var note by rememberSaveable { mutableStateOf(baseNote) }
    var shoe by rememberSaveable { mutableStateOf(baseShoe) }
    var loop by rememberSaveable { mutableStateOf(baseLoop) }
    var effort by rememberSaveable { mutableStateOf(baseExertion?.toString().orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val exertion = effort.toIntOrNull()
    val valid = effort.isEmpty() || (exertion != null && exertion in 1..10)
    AlertDialog(
        onDismissRequest={if (!saving) close()},
        title={Text("Run journal")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title,{if(it.length<=100)title=it},Modifier.fillMaxWidth(),label={Text("Activity title")},singleLine=true)
                TagPicker(tag) { tag=it }
                OutlinedTextField(note,{ if (it.length<=JOURNAL_NOTE_LIMIT) note=it },
                    Modifier.fillMaxWidth(),label={Text("Notes")},maxLines=4)
                OutlinedTextField(shoe,{ if (it.length<=RUN_LABEL_LIMIT) shoe=it },
                    Modifier.fillMaxWidth(),label={Text("Shoe pair")},singleLine=true)
                OutlinedTextField(loop,{ if (it.length<=RUN_LABEL_LIMIT) loop=it },
                    Modifier.fillMaxWidth(),label={Text("Loop name")},singleLine=true,
                    supportingText={Text("Use the same name to compare runs.")})
                OutlinedTextField(effort,{ if (it.length<=2 && it.all(Char::isDigit)) effort=it },
                    Modifier.fillMaxWidth(),label={Text("Perceived exertion")},singleLine=true,isError=!valid,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                    supportingText={Text("1 = very easy · 10 = maximum effort")})
                if (message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={TextButton(enabled=valid && !saving,onClick={
            saving=true
            scope.launch {
                try {
                    val edited = original.copy(note=note,shoe=shoe,loopName=loop,exertion=exertion,title=title,tag=tag)
                    if (store.saveJournal(original,edited)) close()
                    else message="This entry changed. Close the editor and reopen it before saving."
                } catch (e:android.database.SQLException) {
                    message="Could not save the journal. Try again."
                } finally { saving=false }
            }
        }) { Text("Save journal") }},
        dismissButton={TextButton(enabled=!saving,onClick=close) { Text("Cancel") }}
    )
}

@Composable
internal fun GearSummary(history:List<Workout>, store:Store) {
    val labels by remember(store) { store.journalLabels() }.collectAsState(emptyList())
    if (history.none { it.status=="Finished" }) return
    val totals = remember(history,labels) { shoeMileage(history,labels) }
    StridePanel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("Shoe mileage",Modifier.semantics { heading() },style=MaterialTheme.typography.titleLarge)
            if (totals.isEmpty()) Text("Add a shoe pair to a run journal to track its distance.",style=MaterialTheme.typography.bodySmall)
            for (item in totals) {
                Text(item.shoe,style=MaterialTheme.typography.titleMedium)
                Text("%.2f km · %d %s".format(item.meters/1000,item.runs,if(item.runs==1) "run" else "runs"))
            }
        }
    }
}
