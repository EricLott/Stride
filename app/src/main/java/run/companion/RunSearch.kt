package run.companion

import android.app.DatePickerDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class FoundRun(val run:Workout,val title:String,val day:LocalDate)

internal fun searchRuns(history:List<Workout>,journals:List<WorkoutJournalEntry>,text:String,tag:String,
                        from:LocalDate?,through:LocalDate?,zone:ZoneId):List<FoundRun> {
    val byRun=journals.associateBy { it.runId }
    val terms=text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    return history.asSequence().filter { it.status=="Finished" }.distinctBy { it.id }.mapNotNull { run->
        val day=Instant.ofEpochMilli(run.id).atZone(zone).toLocalDate()
        val journal=byRun[run.id]
        if(from!=null && day<from || through!=null && day>through || tag.isNotEmpty() && journal?.tag!=tag)
            return@mapNotNull null
        if(terms.isNotEmpty()) {
            val words=listOfNotNull(day.toString(),journal?.title,journal?.tag,journal?.note,journal?.shoe,journal?.loopName,
                if(run.manual) "manual" else null).joinToString(" ").lowercase(Locale.ROOT)
            if(terms.any { it !in words })return@mapNotNull null
        }
        FoundRun(run,journal?.title.orEmpty(),day)
    }.sortedByDescending { it.run.id }.toList()
}

@Composable
internal fun TagPicker(tag:String,onChange:(String)->Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        journalTags.forEach { value->
            FilterChip(selected=tag==value,onClick={onChange(if(tag==value) "" else value)},label={Text(value)})
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RunSearch(history:List<Workout>,store:Store,onOpen:(Long)->Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick={open=true}) { Text("Search activities") }
    if(!open)return
    val context=LocalContext.current
    val zone=remember { ZoneId.systemDefault() }
    val dates=remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM) }
    val journals by remember(store) { store.searchJournal() }.collectAsState(initial=null)
    var text by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var fromDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var throughDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val from=fromDay?.let(LocalDate::ofEpochDay)
    val through=throughDay?.let(LocalDate::ofEpochDay)
    val reversed=from!=null && through!=null && from>through
    val results by produceState<List<FoundRun>?>(null,history,journals,text,tag,from,through,zone) {
        val rows=journals ?: return@produceState
        value=withContext(Dispatchers.Default) { searchRuns(history,rows,text,tag,from,through,zone) }
    }
    fun choose(value:LocalDate?,update:(Long)->Unit) {
        val date=value ?: LocalDate.now(zone)
        DatePickerDialog(context,{_,year,month,day->update(LocalDate.of(year,month+1,day).toEpochDay())},
            date.year,date.monthValue-1,date.dayOfMonth).show()
    }
    ModalBottomSheet(onDismissRequest={open=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp).navigationBarsPadding().imePadding(),
            verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("Search activities",style=MaterialTheme.typography.titleLarge)
            OutlinedTextField(text,{text=it.take(160)},Modifier.fillMaxWidth(),singleLine=true,label={Text("Title, notes, shoes, or loop")})
            TagPicker(tag) { tag=it }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                TextButton(onClick={choose(from) { fromDay=it }}) { Text(from?.let { "From ${dates.format(it)}" } ?: "From date") }
                TextButton(onClick={choose(through) { throughDay=it }}) { Text(through?.let { "Through ${dates.format(it)}" } ?: "Through date") }
                if(from!=null || through!=null) TextButton(onClick={fromDay=null;throughDay=null}) { Text("Clear dates") }
            }
            val found=results
            when {
                reversed->Text("Choose an end date on or after the start date.",color=MaterialTheme.colorScheme.error)
                found==null->Text("Loading activities…")
                found.isEmpty()->Text("No finished activities match.")
                else->LazyColumn(Modifier.fillMaxWidth().heightIn(max=400.dp)) {
                    items(found,key={it.run.id}) { item->
                        TextButton(onClick={open=false;onOpen(item.run.id)},modifier=Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(item.title.ifEmpty { dates.format(item.day) },style=MaterialTheme.typography.titleMedium)
                                Text(listOfNotNull(dates.format(item.day).takeIf { item.title.isNotEmpty() },
                                    "%.2f km".format(item.run.meters/1000),duration(item.run.ms)).joinToString(" · "))
                            }
                        }
                    }
                }
            }
            TextButton(onClick={open=false}) { Text("Close") }
        }
    }
}
