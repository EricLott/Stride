package run.companion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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

@Composable
internal fun CoachScreen(store: Store, settings: List<Setting>, profile: String, history: List<Workout>,
                         live: Live, conversation: CoachState, connect: () -> Unit) {
    val context = LocalContext.current
    val name = settings.persona(profile).name
    val goals by remember(store) { store.coachGoals() }.collectAsState(emptyList())
    val meals by remember(store) { store.meals() }.collectAsState(emptyList())
    val memories by key(profile) { remember(store,profile) { store.memories(profile) }.collectAsState(emptyList()) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val foodToday = remember(meals,today) { meals.count { Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() == today } }
    val week = remember(history,today) { trainingLogPeriod(history,LogPeriod.Week,today,Instant.now(),zone) }
    val target = settings.goals(LogPeriod.Week)
    val program = settings.raceTraining()
    val next = remember(program,history,today) { program?.review(history,today)?.next }
    val paired = context.getSharedPreferences("connection",0).let {
        !it.getString("url","").isNullOrBlank() && !it.getString("token","").isNullOrBlank()
    }
    var starter by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var selection by remember(profile) { mutableStateOf(CoachAccess(handsFree=true)) }
    fun launchCoach() {
        val calendar = selection.calendar && context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val selected = selection.copy(calendar=calendar)
        RdTelemetry.event(context,"feature",if(selected.handsFree)"coach_hands_free" else "coach_review")
        RdTelemetry.event(context,"audio",if(selected.headset)"headset_requested" else "phone_requested")
        if (selection.calendar && !calendar) RdTelemetry.event(context,"error","calendar_denied")
        if (selection.training && selection.handsFree && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
            RdTelemetry.event(context,"error","fine_location_denied")
        error = if (selection.calendar && !calendar) "Calendar access denied. Free time is off." else ""
        selection = selected
        CoachService.start(context,profile,selected,starter)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { launchCoach() }
    fun open(prompt: String? = null) {
        RdTelemetry.event(context,"tap",if(prompt==null)"talk" else "coach_suggestion")
        if (!paired) { connect(); return }
        starter = prompt
        opening = true
    }
    fun refresh() {
        if (conversation.active) CoachService.stop(context,"Your records changed. Reconnect to use the update.")
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text("Your coach",Modifier.weight(1f).semantics { heading() },style=MaterialTheme.typography.headlineLarge)
        Text("Gemini 4 Live",style=MaterialTheme.typography.labelMedium,color=colors.secondary)
    }
    Column(Modifier.fillMaxWidth().background(StrideColors.Ink,RoundedCornerShape(26.dp)).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if(conversation.active) conversation.status else name,style=MaterialTheme.typography.labelLarge,color=StrideColors.Lime)
                Text(when {
                    live.id != 0L -> if (live.status == "Paused") "On a break" else "Along for the run"
                    next?.date == today -> "Run day"
                    goals.isNotEmpty() -> "Your next move"
                    else -> "What matters today?"
                },style=MaterialTheme.typography.headlineMedium,color=StrideColors.Cream)
            }
            CompanionArt(profile,Modifier.width(112.dp).height(100.dp),animated=conversation.active)
        }
        if (conversation.active) {
            if(conversation.receipt.isNotBlank()) Text("Stride · "+conversation.receipt,color=StrideColors.Lime,style=MaterialTheme.typography.bodyMedium)
            Text(if (conversation.access.headset) "Headset · Mic on" else "Phone speaker · Mic on",color=StrideColors.Cream)
            if (settings.liveVoice(profile).showCaptions && conversation.heard.isNotBlank()) Text("You · "+conversation.heard.takeLast(210),color=StrideColors.Sky)
            if (conversation.reply.isNotBlank()) Text(conversation.reply.takeLast(500),style=MaterialTheme.typography.bodyLarge,color=StrideColors.Cream)
            Text("Sharing · "+conversation.access.summary(),color=StrideColors.Cream,style=MaterialTheme.typography.bodySmall)
        } else {
            val summary = when {
                live.id != 0L -> "%.2f km   ·   %s active".format(live.meters/1000,duration(live.ms))
                next != null && next.date == today -> next.title + " · " + next.instructions
                goals.isNotEmpty() -> goals.first().nextStep
                target.km != null -> "%.1f of %.1f km this week".format(week.totalMeters/1000,target.km)
                else -> "Plan a run, talk through a meal or take one step toward a goal."
            }
            Text(summary,color=StrideColors.Cream,style=MaterialTheme.typography.bodyLarge)
            StrideButton(if (!paired) "Set up voice" else "Talk to $name",{ open() },Modifier.fillMaxWidth())
        }
    }
    if(!conversation.active && conversation.status.isNotBlank()) Text(conversation.status,color=colors.error)
    if(error.isNotBlank()) Text(error,color=colors.error)
    if (!conversation.active && paired) {
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            val topics = listOf(
                if(live.id != 0L) "Pace this run" to "Help pace this run. First ask about the target and the clock."
                else "Train for a race" to "Help me build a race program around my recent training and availability.",
                "Find time" to "Help fit the next step for one goal into my day. Ask before opening a calendar draft.",
                "Meal ideas" to "Help me plan my next meal based on what I have shared and my preferences.",
                "Check in" to "Help me follow through on a personal goal. Ask about my last step before advancing it."
            )
            for ((label,prompt) in topics) SuggestionChip(onClick={ open(prompt) },label={ Text(label) })
        }
    }
    if (live.id != 0L) RaceCard(live)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        CoachStat("Active this week","${week.activeMs/60000} min",Modifier.weight(1f))
        CoachStat("Meals today",foodToday.toString(),Modifier.weight(1f))
    }
    CoachJournal(store,profile,goals,meals,memories,::refresh,name)
    if (program != null) TrainingProgramCard(program,store,history,::refresh)
    if (!paired) Text("Goals and meals work offline. To talk, save your paired server address and device token in Settings → Audio.",
        style=MaterialTheme.typography.bodyMedium)
    if (opening) {
        AlertDialog(onDismissRequest={opening=false},title={Text("Talk to $name")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Gemini receives live audio, your companion name and style, local time and the sources you select. Desktop sharing is controlled in Settings.")
                AccessToggle("Hands-free actions",selection.handsFree) { selection=selection.copy(handsFree=it) }
                Text(if(selection.handsFree) "Your spoken requests can change selected records and control GPS workouts. The mic stays on with the screen locked until you end voice. GPS recording starts only on request."
                    else "Review changes and tracking requests on screen.", style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(selection.headset,{selection=selection.copy(headset=true)},label={Text("Headset")})
                    FilterChip(!selection.headset,{selection=selection.copy(headset=false)},label={Text("Phone")})
                }
                if(live.hasVoice) Text("Starting Gemini ends the current headset coach and its reminders for this run.")
                if(starter != null) Text(starter!!,style=MaterialTheme.typography.bodySmall)
                AccessToggle("Runs, effort, training & pacing",selection.training) { selection=selection.copy(training=it) }
                AccessToggle("Meals & estimates",selection.nutrition) { selection=selection.copy(nutrition=it) }
                AccessToggle("Goals, check-ins & $name notes",selection.personal) { selection=selection.copy(personal=it) }
                AccessToggle("Calendar free time",selection.calendar) { selection=selection.copy(calendar=it) }
                Text("Calendar shares free windows only. GPS tracks, photos and heart rate stay private. The mic stays on during a locked or paused run. End voice stops spoken guidance and keeps tracking on.",
                    style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={ TextButton(onClick={
            opening=false
            val needed=buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if(selection.handsFree && selection.training) {
                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                if (selection.calendar) add(Manifest.permission.READ_CALENDAR)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isEmpty()) launchCoach() else permission.launch(needed.toTypedArray())
        }) { Text("Start talking") } },dismissButton={ TextButton(onClick={opening=false}) { Text("Cancel") } })
    }
}

private fun CoachAccess.summary() = buildList {
    add("Voice")
    if(handsFree) add("hands-free")
    if(training) add("runs")
    if(nutrition) add("meals")
    if(personal) add("goals & notes")
    if(calendar) add("free time")
}.joinToString(", ")

@Composable private fun AccessToggle(title: String, checked: Boolean, change: (Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Switch(checked,change)
    }
}

@Composable private fun CoachStat(label: String, value: String, modifier: Modifier) {
    Column(modifier.background(MaterialTheme.colorScheme.secondaryContainer,RoundedCornerShape(18.dp)).padding(14.dp)) {
        Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSecondaryContainer)
        Text(value,style=MaterialTheme.typography.headlineSmall,color=MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable internal fun RaceCard(run: Live) {
    val guidance by Tracker.guidance.collectAsState()
    val active by guidance.race.activePlan.collectAsState()
    val plan = active ?: return
    if (plan.runId != run.id || run.status !in listOf("Running","Paused")) return
    val update=plan.evaluate(run)
    StridePanel(Modifier.fillMaxWidth()) {
        Text("${plan.request.event} · ${timeLabel(plan.request.seconds.toDouble())} target",style=MaterialTheme.typography.titleLarge)
        Text("${timeLabel(plan.elapsed(run))} ${plan.request.clock} · ${update.stage}",style=MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(progress={ (plan.progress(run)/plan.length).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        Text(when {
            run.status=="Paused" -> "Tracking paused. ${if (plan.request.clock=="elapsed") "Your race clock keeps running." else "Your active clock is paused."}"
            !run.gps.startsWith("GPS ±") -> "Waiting for GPS. Go by effort."
            else -> update.message
        })
        TextButton(onClick={guidance.race.stop()}) { Text("Stop pacing") }
    }
}

@Composable internal fun CoachBar(state: CoachState, open: () -> Unit) {
    val context = LocalContext.current
    Surface(color=MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick=open,modifier=Modifier.weight(1f)) { Text("Mic · ${state.status}") }
            TextButton(onClick={CoachService.stop(context)}) { Text("End voice") }
        }
    }
}

@Composable internal fun ReviewAction(request: Review, apply: (CoachProposal) -> Boolean) {
    val proposal = request.proposal
    AlertDialog(onDismissRequest={request.answer.complete(false)},title={Text(proposal.title)},
        text={Column(Modifier.verticalScroll(rememberScrollState())) { Text(proposal.detail) }},
        confirmButton={TextButton(onClick={
            val live = Tracker.live.value
            val matches = proposal.workout == null || (request.run.id == live.id && request.run.status == live.status)
            if (CoachService.review.value === request && !request.answer.isCompleted)
                request.answer.complete(matches && apply(proposal))
        }){Text(proposal.action)}},
        dismissButton={TextButton(onClick={request.answer.complete(false)}){Text("Decline")}})
}
