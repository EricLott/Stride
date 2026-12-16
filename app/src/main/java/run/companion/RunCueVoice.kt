package run.companion

import org.json.JSONObject

/** One handler per R&D socket. The socket listener serializes calls and checks its live identity. */
internal class RunCueCommands(private val cues: RunCues, private val runId: Long) {
    private var mutationTurn = ""
    private var mutationResult = ""
    private var lookupTurn = ""

    fun execute(name: String, args: JSONObject?, run: Live, turns: ResearchTurns, runner: String): String {
        if (run.id != runId || run.status != "Running" || !turns.canPlayReply(runner))
            return "This voice turn has ended."
        if (args == null) return "Invalid cue arguments."
        val id = args.opt("cue_id") as? String
        val activeKinds = cues.activeKinds(run)
        val kind = if (name == "cancel_run_cue") activeKinds[id] else args.opt("kind") as? String
        val enabled = args.opt("enabled") as? Boolean
        if (!turns.authorizesTool(runner, name, enablePace = enabled, cueKind = kind, cueId = id,
                candidateIds = activeKinds))
            return "No change. Ask the runner to identify the cue and the action they want."
        if (name == "list_run_cues") return if (args.length() == 0) cues.list(run) else "Invalid list arguments."
        // A second provider call for the same spoken command must not create another timer or restart one.
        if (mutationTurn == runner) return mutationResult
        val result = when (name) {
            "set_run_cue" -> {
                val value = args.opt("value") as? Int ?: return "Use a whole number for the trigger."
                if (!args.hasOnly("kind", "value", "cue_id", "message") || (args.has("cue_id") && id == null))
                    return "Invalid cue arguments."
                val message = args.opt("message") as? String
                if (args.has("message") && message == null) return "Use text for the reminder."
                when (kind) {
                    "timer" -> cues.setTimer(run, value, id, message)
                    "distance" -> cues.setDistance(run, value, id, message)
                    else -> return "Choose a timer or a distance reminder."
                }
            }
            "cancel_run_cue" -> if (id != null && args.hasOnly("cue_id")) cues.cancel(run, id) else "Choose an active cue."
            "set_pace_watch" -> {
                val limit = args.opt("limit_seconds_per_km") as? Int
                if (enabled == null || limit == null || !args.hasOnly("enabled", "limit_seconds_per_km"))
                    return "Invalid pace alert settings."
                cues.setPace(run, enabled, limit)
            }
            else -> return "Unknown cue tool."
        }
        mutationTurn = runner
        mutationResult = result
        return result
    }

    // One lookup can precede an edit or cancellation in the same turn, including after reconnect.
    fun mayFollowWithTool(runner: String, lastTool: String): Boolean {
        if (lastTool != "list_run_cues" || lookupTurn == runner || mutationTurn == runner) return false
        lookupTurn = runner
        return true
    }

    private fun JSONObject.hasOnly(vararg allowed: String) = keys().asSequence().all { it in allowed }
}

/** A response may end before Android starts its queued audio. Track the two events separately. */
internal class RunCueDelivery(val cue: DueRunCue, val started: Long) {
    private var audioItem: String? = null
    private var heard = false
    private var dropped = false
    val queuedAudio get() = audioItem != null
    val awaitingPlayback get() = queuedAudio && !heard

    fun offer(cues: RunCues, run: Live, item: String, queue: () -> Boolean): Boolean {
        if (dropped || run.status != "Running" || run.id != cue.runId) return false
        if (item.isBlank() || (audioItem != null && audioItem != item)) return false
        if (!heard && !cues.isDue(run, cue)) {
            dropped = true
            return false
        }
        if (!queue()) {
            dropped = true
            return false
        }
        audioItem = item
        return true
    }

    fun observe(cues: RunCues, reading: PlaybackReading): Boolean {
        if (reading.reply.id != audioItem) return false
        if (reading.playedFrames > 0 && !heard) {
            cues.delivered(cue)
            heard = true
        }
        if (reading.interrupted) dropped = true
        return heard || reading.interrupted
    }
}
