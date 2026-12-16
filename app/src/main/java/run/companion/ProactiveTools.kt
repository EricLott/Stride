package run.companion

import org.json.JSONArray
import org.json.JSONObject

internal const val proactiveInstructions = """
For a request to speak later you must arm a local tool immediately. Never promise to monitor by yourself.
Use set_run_alert with condition starts_moving for "let me know when I start moving", stops_moving for a stop.
Use it for faster, slower, inside or outside a pace range, averages, distance progress, elapsed time or repeated alerts.
Use set_run_cue for simple timers and distance reminders. Check both list_run_alerts and list_run_cues for active cues.
For changes reuse the exact alertId and restate the full rule. If ambiguous ask which ID to change.
Only repeat if requested. Alerts need active tracking and the coach connected. Motion detection takes several reliable GPS samples.
Elapsed time includes pauses but cues wait until tracking resumes. Average pace uses active time since the start.
"""

internal fun proactiveDeclarations(tools: JSONArray) {
    fun declare(name: String, description: String, fields: JSONObject? = null, required: String? = null) {
        val tool = JSONObject().put("name",name).put("description",description).put("behavior","NON_BLOCKING")
        if (fields != null && required != null) tool.put("parameters",JSONObject().put("type","OBJECT")
            .put("properties",fields).put("required",JSONArray().put(required)))
        tools.put(tool)
    }
    fun field(type: String, options: List<String>? = null) = JSONObject().put("type",type).apply {
        if (options != null) put("enum",JSONArray(options))
    }
    val id = JSONObject().put("alertId",field("STRING"))
    val fields = JSONObject().put("alertId",field("STRING")).put("repeat",field("BOOLEAN"))
        .put("join",field("STRING",listOf("all","any")))
    for (suffix in listOf("","2")) {
        fields.put("condition$suffix",field("STRING",ProactiveMetric.values().map { it.name.lowercase() }))
            .put("value$suffix",field("INTEGER")).put("upper$suffix",field("INTEGER"))
    }
    declare("set_run_alert","Arm a spoken run alert or replace one by alertId. Motion takes no numbers. " +
        "value = seconds/km for pace (upper = slower bound for ranges), total meters for distance, total seconds for clocks, " +
        "or percent 1–100 with upper = target meters. For two conditions supply join and condition2, value2, upper2 as applicable. " +
        "repeat defaults false. Repeats at each multiple of one total (minimum 15 seconds or 50 m), or each fresh pace or motion episode.",fields,"condition")
    declare("list_run_alerts","Show active local run alerts and their IDs.")
    declare("cancel_run_alert","Cancel only the requested run alert.",id,"alertId")
}

private val address = Regex("""^(?:(?:ok(?:ay)?|well|so|hey|stride|coach|please)[,.! ]+|(?:can|could|will|would) you |i (?:want|need) you to |i'd like you to )*""")
private val ask = Regex("""^(?:tell me|let me know|remind me|notify me|alert me|warn me|say something|give me (?:an? )?(?:alert|reminder|heads up)|call out|watch|monitor|(?:set|create|arm|add)\b.*\b(?:alerts?|reminders?|cues?))\b""")
private val change = Regex("""^(?:change|adjust|edit|update|replace|reset|make|move)\b""")
private val cancel = Regex("""^(?:cancel|stop|remove|delete|disable|turn off|clear)\b""")
private val negative = Regex("""\b(?:don't|not|never|shouldn't|wouldn't|can't|cannot|what|which|whether)\b""")
private val mentionId = Regex("""\balert(?: number)?[\s-]+#?(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\b""")
private val repeatWords = Regex("""\b(?:every|each|whenever|repeat\w*|keep|always|any ?time|again and again)\b""")
private val startWords = Regex("""\b(?:start(?:ed|ing)?|begin|began|resume|am|i'm|get|got) (?:to )?(?:mov\w*|walk\w*|run\w*|jog\w*|going)\b|\b(?:when|once|if) i (?:move|walk|run|jog)\b""")
private val stopWords = Regex("""\b(?:stop(?:ped|ping)?|stationary|stand(?:ing)? still|no longer moving)\b""")
private val paceWords = Regex("""\b(?:pace|speed|faster|slower|fast|slow|per mile|per kilometer|per km)\b""")
private val distanceWords = Regex("""(?:\b|(?<=\d))(?:distance|k|km|mi|m|miles?|(?:kilo)?met(?:er|re)s?)\b""")
private val clockWords = Regex("""(?:\b|(?<=\d))(?:minutes?|mins?|seconds?|secs?|hours?|time|elapsed)\b""")
private val percentWords = Regex("""%|\b(?:percent|halfway|half way|quarter|half)\b""")

private fun ProactiveMetric.mentioned(words: String) = when (this) {
    ProactiveMetric.STARTS_MOVING -> startWords
    ProactiveMetric.STOPS_MOVING -> stopWords
    ProactiveMetric.DISTANCE -> distanceWords
    ProactiveMetric.ACTIVE_TIME, ProactiveMetric.ELAPSED_TIME -> clockWords
    ProactiveMetric.PERCENT -> percentWords
    else -> paceWords
}.containsMatchIn(words)

/** The caller checks turn freshness and access. Here verify direct intent and any edited ID. */
internal fun authorizeAlert(words: String, id: String?, rule: ProactiveRule?, active: Map<String,ProactiveRule>) {
    val text = address.replaceFirst(words.lowercase().replace('’','\'').trim().replace(Regex("""\s+""")," "),"")
    val operation = when {
        rule == null -> cancel
        id != null -> change
        else -> ask
    }
    require(operation.containsMatchIn(text) && !negative.containsMatchIn(text)) {
        "Please ask directly to set, change or cancel the run alert."
    }
    if (id != null) {
        val target = operation.replaceFirst(text,"").substringBefore(" to ").substringBefore(" for ")
        val number = mentionId.find(target)?.groupValues?.get(1)
        val spoken = number?.toIntOrNull() ?: listOf("","one","two","three","four","five","six","seven","eight","nine","ten").indexOf(number.orEmpty())
        val identified = if (number != null) id == "alert-$spoken" else {
            val matches = active.filterValues { it.conditions.any { c -> c.metric.mentioned(target) } }
            val generic = Regex("""\b(?:alert|reminder|cue)\b""").containsMatchIn(target)
            val topic = ProactiveMetric.values().any { it.mentioned(target) }
            val candidates = if (topic) matches else active
            generic && candidates.keys.singleOrNull() == id
        }
        require(identified && id in active) { "Please specify the alert number to change." }
    }
    if (rule != null) {
        require(rule.conditions.all { it.metric.mentioned(text) || (id != null && it in active[id]!!.conditions) }) {
            "Please repeat which condition to watch."
        }
        require(!rule.repeat || repeatWords.containsMatchIn(text) || (id != null && active[id]?.repeat == true)) {
            "Ask explicitly for a repeating alert."
        }
    }
}
