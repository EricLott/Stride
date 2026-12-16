package run.companion

import org.json.JSONObject
import org.json.JSONArray

internal const val researchInstructions =
    "You are Stride R&D, a running partner testing Stride alongside the runner. Talk naturally about the run, the app, or everyday life. " +
    "Usually answer in one short sentence, then give the runner space. If feedback is unclear, ask one useful question. " +
    "Use only supplied run measurements. Distinguish current and average pace. Say when a reading is missing. " +
    "Use the phone's tools for requests to set, change, cancel or list cues for this run. Report the actual tool result. " +
    "Timers count active run time from the request. Distance cues use total run distance. Pace watch alerts on a sustained slowdown. " +
    "For changes and cancellations use the current cue ID. List cues to look up an ID. If multiple cues match, ask which one. " +
    "Ask for any missing time or distance. Only include a reminder message if the runner supplies one. " +
    "Only give unsolicited coaching for an alert the runner requested. The app silently bookmarks 'mark that'."

// The Android client supplies the same tools even on a desktop running an earlier voice launcher.
internal fun researchTools() = JSONArray("""[
    {"type":"function","name":"set_preference","description":"Change tone or chattiness only on explicit request.",
     "parameters":{"type":"object","properties":{"name":{"type":"string","enum":["Chattiness","Tone"]},
     "value":{"type":"integer","minimum":0,"maximum":100},"scope":{"type":"string","enum":["profile","global"]}},
     "required":["name","value","scope"],"additionalProperties":false}},
    {"type":"function","name":"set_run_cue","description":"Create or update a one-time timer or distance reminder. For 'in five minutes' use timer and 300 active seconds from now. For 'when I reach 3K' use distance and 3000 total run meters. For an update pass the existing ID and the new target.",
     "parameters":{"type":"object","properties":{"kind":{"type":"string","enum":["timer","distance"]},
     "value":{"type":"integer","minimum":1,"maximum":1000000,"description":"Timer: 1 to 86400 seconds from now. Distance: absolute target 1 to 1000000 meters, ahead of the runner."},
     "cue_id":{"type":"string","description":"For an update only, the existing timer or distance cue ID."},
     "message":{"type":"string","maxLength":120,"description":"Optional short reminder requested by the runner."}},
     "required":["kind","value"],"additionalProperties":false}},
    {"type":"function","name":"list_run_cues","description":"Read the phone's active cues with their IDs and targets for this run.",
     "parameters":{"type":"object","properties":{},"required":[],"additionalProperties":false}},
    {"type":"function","name":"cancel_run_cue","description":"Cancel the single active cue the runner identified. Use its exact ID.",
     "parameters":{"type":"object","properties":{"cue_id":{"type":"string"}},"required":["cue_id"],"additionalProperties":false}},
    {"type":"function","name":"set_pace_watch","description":"Enable, change or stop the slowdown alert for this run on explicit request. For a specific cutoff convert pace to seconds per kilometer. For 'watch my pace' without a number, use zero for a baseline-based alert.",
     "parameters":{"type":"object","properties":{"enabled":{"type":"boolean"},
     "limit_seconds_per_km":{"type":"integer","minimum":0,"maximum":3600}},
     "required":["enabled","limit_seconds_per_km"],"additionalProperties":false}}
]""")

internal fun researchAudioConfig(): JSONObject = JSONObject()
    .put("transcription", JSONObject().put("model", "gpt-4o-mini-transcribe").put("language", "en"))
    .put("noise_reduction", JSONObject().put("type", "near_field"))
    .put("turn_detection", JSONObject().put("type", "server_vad")
        .put("threshold", 0.65)
        .put("create_response", false).put("interrupt_response", true))

// These controls operate locally, before any request for a model reply.
private val addressed = Regex("""^(?:(?:hey|okay|ok)\s+)?(?:stride(?:\s+r\s*(?:and|&)\s*d)?|coach)\b[\s,.:!?-]*""")
private val bookmark = Regex("""^(?:please\s+)?mark\s+that\b(?:\s+(?:please|for review))?[.!?,\s]*$""")
private val questionWord = Regex("""^(?:what|when|where|why|how|which|who)(?:'(?:s|d|re)|\s+(?:am|is|are|was|were|do|did|does|can|could|would|will|should|has|have|much|many|long|far|fast|about))\b""")
private val directRequest = Regex("""^(?:(?:can|could|would|will|did|do|should|am|are|is|have)\s+(?:i|you|we|my|the|this|that)\b|(?:please\s+)?(?:tell me|give me|help me|remind me|explain|set my|change my|be quieter)\b)""")
private val thinkingAloud = Regex("""^(?:when i\b|what i\b|i (?:think|wonder|guess)\b|let me think\b)""")

/** One instance per R&D socket. The socket listener calls these methods in event order. */
internal class ResearchTurns(
    private val runId: Long,
    private val conversation: Boolean = false,
    private val write: (TranscriptEntry) -> Unit
) {
    private val starts = mutableMapOf<String, Long>()
    private val completed = mutableSetOf<String>()
    @Volatile private var latestRunner = ""
    private var audibleTurn = ""
    private var question: String? = null
    @Volatile private var issuedFor: String? = null
    private val pendingCoach = mutableMapOf<String,Pair<String,Long>>()
    private val queuedCoach = mutableSetOf<String>()
    private var awaitingTranscript = false
    private var runnerWords=""
    val runnerPending get() = awaitingTranscript || question != null

    fun runnerStarted(id: String, atMs: Long) {
        if (id.isBlank()) return
        starts.putIfAbsent(id, atMs)
        latestRunner = id
        awaitingTranscript = true
        runnerWords=""
        pendingCoach.clear()
        audibleTurn = ""
        question = null
        issuedFor = null
    }

    // Start generating from the committed audio while its independent transcript is still pending.
    fun committed(id:String) {
        if(conversation && id.isNotEmpty() && id==latestRunner && id !in completed && issuedFor!=id) question=id
    }

    fun canPlayReply(id:String) = permits(id) && audibleTurn==id

    fun authorizesTool(id:String,name:String,enablePace:Boolean?=null,global:Boolean=false,
                       cueKind:String?=null,cueId:String?=null,candidateIds:Map<String,String> = emptyMap()):Boolean {
        if(!canPlayReply(id))return false
        if(global && !globalRequest.containsMatchIn(runnerWords))return false
        val command=requestLead.replaceFirst(runnerWords,"").trim()
        return when(name){
            "list_run_cues" -> command.cueAction() in setOf(CueAction.LIST, CueAction.EDIT, CueAction.CANCEL)
            "set_run_cue" -> {
                val operation = if (cueId == null) CueAction.CREATE else CueAction.EDIT
                command.cueAction() == operation &&
                    (cueId == null || command.identifiesCue(cueId, cueKind, candidateIds)) &&
                    when (cueKind) {
                        "timer" -> timeUnit.containsMatchIn(command) && !paceUnit.containsMatchIn(command)
                        "distance" -> distanceUnit.containsMatchIn(command) && !paceUnit.containsMatchIn(command)
                        else -> false
                    }
            }
            "cancel_run_cue" -> !cueId.isNullOrBlank() && command.cueAction() == CueAction.CANCEL &&
                command.identifiesCue(cueId, cueKind, candidateIds)
            "set_pace_watch"->{
                val stopping=stopPace.containsMatchIn(command)
                val starting=startPace.containsMatchIn(command) && !negativeRequest.containsMatchIn(command)
                paceTopic.containsMatchIn(command) && when(enablePace){
                    true->starting && !stopping
                    false->stopping
                    null->starting || stopping
                }
            }
            "set_preference"->!negativeRequest.containsMatchIn(command) && preferenceRequest.containsMatchIn(command)
            else->false
        }
    }

    fun transcriptionFailed(id:String) {
        completed.add(id)
        if (id != latestRunner) return
        awaitingTranscript=false
        question=null
        issuedFor=null
        pendingCoach.clear()
    }

    // Provider transcript and audio can arrive in either order. Keep assistant rows
    // only for items with audio actually accepted by the phone's playback queue.
    fun coachTranscript(id:String,text:String,atMs:Long,mayStillPlay:Boolean) {
        if (id in queuedCoach) transcript(id,"coach",text,atMs)
        else if (mayStillPlay && id.isNotBlank()) pendingCoach[id]=text to atMs
    }

    fun audioQueued(id:String) {
        if (!queuedCoach.add(id)) return
        pendingCoach.remove(id)?.let { (text,atMs) -> transcript(id,"coach",text,atMs) }
    }

    fun coachStarted(id: String, atMs: Long) {
        if (id.isNotBlank()) starts.putIfAbsent(id, atMs)
    }

    fun transcript(id: String, role: String, text: String, atMs: Long) {
        if (id.isBlank() || !completed.add(id)) return
        val start = starts.remove(id) ?: atMs
        val words = text.trim()
        if (role=="runner" && id==latestRunner) awaitingTranscript=false
        if (words.isEmpty()) {
            if (role=="runner") transcriptionFailed(id)
            return
        }
        val lower = words.lowercase().replace('’', '\'')
        val withoutName = addressed.replaceFirst(lower, "").trimStart()
        if(role=="runner" && id==latestRunner)runnerWords=withoutName
        val marked = role == "runner" && bookmark.matches(withoutName)
        write(TranscriptEntry(runId, id, role, words, start, marked))
        if (role == "runner" && id == latestRunner && marked) {
            question=null
            issuedFor=null
            pendingCoach.clear()
        } else if (role == "runner" && id == latestRunner) {
            val named = withoutName != lower && withoutName.isNotBlank()
            val asking = !thinkingAloud.containsMatchIn(lower) && (lower.endsWith('?') ||
                questionWord.containsMatchIn(lower) || directRequest.containsMatchIn(lower) ||
                requestLead.replaceFirst(withoutName,"").trim().cueAction() != null)
            if (conversation || named || asking) {
                audibleTurn=id
                if(issuedFor!=id) question=id
            }
        }
    }

    fun takeQuestion(): String? {
        val item = question ?: return null
        question = null
        issuedFor = item
        return item
    }

    fun permits(item: String): Boolean = item.isNotEmpty() && item == issuedFor && item == latestRunner

    fun event(id: String, text: String, atMs: Long) {
        if (id.isNotBlank()) write(TranscriptEntry(runId, id, "event", text, atMs))
    }
}

private val requestLead=Regex("""^(?:(?:hey[, ]+)?(?:can|could|will|would) you (?:please )?|please |(?:i (?:want|need|would like)|i'd like) you to )""")
private val paceTopic=Regex("""\b(?:pace|speed|slow(?:er|down)?|slowing|per (?:kilomet(?:er|re)|mile))\b""")
private val startPace=Regex("""^(?:watch|monitor|track|warn me|notify me|alert me|let me know|tell me (?:if|when)|call out|keep (?:me|an eye)|enable|start|turn on|set|change|adjust|update)\b""")
private val stopPace=Regex("""^(?:disable|cancel|stop|turn off|switch off|don't (?:watch|monitor|track|warn|alert)|do not (?:watch|monitor|track|warn|alert)|i (?:don't|do not) want you to (?:watch|monitor|track|warn|alert))\b""")
private val negativeRequest=Regex("""\b(?:don't|do not|never|shouldn't|should not)\b""")
private val globalRequest=Regex("""\b(?:global(?:ly)?|all (?:my |the )?(?:companions|profiles)|every (?:companion|profile))\b""")
private val preferenceRequest=Regex("""^(?:set|change|adjust|increase|decrease|turn (?:up|down)|be|talk|speak|sound|use|make (?:it|yourself|your tone))\b.{0,48}\b(?:tone|chattiness|quiet(?:er)?|gentl(?:e|er)|direct|chatty|chat(?:tier)?|less|more|softer)\b""")

private enum class CueAction { CREATE, EDIT, CANCEL, LIST }

private val cueTopic = Regex("""\b(?:timers?|reminders?|alerts?|cues?|pace watch)\b""")
private val timerTopic = Regex("""\btimers?\b""")
private val distanceTopic = Regex("""\bdistance\b""")
private val smallNumbers = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
private val tens = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
private val numberWord = (smallNumbers + tens + listOf("hundred", "thousand")).joinToString("|")
private val cueNumber = Regex("""\bcue(?: number)?[-\s]+#?(\d+|(?:$numberWord)(?:[- ](?:$numberWord))*)\b""")
private val timeUnit = Regex("""(?:\b|(?<=\d))(?:seconds?|minutes?|hours?|mins?|secs?)\b""")
private val distanceUnit = Regex("""(?:\b|(?<=\d))(?:k|km|kilomet(?:er|re)s?|m|met(?:er|re)s?|mi|miles?)\b""")
private val paceUnit = Regex("""\b(?:per\s+(?:k|km|mile|kilomet(?:er|re))|pace)\b""")
private val listCueRequest = Regex("""^(?:list|show|read|what(?:'s| are| is)?|which|are (?:any|there)|is (?:my|the)|do i have|tell me (?:what|which))\b""")
private const val cueObject = """(?:(?:my|the|that|this|a|an|another|running|run|distance|pace|active|last|first|second|third|next)\s+)*(?:(?:[\w.]+[- ](?:minute|second|hour|kilometer|mile)s?|\d+(?:\.\d+)?k)\s+)?(?:timer|reminder|cue|alert|pace watch)\b"""
private val editCueRequest = Regex("""^(?:change|adjust|edit|update|move|reschedule|reset|make)\s+$cueObject""")
private val cancelCueRequest = Regex("""^(?:cancel|stop|remove|delete|disable|turn off|clear)\s+$cueObject""")
private val createCueRequest = Regex("""^(?:remind me|(?:tell me|alert me|notify me|let me know) (?:when|in|at|after|once)|(?:set|start|create|add)\s+$cueObject)\b""")

private fun String.cueAction(): CueAction? {
    if (negativeRequest.containsMatchIn(this)) return null
    val hasTopic = cueTopic.containsMatchIn(this)
    return when {
        hasTopic && cancelCueRequest.containsMatchIn(this) -> CueAction.CANCEL
        hasTopic && editCueRequest.containsMatchIn(this) -> CueAction.EDIT
        hasTopic && listCueRequest.containsMatchIn(this) -> CueAction.LIST
        createCueRequest.containsMatchIn(this) && (timeUnit.containsMatchIn(this) || distanceUnit.containsMatchIn(this)) -> CueAction.CREATE
        else -> null
    }
}

private fun spokenNumber(text: String): Int? {
    text.toIntOrNull()?.let { return it }
    val words = text.split('-', ' ')
    if (words.size == 1 && words[0] in smallNumbers) return smallNumbers.indexOf(words[0])
    val tensIndex = tens.indexOf(words[0])
    if (tensIndex < 0 || words.size > 2) return null
    val units = if (words.size == 1) 0 else smallNumbers.indexOf(words[1]).takeIf { it in 1..9 } ?: return null
    return (tensIndex + 2) * 10 + units
}

private fun String.identifiesCue(id: String, toolKind: String?, candidates: Map<String,String>): Boolean {
    val target = substringBefore(" to ").substringBefore(" for ")
    val spokenKind = when {
        paceTopic.containsMatchIn(target) -> "pace"
        timerTopic.containsMatchIn(target) || timeUnit.containsMatchIn(target) -> "timer"
        distanceTopic.containsMatchIn(target) || distanceUnit.containsMatchIn(target) -> "distance"
        else -> null
    }
    val actualKind = candidates[id] ?: toolKind ?: if (id == "pace") "pace" else null
    if (spokenKind != null && spokenKind != actualKind) return false
    if (candidates.isNotEmpty() && id !in candidates) return false
    cueNumber.find(target)?.let {
        val number = spokenNumber(it.groupValues[1]) ?: return false
        return id == "cue-$number"
    }
    // Without a spoken ID, only a unique candidate of the requested kind can be changed.
    return candidates.values.count { spokenKind == null || it == spokenKind } <= 1
}

/** Correlates exactly one local response.create with its created/done/error events. */
internal class ResearchResponseSlot {
    private var sequence=0L
    private var event=""
    private var response=""
    val occupied get()=event.isNotEmpty()

    fun reserve():String? {
        if(occupied)return null
        event="stride-create-" + (++sequence)
        return event
    }
    fun created(tag:String,id:String):Boolean {
        if(!occupied || tag!=event || response.isNotEmpty() || id.isBlank())return false
        response=id
        return true
    }
    fun matches(id:String)=id.isNotEmpty() && response==id
    fun done(id:String):Boolean {
        if(!matches(id))return false
        clear()
        return true
    }
    fun failed(tag:String):Boolean {
        if(!occupied || event!=tag || response.isNotEmpty())return false
        clear()
        return true
    }
    private fun clear(){event="";response=""}
}
