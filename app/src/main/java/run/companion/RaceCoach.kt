package run.companion

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow

internal const val MILE_METERS = 1609.344
internal val raceDistances = mapOf("5K" to 5000, "10K" to 10000, "half" to 21098, "marathon" to 42195)

internal data class RaceRequest(
    val event: String, val seconds: Int, val origin: String, val clock: String,
    val fastest: Int, val mixed: Boolean, val walk: Int? = null, val jog: Int? = null,
    val runToFinish: Boolean? = null
) {
    fun validate() {
        require(event in raceDistances && seconds in 60..86400) { "Which race and target time?" }
        require(origin in listOf("start", "now")) { "Count both time and distance from the run start or from now?" }
        require(clock in listOf("elapsed", "active")) { "Should pauses count toward your time?" }
        require(fastest in 120..3600) { "What is your fastest comfortable pace per kilometer for this effort?" }
        if (mixed) {
            require(event == "5K") { "Use the three-mile progression for a 5K. For longer races choose even pacing." }
            require(runToFinish == true) { "After mile three, is it okay to keep running the last 172 m?" }
            require(walk != null && jog != null && walk in 240..3600 && jog in fastest..walk) {
                "What are your comfortable walking and jogging paces? Include units."
            }
        }
    }
}

internal data class RaceUpdate(val stage: String, val remaining: Double, val targetPace: Double?,
    val message: String, val urgent: Boolean = false, val finished: Boolean = false, val runPace: Double? = null)

internal data class RacePlan(val request: RaceRequest, val runId: Long, val startMeters: Double, val startMs: Long,
                             val finishClockMs: Long? = null) {
    val length = raceDistances.getValue(request.event).toDouble()
    fun progress(run: Live) = (run.meters - startMeters).coerceAtLeast(0.0)
    fun elapsed(run: Live) = ((finishClockMs ?: run.raceClock(request.clock)) - startMs).coerceAtLeast(0L) / 1000.0

    fun evaluate(run: Live): RaceUpdate {
        require(run.id == runId && run.status in listOf("Running", "Paused")) { "This run ended." }
        val covered = progress(run)
        val remaining = length - covered
        val used = elapsed(run)
        val budget = request.seconds - used
        if (remaining <= 0) return RaceUpdate("Finish", 0.0, null,
            "You reached ${request.event}. The clock reads ${timeLabel(used)}. Ease into a walk.", finished = true)
        val walking = if (request.mixed) (MILE_METERS - covered).coerceAtLeast(0.0) else 0.0
        val jogging = if (request.mixed) (2*MILE_METERS - covered).coerceIn(0.0, MILE_METERS) else 0.0
        val runMeters = remaining - walking - jogging
        val reserved = walking * (request.walk ?: 0) / 1000 + jogging * (request.jog ?: 0) / 1000
        val required = (budget - reserved) * 1000 / runMeters
        val stage = when {
            walking > 0 -> "Walk"
            jogging > 0 -> "Jog"
            request.mixed && covered >= 3*MILE_METERS -> "Final stretch"
            else -> "Run"
        }
        val pace = when (stage) {
            "Walk" -> request.walk!!.toDouble()
            "Jog" -> request.jog!!.toDouble()
            else -> required
        }
        val fastestTime = used + reserved + runMeters * request.fastest / 1000
        val left = "${kotlin.math.ceil(remaining).toInt()} m left"
        if (budget <= 0 || required < request.fastest - 0.001) {
            return RaceUpdate(stage, remaining, null,
                "$stage · $left. The time goal would push past your limit. At your limit the earliest finish is ${timeLabel(fastestTime)}. Stay comfortable. Would you like more time?", true)
        }
        if (required > 3600) {
            return RaceUpdate(stage, remaining, null,
                "The target leaves more time than your chosen progression needs. Is finishing earlier at an easy effort okay?", true)
        }
        val measured = run.secondsPerKm?.takeIf { run.gps.startsWith("GPS ±") && it.isFinite() && it > 0 }
        val advice = when {
            measured == null -> "Waiting for a reliable pace."
            measured < request.fastest -> "Ease back to your comfortable limit."
            measured < pace * 0.94 -> "Ease back. You have room."
            measured > pace * 1.06 -> "Check your effort. Stay comfortable even if the time slips."
            else -> "You're on pace."
        }
        val boundary = when (stage) {
            "Walk" -> "Jog in ${kotlin.math.ceil(walking).toInt()} m."
            "Jog" -> "Run in ${kotlin.math.ceil(jogging).toInt()} m."
            else -> ""
        }
        return RaceUpdate(stage, remaining, pace,
            "$stage · $left · aim for ${timeLabel(pace)} per km. $boundary $advice".trim(),runPace=required)
    }
}

internal fun timeLabel(seconds: Double): String {
    val s = seconds.roundToInt()
    return if (s < 3600) duration(s * 1000L) else "%d:%02d:%02d".format(s/3600,s/60%60,s%60)
}
private fun Live.raceClock(clock: String) = if (clock == "elapsed") maxOf(ms, elapsedMs) else ms

/** Race guidance can be muted independently. Stale stage cues never queue behind a conversation. */
internal class RaceCoach {
    val activePlan = MutableStateFlow<RacePlan?>(null)
    val plan get() = activePlan.value
    private var sequence = 0L
    private var lastStage = ""
    private var lastWarning = false
    private var lastSpoken = 0L
    private var driftSince: Long? = null
    private var pending: DueRunCue? = null
    private var pendingStage = ""
    private var pendingWarning = false
    private var pendingAt = 0L

    @Synchronized fun preview(request: RaceRequest, run: Live): RacePlan {
        request.validate()
        require(run.id > 0 && run.status == "Running") { "Start or resume tracking first." }
        require(run.gps.startsWith("GPS ±")) { "Wait for a reliable GPS fix before setting the race." }
        val fromNow = request.origin == "now"
        val candidate = RacePlan(request, run.id, if (fromNow) run.meters else 0.0,
            if (fromNow) run.raceClock(request.clock) else 0)
        val evaluation = candidate.evaluate(run)
        require(!evaluation.finished) { "That distance is already complete. Start another effort from now?" }
        require(!evaluation.urgent) { evaluation.message }
        require(!request.mixed || evaluation.runPace!! <= request.jog!!) {
            "Your planned jog is faster than needed for the running leg. Would you like a different time or an easier jog?"
        }
        return candidate
    }

    @Synchronized fun start(candidate: RacePlan, run: Live): String {
        require(candidate.runId == run.id) { "The workout changed." }
        val current = preview(candidate.request, run)
        stop()
        activePlan.value = current
        val value = current.evaluate(run)
        lastSpoken = run.ms
        lastStage = value.stage
        return value.message
    }

    @Synchronized fun stop() {
        activePlan.value = null
        pending = null
        lastWarning = false
        driftSince = null
    }

    // Freeze the first measured crossing even if the voice channel is busy or offline.
    @Synchronized fun recordFix(run: Live) {
        val active = plan ?: return
        if (run.status == "Running" && run.id == active.runId && active.finishClockMs == null &&
            active.progress(run) >= active.length) {
            activePlan.value = active.copy(finishClockMs=run.raceClock(active.request.clock))
        }
    }

    @Synchronized fun next(run: Live): DueRunCue? {
        val active = plan ?: return null
        if (run.id != active.runId || run.status !in listOf("Running", "Paused")) { stop(); return null }
        if (run.status == "Paused" || !run.gps.startsWith("GPS ±")) {
            pending = null
            driftSince = null
            return null
        }
        val update = active.evaluate(run)
        val deviation = update.targetPace?.let { target ->
            run.secondsPerKm?.let { abs(it - target) > target * 0.08 || it < active.request.fastest }
        } == true
        if (!deviation) driftSince = null else if (driftSince == null) driftSince = run.ms
        val since = run.ms - lastSpoken
        val drift = driftSince?.let { run.ms - it >= 15000 && since >= 30000 } == true
        val changed = update.stage != lastStage || (update.urgent != lastWarning && (update.urgent || since >= 30000))
        if (!changed && !drift && (since < 90000 || update.urgent)) { pending = null; return null }
        if (pending == null || pendingStage != update.stage || pendingWarning != update.urgent || run.ms - pendingAt > 12000) {
            pending = DueRunCue("race", update.message, run.id, ++sequence)
            pendingStage = update.stage
            pendingWarning = update.urgent
            pendingAt = run.ms
        }
        return pending
    }

    @Synchronized fun played(cue: DueRunCue, run: Live) {
        if (cue != pending || cue.runId != run.id) return
        lastStage = pendingStage
        lastWarning = pendingWarning
        lastSpoken = run.ms
        driftSince = null
        pending = null
        if (lastStage == "Finish") stop()
    }
}
