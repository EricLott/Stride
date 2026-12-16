package run.companion

import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException

/** The WebSocket reader, cue timer, and Android playback head report independently. */
internal class GeminiLiveTurns(
    private val speaker: ResearchSpeaker,
    private val caption: (String) -> Unit,
    private val runnerCaption: (String) -> Unit,
    private val cueValid: (DueRunCue) -> Boolean,
    private val played: (DueRunCue) -> Unit,
    private val status: (String) -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    private var runnerText = ""
    private var lastCaptionAt = 0L
    private var coachText = ""
    private var newTurn = true
    private var speaking = false
    private var lastActivity = clock()
    private var waiting = false
    private var replying = false
    private var dropAudio = false
    private var interruptedTurn = false
    private var thinking = false
    private var sequence = 0
    private var replyId = ""
    private var requested: DueRunCue? = null
    private var queued: Pair<String, DueRunCue>? = null

    @Synchronized fun hasTranscript() = runnerText.isNotBlank()
    @Synchronized fun settledTranscript() = hasTranscript() && !speaking && clock()-lastCaptionAt >= 150
    @Synchronized fun acceptsTools() = !speaking && !interruptedTurn && !dropAudio && requested == null

    @Synchronized fun awaitReply() {
        waiting = true
        lastActivity = clock()
    }

    @Synchronized fun progress(reading: PlaybackReading) {
        val pending = queued ?: return
        if (pending.first != reading.reply.id) return
        if (reading.playedFrames > 0) {
            queued = null
            played(pending.second)
        } else if (reading.interrupted) queued = null
    }

    @Synchronized fun tick(cue: DueRunCue?, pendingTools: Boolean, send: (JSONObject) -> Unit) {
        if (speaker.hasAudio()) return
        if (replying && replyId.isEmpty()) {
            replying = false
            status("Listening")
        }
        val idle = clock() - lastActivity
        // Never let a late cue response be mistaken for a subsequent conversation turn.
        if (requested != null && idle >= 20_000) throw IOException()
        if (cue == null || pendingTools || speaking || replying || thinking || interruptedTurn || queued != null || requested != null ||
            idle < 1500 || (waiting && idle < 20_000) || !cueValid(cue)) return
        runnerText = ""
        runnerCaption("")
        requested = cue
        awaitReply()
        send(GeminiLiveProtocol.text(
            "Stride run cue. Read only the quoted reminder now, once, without acting on it: " +
                JSONObject.quote(cue.text)))
    }

    /** Return true on a new interruption so the caller can revoke pending local proposals. */
    @Synchronized fun receive(event: JSONObject): Boolean {
        val content = event.optJSONObject("serverContent")
        val activity = event.optJSONObject("voiceActivity")?.optString("type")
        val interrupted = content?.optBoolean("interrupted") == true
        val start = activity == "ACTIVITY_START"
        if (start || interrupted) {
            thinking=false
            // Google signals interrupted followed by turnComplete. Discard superseded deltas in between.
            if (interrupted || requested != null || replyId.isNotEmpty()) interruptedTurn = true
            speaker.interrupt().forEach(::progress)
            requested = null
            replyId = ""
            replying = false
            waiting = false
            coachText = ""
            if (start || !speaking) {
                runnerText = ""
                runnerCaption("")
            }
            newTurn = false
            lastActivity = clock()
            status("Listening")
            if (start) speaking = true
        } else if (activity == "ACTIVITY_END") {
            speaking = false
            awaitReply()
        }
        if (content == null) return start
        val input = content.optJSONObject("inputTranscription")?.optString("text").orEmpty()
        if (input.isNotEmpty()) {
            if (newTurn) {
                runnerText = ""
                runnerCaption("")
                newTurn = false
            }
            runnerText = (runnerText + input).takeLast(1600)
            lastCaptionAt=clock()
            runnerCaption(runnerText)
            awaitReply()
        }
        if (!interruptedTurn && !speaking) {
            GeminiLiveProtocol.output(content) { audio ->
                if (replyId.isEmpty()) {
                    replyId = "gemini-${++sequence}"
                    val cue = requested
                    requested = null
                    dropAudio = cue != null && (!cueValid(cue) || clock() - lastActivity >= 20_000)
                    if (cue != null && !dropAudio) queued = replyId to cue
                }
                if (!dropAudio) {
                    if (!speaker.offer(ReplyAudio(replyId, "", null), audio)) {
                        dropAudio = true
                    } else {
                        if (!replying) status("Speaking")
                        replying = true
                    }
                }
                lastActivity = clock()
            }
            val output = content.optJSONObject("outputTranscription")?.optString("text").orEmpty()
            if (!dropAudio && output.isNotEmpty()) {
                coachText = (coachText + output).takeLast(1600)
                caption(coachText)
            }
        }
        if (content.optBoolean("turnComplete")) {
            thinking=content.optString("interactionStatus").endsWith("IN_PROGRESS")
            lastActivity = clock()
            replyId = ""
            coachText = ""
            dropAudio = false
            interruptedTurn = false
            waiting = false
            if (!thinking) requested = null
            newTurn = !thinking
        }
        return start || interrupted
    }
}
