package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun RunDisplaySettings(store: Store, rows: List<Setting>, profile: String) {
    val saved = remember(rows, profile) { rows.runDisplay(profile) }
    val name = rows.persona(profile).name
    val scope = rememberCoroutineScope()
    var editing by remember(profile, saved) { mutableStateOf(false) }
    var busy by remember(profile) { mutableStateOf(false) }
    var notice by remember(profile) { mutableStateOf("") }
    fun applyDisplay(next: RunDisplay) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                notice = if (store.saveRunDisplay(profile, saved, next)) {
                    editing = false
                    "Run screen saved for $name."
                } else "Screen or companion changed. Review the current layout."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "Could not save the screen. Try again." }
            finally { busy = false }
        }
    }
    StridePanel(Modifier.fillMaxWidth()) {
        Text("Live run screen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("For $name only", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        if (editing) {
            DisplayEditor(saved, busy, { editing = false }, ::applyDisplay)
        } else {
            Text(saved.summary(), style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = { editing = true; notice = "" }) { Text("Edit screen") }
                if (saved != RunDisplay()) TextButton(enabled = !busy, onClick = { applyDisplay(RunDisplay()) }) { Text("Reset") }
            }
        }
        if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable private fun DisplayEditor(initial: RunDisplay, busy: Boolean, cancel: () -> Unit, save: (RunDisplay) -> Unit) {
    var layout by remember(initial) { mutableStateOf(initial.layout) }
    var menu by remember { mutableIntStateOf(-1) }
    var meters by remember(initial) { mutableStateOf(initial.meters?.toString().orEmpty()) }
    var seconds by remember(initial) { mutableStateOf(initial.seconds?.toString().orEmpty()) }
    val distance = layout.any { it.needsMeters }
    val time = layout.any { it.needsSeconds }
    Text("Pick a metric to replace it. Pick one already shown to swap positions.",
        style = MaterialTheme.typography.bodyMedium)
    for ((index, metric) in layout.withIndex()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (index == 0) "Large" else "Slot ${index+1}",
                Modifier.width(60.dp), style = MaterialTheme.typography.labelLarge)
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { menu = index }, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                    Text(metric.label + "  ▾")
                }
                DropdownMenu(expanded = menu == index, onDismissRequest = { menu = -1 }) {
                    RunField.entries.forEach { choice ->
                        DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                            layout = layout.map { when (it) { metric -> choice; choice -> metric; else -> it } }
                            menu = -1
                        })
                    }
                    if (layout.size > 1) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Remove slot") }, onClick = { layout = layout - metric; menu = -1 })
                    }
                }
            }
        }
    }
    if (layout.size < 4) {
        TextButton(enabled = !busy, onClick = { layout = layout + RunField.entries.first { it !in layout } }) {
            Text("Add a metric")
        }
    }
    if (distance) DisplayTarget("Target in meters", meters, 1..1_000_000, "5000 for a 5K") { meters = it }
    if (time) DisplayTarget("Active seconds", seconds, 1..604800, "1800 for 30 min · Pauses excluded") { seconds = it }
    val valid = (!distance || meters.toIntOrNull() in 1..1_000_000) && (!time || seconds.toIntOrNull() in 1..604800)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = valid && !busy, onClick = {
            save(RunDisplay(layout, meters.toIntOrNull().takeIf { distance }, seconds.toIntOrNull().takeIf { time }))
        }) { Text("Save screen") }
        TextButton(enabled = !busy, onClick = cancel) { Text("Cancel") }
    }
}

@Composable private fun DisplayTarget(label: String, text: String, range: IntRange, hint: String, update: (String) -> Unit) {
    val invalid = text.isNotEmpty() && text.toIntOrNull() !in range
    OutlinedTextField(value = text, onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) update(it) },
        label = { Text(label) }, singleLine = true, isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        supportingText = { Text(if (invalid) "Use ${range.first}–${range.last}." else hint) },
        modifier = Modifier.fillMaxWidth())
}
