package run.companion

import android.database.SQLException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val programKey = "raceProgram"

// Local planning limits, not predictions of race performance.
private data class EventGuide(
    val label: String, val minimumWeeks: Int, val easyCap: Int, val longCap: Int,
    val taperWeeks: Int, val recentLongMeters: Int, val recentDays: Int
)

private val eventGuides = mapOf(
    "5K" to EventGuide("5K", 6, 35, 50, 1, 3500, 4),
    "10K" to EventGuide("10K", 8, 45, 80, 1, 7500, 6),
    "half" to EventGuide("Half marathon", 12, 55, 130, 2, 16000, 9),
    "marathon" to EventGuide("Marathon", 16, 70, 180, 3, 28000, 12)
)

internal data class RaceTraining(
    val event: String, val start: LocalDate, val weeks: Int, val days: Int, val baseMinutes: Int
) {
    init {
        val guide = requireNotNull(eventGuides[event]) { "Choose 5K, 10K, half or marathon." }
        require(weeks in guide.minimumWeeks..52) { "Choose ${guide.minimumWeeks} to 52 weeks for this event." }
        val minimumDays = if (guide.taperWeeks > 1) 3 else 2
        require(days in 1..127 && days.countOneBits() in minimumDays..5) {
            "Choose $minimumDays to 5 days each week and leave room for rest."
        }
        require(baseMinutes in 10..90) { "Choose 10 to 90 comfortable minutes." }
        require(start.year in 1900..9998) { "Choose a valid plan start date." }
    }

    private val calendar = RunPlan(start, weeks, days, baseMinutes)
    fun encode() = "$event/${calendar.encode()}"

    fun summary(history: List<Workout>, today: LocalDate): String {
        val review = review(history, today)
        val next = review.next
        val assignment = if (next == null) "Schedule finished. Review your last outing before setting a new goal."
            else "Next ${next.date} · ${next.title}, ${next.target}. ${next.instructions}"
        val thisWeek = review.blocks[review.current].joinToString { slot ->
            val status = when {
                slot.reached -> "met"
                slot.logged -> "partial"
                slot.optional -> "optional"
                slot.date < today -> "skipped"
                else -> "planned"
            }
            "${slot.date} ${slot.title} ${slot.target} ($status)"
        }
        return "${review.label} · ${review.weekLabel} · ${review.progress}. $assignment ${review.guidance} " +
            "Goal check ${review.blocks.last().last().date}. This week · $thisWeek."
    }

    fun review(history: List<Workout>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): ProgramReview {
        val guide = eventGuides.getValue(event)
        val first = start.minusWeeks(4)
        val logs = history.asSequence().distinctBy { it.id }
            .filter { it.status == "Finished" && it.ms >= 60_000 && it.meters.isFinite() && it.meters >= 0 }
            .groupBy { Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate() }
            .filterKeys { it >= first && it <= today }
        // A second outing on the same day cannot substitute for a continuous longer run.
        val baseline = logs.filterKeys { it < start }.values.map { runs ->
            (runs.maxOf { it.ms } / 60_000).coerceAtMost(180).toInt()
        }.filter { it >= 5 }.sorted()
        val established = baseline.size >= 6
        val usual = if (established) baseline[(baseline.size - 1) / 2] else 15
        var easy = minOf(usual.coerceAtLeast(10), baseMinutes, guide.easyCap)
        var long = if (established) minOf(baseline.last(), easy * 2, guide.longCap).coerceAtLeast(easy) else easy
        val dates = calendar.dates()
        val current = Math.floorDiv(ChronoUnit.DAYS.between(start, today), 7L).toInt().coerceIn(0, weeks - 1)
        var guidance = ""
        var previousMiss = false
        val schedule = mutableListOf<List<ProgramSession>>()
        val blocks = dates.chunked(days.countOneBits())
        for ((index, block) in blocks.withIndex()) {
            val weekStart = start.plusWeeks(index.toLong())
            val recent = logs.filterKeys { it >= weekStart.minusWeeks(4) && it < weekStart }
                .values.mapNotNull { runs -> runs.filter { it.ms >= 5 * 60_000 }.maxOfOrNull { it.meters } }
            val recentCount = recent.size
            val buildingBase = index <= current && recentCount < 6
            val taper = weeks - index <= guide.taperWeeks
            val lighter = !taper && (index + 1) % 4 == 0
            val scale = when {
                taper -> 0.5 + (weeks - index - 1) * 0.15
                lighter -> 0.8
                else -> 1.0
            }
            // Prefer a long outing with a free day on both sides.
            val longDay = block.asReversed().filterNot { recovery(it, logs) }.maxByOrNull { date ->
                listOf(date.minusDays(1), date.plusDays(1)).count { !planned(it) }
            }
            val ready = recentCount >= guide.recentDays && recent.any { it >= guide.recentLongMeters }
            if (index == current) guidance = when {
                today > dates.last() -> "Keep your run history and review the next goal with your coach."
                previousMiss -> "I shortened this week after missed targets. Skip missed runs and leave rest days free."
                buildingBase -> "Build a routine with easy run and walk intervals. I found $recentCount recent days of at least five minutes."
                !ready && guide.taperWeeks > 1 -> "Build endurance first. The last four weeks lack a consistent base or a long run of ${guide.recentLongMeters / 1000} km."
                taper -> "Shorter outings leave room for recovery before your goal check."
                lighter -> "This is a lighter week. Keep the effort easy."
                else -> "Run at a conversational effort. Leave the other days for rest. Future weeks adjust to finished runs."
            }
            val week = block.map { date ->
                val recovery = recovery(date, logs)
                val goalDay = date == dates.last()
                val race = goalDay && ready && !recovery
                val longOuting = date == longDay && !taper && !recovery && !buildingBase
                val minutes = when {
                    recovery -> minOf(easy, 15)
                    buildingBase -> minOf(easy, 15)
                    longOuting -> (long * scale).roundToInt()
                    else -> (easy * scale).roundToInt()
                }.coerceAtLeast(5)
                val (title, instructions) = when {
                    recovery -> "Recovery walk" to "Rest or walk gently. Skip this if you need a full day off."
                    race -> "${guide.label} goal check" to "Only try the distance if you feel ready. Start easy and take walk breaks."
                    goalDay -> "Easy goal check" to "Review how this feels. Build more consistent distance before a race attempt."
                    buildingBase -> "Run and walk" to "Start with a walk. Alternate easy jogging with walking as needed."
                    longOuting -> "Long run" to "Keep a pace that allows conversation. Take breaks as needed."
                    taper -> "Taper run" to "Keep it short and easy. Rest if you feel tired."
                    else -> "Easy run" to "Start and finish gently. Keep the middle comfortable."
                }
                val actual = logs[date].orEmpty()
                val reached = if (race) actual.any { it.meters >= raceDistances.getValue(event) }
                    else actual.any { it.ms >= minutes * 60_000L }
                ProgramSession(date, title, if (race) guide.label else "$minutes min", instructions,
                    reached, actual.isNotEmpty(), recovery)
            }
            schedule += week
            // Reconstruct each week in order. Future weeks show a projection, never a backlog.
            val required = week.filterNot { it.optional }
            val missed = index < current && (required.isEmpty() || required.any { !it.reached })
            previousMiss = missed
            if (missed) {
                easy = (easy * 0.8).roundToInt().coerceAtLeast(10)
                long = (long * 0.8).roundToInt().coerceAtLeast(easy)
            } else if (!lighter && !taper && !buildingBase) {
                easy = (easy + 2).coerceAtMost(guide.easyCap)
                long = (long + minOf(8, (long / 10).coerceAtLeast(2))).coerceAtMost(guide.longCap)
            }
        }
        return ProgramReview(guide.label, current, schedule, today, guidance)
    }

    private fun planned(date: LocalDate) = days and (1 shl (date.dayOfWeek.value - 1)) != 0

    private fun recovery(date: LocalDate, logs: Map<LocalDate, List<Workout>>): Boolean {
        val yesterday = date.minusDays(1)
        if (yesterday < start || !planned(yesterday)) return logs.containsKey(yesterday)
        // Alternate run and recovery slots when the runner chooses consecutive days.
        var previous = yesterday
        var adjacent = 0
        while (previous >= start && planned(previous)) {
            adjacent++
            previous = previous.minusDays(1)
        }
        return adjacent % 2 == 1 || logs[yesterday].orEmpty().any { it.ms > 15 * 60_000 }
    }
}

internal data class ProgramSession(
    val date: LocalDate, val title: String, val target: String, val instructions: String,
    val reached: Boolean, val logged: Boolean, val optional: Boolean
)

internal data class ProgramReview(
    val label: String, val current: Int, val blocks: List<List<ProgramSession>>, val today: LocalDate,
    val guidance: String
) {
    private val sessions = blocks.flatten()
    private val required = sessions.filterNot { it.optional }
    val completed = required.count { it.reached }
    val total = required.size
    val next = sessions.firstOrNull { it.date >= today && !it.logged }
    val progress = "$completed of $total run targets met"
    val weekLabel = "Week ${current + 1} of ${blocks.size}"
}

internal fun List<Setting>.raceTraining(): RaceTraining? {
    val text = setting("training", programKey)
    val calendar = RunPlan.parse(text.substringAfter('/', "")) ?: return null
    return runCatching {
        RaceTraining(text.substringBefore('/'), calendar.start, calendar.weeks, calendar.days, calendar.minutes)
    }.getOrNull()
}

internal suspend fun Store.saveRaceTraining(plan: RaceTraining) =
    save(Setting("training", programKey, plan.encode()))

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun TrainingProgramCard(plan: RaceTraining, store: Store, history: List<Workout>, onChanged: () -> Unit) {
    val today = LocalDate.now()
    val review = remember(plan, history, today) { plan.review(history, today) }
    val colors = MaterialTheme.colorScheme
    val dateFormat = remember { DateTimeFormatter.ofPattern("EEE, MMM d") }
    val scope = rememberCoroutineScope()
    var open by rememberSaveable(plan) { mutableStateOf(false) }
    var week by rememberSaveable(plan) { mutableIntStateOf(review.current) }
    var confirm by rememberSaveable(plan) { mutableStateOf(false) }
    var error by remember(plan) { mutableStateOf(false) }
    StridePanel(Modifier.fillMaxWidth()) {
        Text("${review.label} training", style = MaterialTheme.typography.titleLarge)
        Text("${review.weekLabel} · ${review.progress}", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { review.completed.toFloat() / review.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).height(7.dp),
            color = colors.secondary, trackColor = colors.surfaceContainerHighest)
        Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val next = review.next
                if (next == null) Text("Schedule finished", style = MaterialTheme.typography.titleMedium)
                else {
                    Text("Next · ${next.date.format(dateFormat)}", style = MaterialTheme.typography.labelMedium)
                    Text("${next.title} · ${next.target}", style = MaterialTheme.typography.titleMedium)
                    Text(next.instructions, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(review.guidance, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { week = review.current; open = true }) { Text("Review schedule") }
    }
    if (open) ModalBottomSheet(onDismissRequest = { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${review.label} training", style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { week-- }, enabled = week > 0) { Text("Earlier") }
                Text("Week ${week + 1} / ${plan.weeks}", style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { week++ }, enabled = week < plan.weeks - 1) { Text("Later") }
            }
            for (day in review.blocks[week]) {
                val status = when {
                    day.reached -> "Completed"
                    day.logged -> "Shorter outing logged"
                    day.optional -> "Optional"
                    day.date < today -> "Skipped"
                    day.date == today -> "Today"
                    else -> "Planned"
                }
                Text("${day.date.format(dateFormat)} · $status", style = MaterialTheme.typography.labelMedium,
                    color = if (day.reached) colors.secondary else colors.onSurfaceVariant)
                Text("${day.title} · ${day.target}", style = MaterialTheme.typography.titleMedium)
                Text(day.instructions, style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider()
            }
            Text("Rest on the other days. Future targets adjust to the outings you log.",
                style = MaterialTheme.typography.bodySmall)
            if (error) Text("Could not cancel your plan. Try again.", color = colors.error)
            TextButton(onClick = { confirm = true }) { Text("Cancel training plan", color = colors.error) }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Cancel ${review.label} training?") },
        text = { Text("Your saved runs and training calendar will stay available.") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep plan") } },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                scope.launch {
                    try {
                        store.clear("training", programKey)
                        open = false
                        onChanged()
                    } catch (_: SQLException) { error = true }
                }
            }) { Text("Cancel plan") }
        })
}
