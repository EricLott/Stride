package run.companion

import org.json.JSONArray
import org.json.JSONObject

internal data class ProactiveRule(val conditions: List<ProactiveCondition>, val any: Boolean, val repeat: Boolean) {
    private val total = conditions.singleOrNull()?.takeIf { it.metric.total }
    val periodic = repeat && total != null
    fun nextStep(run: Live): Int = if (periodic) total!!.nextStep(run) else 1
    fun finished(step: Int) = periodic && total!!.metric == ProactiveMetric.PERCENT && step * total.value > 100

    fun currentStep(run: Live): Int {
        val passed = nextStep(run) - 1
        return if (total?.metric == ProactiveMetric.PERCENT) minOf(passed,100 / total.value) else passed
    }

    companion object {
        fun parse(args: JSONObject, run: Live): ProactiveRule {
            require(args.keys().asSequence().all { it in setOf("condition","value","upper","condition2","value2","upper2","join","repeat","alertId") })
            val conditions = mutableListOf(ProactiveCondition.parse(args))
            if (args.has("condition2")) {
                require(args.opt("join") in listOf("all","any")) { "Combine conditions with all or any." }
                val other = ProactiveCondition.parse(args,"2")
                require(other != conditions.first() && !(other.metric.motion && conditions.first().metric.motion && args.opt("join") == "all")) {
                    "Choose two different compatible conditions."
                }
                conditions.add(other)
            } else require(!args.has("join") && !args.has("value2") && !args.has("upper2"))
            require(!args.has("repeat") || args.opt("repeat") is Boolean)
            val rule = ProactiveRule(conditions,args.opt("join") == "any",args.optBoolean("repeat"))
            if (rule.repeat && !rule.periodic) require(conditions.any { !it.metric.total } &&
                (!rule.any || conditions.none { it.metric.total })) { "Repeat one interval or a changing condition." }
            if (rule.periodic) {
                val c = conditions.first()
                require(c.step >= if (c.metric == ProactiveMetric.ACTIVE_TIME || c.metric == ProactiveMetric.ELAPSED_TIME) 15 else 50) {
                    "Repeat every 15 seconds or 50 meters at minimum."
                }
                require(!rule.finished(rule.nextStep(run))) { "That distance is already complete." }
            } else {
                val reached = conditions.count { it.metric.total && it.nextStep(run) > 1 }
                require(reached < conditions.size && (!rule.any || reached == 0)) { "Choose a milestone ahead of you." }
            }
            return rule
        }
    }
}

/** One instance per workout. Only observed playback commits a pending episode. */
internal class ProactiveAlerts(sampleSeconds: Int = 3) {
    private val interval = sampleSeconds.also { require(it in 1..10) } * 1000L
    private val motion = ProactiveMotion()
    private var last: Live? = null
    private var owner = 0L
    private var closed = false
    private var revision = 0L
    private var sequence = 0
    private val active = linkedMapOf<String,Alert>()

    private class Alert(val rule: ProactiveRule, run: Live, moving: Boolean?) {
        var step = rule.nextStep(run)
        var pending: DueRunCue? = null
        private val sustained = mutableMapOf<ProactiveCondition,Long>()
        private val blocked = rule.conditions.filter { c ->
            val alreadyMoving = moving ?: (run.hasPace() && run.meters >= 3)
            when (c.metric) {
                ProactiveMetric.STARTS_MOVING -> alreadyMoving
                ProactiveMetric.STOPS_MOVING -> !alreadyMoving
                else -> false
            }
        }.toMutableSet()

        fun reset() {
            pending = null
            sustained.clear()
        }

        fun matched(run: Live, moving: Boolean?, sample: Boolean): List<ProactiveCondition> {
            val hits = rule.conditions.filter { c ->
                val hit = c.matches(run,moving,step)
                if (hit != true) {
                    if (sample) {
                        sustained.remove(c)
                        if (hit == false) blocked.remove(c)
                    }
                    false
                } else if (c in blocked) false
                else if (!c.metric.pace) true
                else {
                    if (sample) sustained.putIfAbsent(c,run.ms)
                    sustained[c]?.let { run.ms - it >= 15000 } == true
                }
            }
            return if (rule.any || hits.size == rule.conditions.size) hits else emptyList()
        }

        fun speech(run: Live, moving: Boolean?, sample: Boolean): String? {
            val hits = matched(run,moving,sample)
            if (hits.isEmpty()) return null
            return hits.joinToString(" and ") { it.describe(step) }.replaceFirstChar { it.uppercase() } + "."
        }

        fun advance(run: Live, moving: Boolean?) {
            if (rule.periodic) step = maxOf(step + 1,rule.nextStep(run))
            else blocked.addAll(matched(run,moving,false).filter { !it.metric.total })
            reset()
        }
    }

    @Synchronized fun call(name: String, args: JSONObject, run: Live, words: String = ""): JSONObject {
        return try {
            val owns = !closed && run.id == owner && run.status in listOf("Running","Paused")
            if (name == "list_run_alerts") {
                require(args.length() == 0)
                val alerts = JSONArray()
                if (owns) for ((id,alert) in active) alerts.put(details(id,alert))
                return JSONObject().put("alerts",alerts)
            }
            require(!closed && run.id > 0 && (owns || owner == 0L)) { "Check the current workout first." }
            val id = args.opt("alertId") as? String
            require(!args.has("alertId") || (id != null && id in active)) { "List current alerts and choose an active alert ID." }
            val rules = active.mapValues { it.value.rule }
            if (name == "cancel_run_alert") {
                require(id != null && args.length() == 1)
                authorizeAlert(words,id,null,rules)
                active.remove(id)
                if (active.isEmpty()) resetSamples()
                return JSONObject().put("result","Canceled $id.")
            }
            require(name == "set_run_alert" && run.status == "Running") { "Start or resume tracking to set an alert." }
            val rule = ProactiveRule.parse(args,run)
            authorizeAlert(words,id,rule,rules)
            require(active.none { it.key != id && it.value.rule == rule }) { "This alert is already active." }
            require(id != null || active.size < 8) { "Cancel an alert before adding another." }
            owner = run.id
            if (last == null) last = run
            val key = id ?: "alert-${++sequence}"
            val alert = Alert(rule,run,motion.moving)
            active[key] = alert
            details(key,alert).put("result","Armed $key for this run.")
        } catch (e: IllegalArgumentException) {
            JSONObject().put("error",e.message ?: "Invalid alert.")
        }
    }

    // Return the original arguments so a later edit need not reverse-engineer a spoken pace.
    private fun details(id: String, alert: Alert) = JSONObject().put("alertId",id)
        .put("repeat",alert.rule.repeat).put("due",alert.pending != null).apply {
            if (alert.rule.conditions.size > 1) put("join",if (alert.rule.any) "any" else "all")
            alert.rule.conditions.forEachIndexed { index, condition ->
                val suffix = if (index == 0) "" else "2"
                put("condition$suffix",condition.metric.name.lowercase())
                if (condition.value > 0) put("value$suffix",condition.value)
                if (condition.upper > 0) put("upper$suffix",condition.upper)
            }
            if (alert.rule.periodic) put("nextValue",alert.step * alert.rule.conditions.first().value)
        }

    @Synchronized fun peek(run: Live, gpsSpeed: Double? = null): DueRunCue? {
        if (closed || owner != run.id || active.isEmpty()) return null
        if (run.status != "Running") {
            resetSamples()
            return null
        }
        val previous = last
        if (previous == null || run.ms - previous.ms !in 0L..maxOf(15000L,interval*2)) {
            resetSamples()
            last = run
        } else if (run.ms - previous.ms >= interval) {
            motion.observe(previous,run,gpsSpeed?.takeIf { it in 0.0..12.0 })
            last = run
        } else return firstDue(run)
        for ((id,alert) in active) {
            if (alert.rule.periodic) {
                // Skip missed intervals after a pause or long conversation. Never play a backlog.
                alert.step = maxOf(alert.step,alert.rule.currentStep(run))
            }
            val text = alert.speech(run,motion.moving,true)
            if (text == null) alert.pending = null
            else if (alert.pending?.text != text) alert.pending = DueRunCue(id,text,run.id,++revision)
        }
        return firstDue(run)
    }

    private fun firstDue(run: Live) = active.values.firstNotNullOfOrNull { alert ->
        alert.pending?.takeIf { valid(it,run) }
    }

    @Synchronized fun valid(cue: DueRunCue, run: Live): Boolean {
        val alert = active[cue.id] ?: return false
        val sample = last ?: return false
        if (run.ms - sample.ms !in 0L..(interval + 1000L)) return false
        if (motion.moving == false && run.meters - sample.meters >= 3 &&
            alert.rule.conditions.any { it.metric == ProactiveMetric.STOPS_MOVING }) return false
        return run.status == "Running" && run.id == owner && alert.pending == cue &&
            alert.speech(run,motion.moving,false) == cue.text
    }

    @Synchronized fun played(cue: DueRunCue, run: Live) {
        val alert = active[cue.id] ?: return
        if (run.id != owner || alert.pending != cue) return
        alert.advance(run,motion.moving)
        if (!alert.rule.repeat || alert.rule.finished(alert.step)) active.remove(cue.id)
        if (active.isEmpty()) resetSamples()
    }

    private fun resetSamples() {
        motion.reset()
        last = null
        for (alert in active.values) alert.reset()
    }

    @Synchronized fun clear() {
        closed = true
        active.clear()
        resetSamples()
    }
}
