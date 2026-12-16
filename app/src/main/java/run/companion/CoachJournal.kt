package run.companion

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.database.SQLException
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlinx.coroutines.launch

private val journalDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private val journalTime = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private fun Long.journalMoment() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault())

@Composable
internal fun CoachJournal(
    store: Store,
    profile: String,
    goals: List<CoachGoal>,
    meals: List<Meal>,
    memories: List<CoachMemory>,
    onChanged: () -> Unit,
    displayName: String = profile
) {
    var section by rememberSaveable { mutableStateOf("Goals") }
    val context = LocalContext.current
    LaunchedEffect(section) { RdTelemetry.event(context,"screen","journal_"+section.lowercase()) }
    StridePanel(Modifier.fillMaxWidth()) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tab in listOf("Goals", "Meals", "Memory")) {
                FilterChip(selected = section == tab, onClick = { section = tab }, label = { Text(tab) })
            }
        }
        key(profile, section) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (section) {
                    "Goals" -> GoalJournal(store, goals, onChanged)
                    "Meals" -> MealJournal(store, meals, onChanged)
                    "Memory" -> MemoryJournal(store, profile, displayName, memories.filter { it.profile == profile }, onChanged)
                }
            }
        }
    }
}

@Composable
private fun JournalHeader(title: String, action: String, add: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = add) { Text(action) }
    }
}

@Composable
private fun JournalDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun GoalJournal(store: Store, goals: List<CoachGoal>, onChanged: () -> Unit) {
    var editing by remember { mutableStateOf<CoachGoal?>(null) }
    var checking by remember { mutableStateOf<CoachGoal?>(null) }
    var history by remember { mutableStateOf<CoachGoal?>(null) }
    var count by rememberSaveable { mutableIntStateOf(3) }
    JournalHeader("Next steps", "Add goal") { editing = CoachGoal("", "", "") }
    if (goals.isEmpty()) JournalDetail("Choose a goal and one action you can take today.")
    for (goal in goals.take(count)) {
        Text(goal.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Text(goal.nextStep, Modifier.fillMaxWidth().padding(14.dp), style = MaterialTheme.typography.bodyLarge)
        }
        JournalDetail("${goal.done} done · ${goal.skipped} skipped")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton(onClick = { checking = goal }) { Text("Check in") }
            TextButton(onClick = { editing = goal }) { Text("Edit") }
            if (goal.done + goal.skipped > 0) TextButton(onClick = { history = goal }) { Text("History") }
        }
        if (goal != goals.last()) HorizontalDivider()
    }
    if (goals.size > count) TextButton(onClick = { count += 5 }) { Text("More goals") }
    editing?.let { draft ->
        val adding = draft.id.isEmpty()
        var title by remember { mutableStateOf(draft.title) }
        var step by remember { mutableStateOf(draft.nextStep) }
        val id = remember { UUID.randomUUID().toString() }
        JournalDialog(
            title = if (adding) "Add goal" else "Edit goal",
            ready = title.isNotBlank() && step.isNotBlank(),
            close = { editing = null }, onChanged = onChanged,
            save = {
                if (adding) store.addGoal(CoachGoal(id, title, step))
                else store.editGoal(draft, draft.copy(title = title, nextStep = step))
            },
            remove = if (adding) null else suspend { store.deleteGoal(draft.id) },
            removal = "Delete this goal and its check-in history?"
        ) {
            JournalField("Goal", title, 160) { title = it }
            JournalField("Next action", step, 300) { step = it }
        }
    }
    checking?.let { goal ->
        var completed by remember { mutableStateOf<Boolean?>(null) }
        var step by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        val id = remember { UUID.randomUUID().toString() }
        JournalDialog(
            title = "Check in", ready = completed != null && step.isNotBlank(),
            close = { checking = null }, onChanged = onChanged,
            save = { store.checkIn(GoalCheckIn(id, goal.id, completed == true, step, note), goal) }
        ) {
            Text(goal.nextStep, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilterChip(completed == true, { completed = true }, label = { Text("Done") })
                FilterChip(completed == false, { completed = false }, label = { Text("Skipped") })
            }
            JournalField("What helped or got in the way?", note, 300) { note = it }
            JournalField("Next action", step, 300) { step = it }
            TextButton(onClick = { step = goal.nextStep }) { Text("Repeat this action") }
        }
    }
    history?.let { goal ->
        val records by remember(store, goal.id) { store.checkIns(goal.id) }.collectAsState(emptyList())
        AlertDialog(
            onDismissRequest = { history = null }, title = { Text(goal.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (row in records) {
                        JournalDetail(row.atMs.journalMoment().format(journalDate) + if (row.completed) " · Done" else " · Skipped")
                        Text(row.priorStep, fontWeight = FontWeight.Bold)
                        if (row.note.isNotBlank()) Text(row.note)
                        JournalDetail("Next · ${row.nextStep}")
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = { TextButton(onClick = { history = null }) { Text("Close") } }
        )
    }
}

@Composable
private fun MealJournal(store: Store, meals: List<Meal>, onChanged: () -> Unit) {
    val context = LocalContext.current
    val today = LocalDate.now()
    var selected by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    var editing by remember { mutableStateOf<Meal?>(null) }
    val date = LocalDate.ofEpochDay(selected)
    val day = remember(meals, date) { meals.filter { it.atMs.journalMoment().toLocalDate() == date } }
    JournalHeader("Meal diary", "Add meal") {
        val time = java.time.ZonedDateTime.now().with(date)
        editing = Meal("", time.toInstant().toEpochMilli(), "")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { selected-- }) { Text("Prev") }
        TextButton(onClick = { chooseMealDate(context, date) { selected = it.toEpochDay() } }) {
            Text(if (date == today) "Today" else date.format(journalDate))
        }
        TextButton(onClick = { selected++ }, enabled = date < today) { Text("Next") }
    }
    if (day.isEmpty()) JournalDetail("No meals logged for this day.")
    else {
        val energy = day.mapNotNull { it.kcal }
        val protein = day.mapNotNull { it.proteinGrams }
        if (energy.isNotEmpty() || protein.isNotEmpty()) {
            Text("Recorded estimates", style = MaterialTheme.typography.titleMedium)
            if (energy.isNotEmpty()) JournalDetail("${energy.sum()} kcal · ${energy.size} of ${day.size} meals")
            if (protein.isNotEmpty()) JournalDetail("${protein.sum()} g protein · ${protein.size} of ${day.size} meals")
        }
        for (meal in day) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(meal.food, fontWeight = FontWeight.Bold)
                    JournalDetail(listOfNotNull(
                        meal.atMs.journalMoment().format(journalTime), meal.portion.ifBlank { null },
                        meal.kcal?.let { "$it kcal" }, meal.proteinGrams?.let { "$it g protein" }
                    ).joinToString(" · "))
                }
                TextButton(onClick = { editing = meal }) { Text("Edit") }
            }
        }
    }
    editing?.let { draft ->
        val adding = draft.id.isEmpty()
        val id = remember { UUID.randomUUID().toString() }
        var at by remember { mutableStateOf(draft.atMs.journalMoment()) }
        var food by remember { mutableStateOf(draft.food) }
        var portion by remember { mutableStateOf(draft.portion) }
        var calories by remember { mutableStateOf(draft.kcal?.toString().orEmpty()) }
        var protein by remember { mutableStateOf(draft.proteinGrams?.toString().orEmpty()) }
        val validEnergy = calories.isBlank() || calories.toIntOrNull()?.let { it in 0..20000 } == true
        val validProtein = protein.isBlank() || protein.toIntOrNull()?.let { it in 0..1000 } == true
        val future = at.toInstant().isAfter(Instant.now())
        JournalDialog(
            title = if (adding) "Add meal" else "Edit meal",
            ready = food.isNotBlank() && validEnergy && validProtein && !future,
            close = { editing = null }, onChanged = onChanged,
            save = {
                val row = Meal(if (adding) id else draft.id, at.toInstant().toEpochMilli(),
                    food, portion, calories.toIntOrNull(), protein.toIntOrNull())
                val saved = if (adding) store.addMeal(row) else store.editMeal(draft, row)
                if (saved) selected = at.toLocalDate().toEpochDay()
                saved
            },
            remove = if (adding) null else suspend { store.deleteMeal(draft.id) },
            removal = "Delete this meal?"
        ) {
            JournalField("Food or drink", food, 160) { food = it }
            JournalField("Portion (optional)", portion, 80) { portion = it }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { chooseMealDate(context, at.toLocalDate()) { at = at.with(it) } }) { Text(at.format(journalDate)) }
                TextButton(onClick = {
                    TimePickerDialog(context, { _, hour, minute ->
                        at = at.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
                    }, at.hour, at.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
                }) { Text(at.format(journalTime)) }
            }
            if (future) JournalDetail("Choose a time in the past.")
            JournalDetail("Optional estimates for this portion")
            NumericField("Calories (kcal)", calories, { calories = it }, whole = true)
            NumericField("Protein (g)", protein, { protein = it }, whole = true)
            if (!validEnergy || !validProtein) JournalDetail("Use whole numbers up to 20,000 kcal and 1,000 g of protein.")
        }
    }
}

private fun chooseMealDate(context: android.content.Context, date: LocalDate, choose: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, year, month, day -> choose(LocalDate.of(year, month + 1, day)) },
        date.year, date.monthValue - 1, date.dayOfMonth).apply {
        datePicker.maxDate = System.currentTimeMillis()
        datePicker.minDate = 1L
    }.show()
}

@Composable
private fun MemoryJournal(store: Store, profile: String, name: String, memories: List<CoachMemory>, onChanged: () -> Unit) {
    var editing by remember { mutableStateOf<CoachMemory?>(null) }
    var count by rememberSaveable { mutableIntStateOf(5) }
    JournalHeader("Notes for $name", "Add note") { editing = CoachMemory("", profile, "") }
    if (memories.isEmpty()) JournalDetail("Save what helps you follow through, such as a preferred training time.")
    for (memory in memories.take(count)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(memory.text)
                JournalDetail(memory.atMs.journalMoment().format(journalDate))
            }
            TextButton(onClick = { editing = memory }) { Text("Edit") }
        }
        HorizontalDivider()
    }
    if (memories.size > count) TextButton(onClick = { count += 5 }) { Text("More notes") }
    editing?.let { draft ->
        val adding = draft.id.isEmpty()
        var note by remember { mutableStateOf(draft.text) }
        val id = remember { UUID.randomUUID().toString() }
        JournalDialog(
            title = "Memory for $name", ready = note.isNotBlank(),
            close = { editing = null }, onChanged = onChanged,
            save = {
                if (adding) store.addMemory(CoachMemory(id, profile, note))
                else store.editMemory(draft, draft.copy(text = note))
            },
            remove = if (adding) null else suspend { store.deleteMemory(profile, draft.id) },
            removal = "Forget this note for $name?", deleteLabel = "Forget"
        ) {
            JournalField("What should $name remember?", note, 300) { note = it }
        }
    }
}

@Composable
private fun JournalField(label: String, value: String, limit: Int, edit: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { if (it.length <= limit) edit(it.replace('\n', ' ')) },
        label = { Text(label) }, modifier = Modifier.fillMaxWidth(), maxLines = 4
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalDialog(
    title: String,
    ready: Boolean,
    close: () -> Unit,
    onChanged: () -> Unit,
    save: suspend () -> Boolean,
    remove: (suspend () -> Boolean)? = null,
    removal: String = "",
    deleteLabel: String = "Delete",
    fields: @Composable ColumnScope.() -> Unit
) {
    var confirming by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = { if (!saving) close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal=20.dp).padding(bottom=16.dp)) {
            Text(if (confirming) removal else title, style=MaterialTheme.typography.headlineSmall)
            Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(vertical=12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!confirming) {
                    fields()
                    if (remove != null) TextButton(onClick = { confirming = true; error = "" }, enabled = !saving) {
                        Text(deleteLabel, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(enabled = !saving, onClick = { if (confirming) confirming = false else close() }) {
                Text(if (confirming) "Back" else "Cancel")
            }
            StrideButton(if (confirming) deleteLabel else "Save",modifier=Modifier.weight(1f),
                enabled = !saving && (ready || confirming), onClick = {
                if (saving) return@StrideButton
                saving = true
                val action = if (confirming && remove != null) remove else save
                scope.launch {
                    try {
                        if (action()) {
                            onChanged()
                            close()
                        } else error = "This entry changed. Close and reopen it to see the latest version."
                    } catch (_: SQLException) {
                        error = "Could not save. Check phone storage and try again."
                    } catch (_: IllegalArgumentException) {
                        error = "Check the text, date and quantities."
                    } finally { saving = false }
                }
            })
            }
        }
    }
}
