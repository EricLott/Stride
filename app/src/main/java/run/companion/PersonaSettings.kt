package run.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable internal fun PersonaSettings(store: Store, rows: List<Setting>, profile: String, onSelect: (String) -> Unit) {
    val selected = rows.persona(profile)
    val custom = rows.customPersonas()
    var creating by remember(profile) { mutableStateOf(false) }
    var editing by remember(profile) { mutableStateOf(false) }
    StridePanel(Modifier.fillMaxWidth()) {
        Text("Coaching style", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(selected.style.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("“${selected.style.example}”", style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { editing = true }) { Text(if (selected.custom) "Edit companion" else "Change style") }
        HorizontalDivider()
        for (item in listOf(rows.persona("Cedar"), rows.persona("Blaze")) + custom) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, fontWeight = FontWeight.SemiBold)
                    Text(item.style.label, style = MaterialTheme.typography.labelMedium)
                }
                if (item.id == profile) Text("Active", color = MaterialTheme.colorScheme.primary)
                else TextButton(onClick = { onSelect(item.id) }) { Text("Select") }
            }
        }
        TextButton(onClick = { creating = true }) { Text("Create companion") }
        Text("Each companion has its own voice settings, notes and run screen. Goals and meals stay shared.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (editing || creating) {
        val original = remember { selected.takeIf { editing } }
        val scope = rememberCoroutineScope()
        var name by remember { mutableStateOf(original?.name.orEmpty()) }
        var style by remember { mutableStateOf(original?.style ?: PersonaStyle.Steady) }
        var busy by remember { mutableStateOf(false) }
        var issue by remember { mutableStateOf("") }
        fun close() { creating = false; editing = false }
        val canRename = original == null || original.custom
        val duplicate = custom.any { it.id != original?.id && it.name.equals(name.trim(), true) }
        val valid = !canRename || (validPersonaName(name.trim()) && !duplicate)
        AlertDialog(onDismissRequest = { if (!busy) close() },
            title = { Text(if (creating) "Create companion" else "Edit ${selected.name}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (canRename) OutlinedTextField(
                        value = name, onValueChange = { if (it.length <= 24) name = it },
                        singleLine = true, label = { Text("Name") }, isError = name.isNotBlank() && !valid,
                        supportingText = {
                            Text(when {
                                duplicate -> "This name is already in use."
                                !valid && name.isNotBlank() -> "Use a new name with letters, digits, spaces, apostrophes or hyphens."
                                else -> "Up to 24 characters"
                            })
                        })
                    for (choice in PersonaStyle.entries) {
                        FilterChip(selected = style == choice, onClick = { style = choice }, label = { Text(choice.label) })
                    }
                    Text("“${style.example}”", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Text("Saving selects this companion and resets the voice session.", style = MaterialTheme.typography.bodySmall)
                    if (issue.isNotEmpty()) Text(issue, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !busy, onClick = {
                    val next = original?.copy(name = name.trim(), style = style) ?: Persona.create(name, style)
                    busy = true
                    scope.launch {
                        try {
                            if (store.savePersona(profile, original, next)) {
                                close()
                                onSelect(next.id)
                            } else issue = "Companion changed. Close and try again."
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { issue = "Could not save. Try again." }
                        finally { busy = false }
                    }
                }) { Text(if (creating) "Create and use" else "Save") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = ::close) { Text("Cancel") } })
    }
}
