package run.companion

internal data class DueRunCue(val id: String, val text: String, val runId: Long, val revision: Long)

/** Owned by one workout's voice instance, across pauses and socket reconnects. */
internal class RunCues {
    private sealed interface Trigger {
        fun reached(run: Live): Boolean
        fun describe(run: Live): String
        val announcement: String

        data class Timer(val dueMs: Long, val seconds: Int) : Trigger {
            override fun reached(run: Live) = run.ms >= dueMs
            override fun describe(run: Live): String {
                val remaining = (dueMs - run.ms).coerceAtLeast(0)
                return "timer for ${timeText(seconds)}, ${timeText(((remaining + 999) / 1000).toInt())} left"
            }
            override val announcement get() = "Your timer for ${timeText(seconds)} is up."
        }

        data class Distance(val meters: Int) : Trigger {
            override fun reached(run: Live) = run.meters >= meters
            override fun describe(run: Live) = "distance reminder at ${distanceText(meters)}"
            override val announcement get() = "You reached ${distanceText(meters)}."
        }
    }

    private data class Reminder(val trigger: Trigger, val message: String?, val revision: Long) {
        fun describe(run: Live) = trigger.describe(run) + (message?.let { ", reminder: $it" } ?: "")
        fun announcement() = trigger.announcement + (message?.let { " $it" } ?: "")
    }

    private val reminders = linkedMapOf<String, Reminder>()
    private val paceWatch = PaceWatch()
    private var paceEnabled = false
    private var owner: Long? = null
    private var closed = false
    private var nextId = 1L
    private var revision = 0L

    @Synchronized fun setTimer(run: Live, seconds: Int, cueId: String? = null, message: String? = null): String {
        if (!canSet(run)) return inactiveRun
        if (seconds !in 1..86_400) return "Use a timer from 1 to 86400 seconds."
        return set(run, Trigger.Timer(run.ms + seconds * 1000L, seconds), cueId, message)
    }

    @Synchronized fun setDistance(run: Live, meters: Int, cueId: String? = null, message: String? = null): String {
        if (!canSet(run)) return inactiveRun
        if (meters !in 1..1_000_000) return "Use a distance from 1 to 1000000 meters."
        if (meters <= run.meters) return "You already reached ${distanceText(meters)}. Choose a distance ahead of you."
        return set(run, Trigger.Distance(meters), cueId, message)
    }

    private fun set(run: Live, trigger: Trigger, cueId: String?, message: String?): String {
        if (message != null && (message.length > 120 || message.any { it.isISOControl() })) {
            return "Use a reminder of up to 120 characters on one line."
        }
        val existing = cueId?.let { reminders[it] }
        if (cueId != null && existing == null) return "No timer or distance reminder has that ID."
        if (existing != null && existing.trigger::class != trigger::class) return "Choose a cue of the same kind to change."
        if (cueId == null && full()) return capacityMessage
        owner = run.id
        val id = cueId ?: "cue-${nextId++}"
        val text = (message ?: existing?.message)?.trim()?.takeIf { it.isNotEmpty() }
        val reminder = Reminder(trigger, text, ++revision)
        reminders[id] = reminder
        return "$id: ${reminder.describe(run)}."
    }

    @Synchronized fun setPace(run: Live, enabled: Boolean, limitSecondsPerKm: Int): String {
        if (!enabled) return cancel(run, paceId)
        if (!canSet(run)) return inactiveRun
        if (limitSecondsPerKm != 0 && limitSecondsPerKm !in 60..3600) {
            return "Use a pace from 1:00 to 60:00 per kilometer, or use the current pace."
        }
        if (!paceEnabled && full()) return capacityMessage
        owner = run.id
        paceEnabled = true
        return "$paceId: " + paceWatch.configure(true, limitSecondsPerKm, run)
    }

    @Synchronized fun list(run: Live): String {
        if (!owns(run) || (reminders.isEmpty() && !paceEnabled)) return "No active cues for this run."
        val lines = reminders.map { (id, reminder) -> "$id: ${reminder.describe(run)}." }
        return (if (paceEnabled) lines + "$paceId: ${paceWatch.describe()}" else lines).joinToString(" ")
    }

    @Synchronized fun activeKinds(run: Live): Map<String, String> {
        if (!owns(run)) return emptyMap()
        return buildMap {
            for ((id, reminder) in reminders) {
                put(id, when (reminder.trigger) {
                    is Trigger.Timer -> "timer"
                    is Trigger.Distance -> "distance"
                })
            }
            if (paceEnabled) put(paceId, "pace")
        }
    }

    @Synchronized fun cancel(run: Live, cueId: String): String {
        if (!owns(run)) return "No active cues for this run."
        if (cueId == paceId) {
            paceEnabled = false
            return paceWatch.configure(false, 0, run)
        }
        if (reminders.remove(cueId) == null) return "No active cue has that ID."
        return "Canceled $cueId."
    }

    /** Observes pace even when speech or another response holds the playback slot. */
    @Synchronized fun peek(run: Live, canSpeak: Boolean): DueRunCue? {
        if (!owns(run)) return null
        val pace = if (paceEnabled) paceWatch.due(run) else null
        if (run.status != "Running" || !canSpeak) return null
        val ready = reminders.entries.firstOrNull { it.value.trigger.reached(run) }
        if (ready != null) return DueRunCue(ready.key, ready.value.announcement(), run.id, ready.value.revision)
        return pace?.let { DueRunCue(paceId, it.text, run.id, it.episode) }
    }

    /** Recheck a pending response when its first audio arrives. An edit invalidates old audio. */
    @Synchronized fun isDue(run: Live, cue: DueRunCue): Boolean {
        if (!owns(run) || run.id != cue.runId || run.status != "Running") return false
        if (cue.id == paceId) return paceEnabled && paceWatch.due(run)?.episode == cue.revision
        val reminder = reminders[cue.id] ?: return false
        return reminder.revision == cue.revision && reminder.trigger.reached(run)
    }

    /** Commit after Android reports playback progress for this revision. */
    @Synchronized fun delivered(cue: DueRunCue) {
        if (closed || owner != cue.runId) return
        if (cue.id == paceId) {
            if (paceEnabled) paceWatch.delivered(cue.revision)
        } else if (reminders[cue.id]?.revision == cue.revision) {
            reminders.remove(cue.id)
        }
    }

    @Synchronized fun clear() {
        closed = true
        reminders.clear()
        paceEnabled = false
        paceWatch.configure(false, 0, Live())
        owner = null
    }

    private fun canSet(run: Live) =
        !closed && run.id > 0 && (owner == null || owner == run.id) && run.status == "Running"

    private fun owns(run: Live) = !closed && owner == run.id && (run.status == "Running" || run.status == "Paused")
    private fun full() = reminders.size + (if (paceEnabled) 1 else 0) >= 8

    private companion object {
        const val paceId = "pace"
        const val inactiveRun = "Start or resume the run to set a cue."
        const val capacityMessage = "Eight cues are active. Cancel one before adding another."

        fun timeText(seconds: Int): String = if (seconds > 0 && seconds % 60 == 0)
            quantity(seconds / 60, "minute") else quantity(seconds, "second")

        fun distanceText(meters: Int): String = if (meters % 1000 == 0)
            quantity(meters / 1000, "kilometer") else quantity(meters, "meter")

        fun quantity(value: Int, unit: String) = "$value $unit" + if (value == 1) "" else "s"
    }
}
