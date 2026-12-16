package run.companion

import java.math.BigDecimal
import org.json.JSONException
import org.json.JSONObject

internal const val runDisplayDescription =
    "Change this companion's live run screen only, never the workout or pacing plan. " +
    "Use replace and with to change one metric (swap if already visible), or layout for 1–4 distinct comma-separated metrics, largest first. " +
    "Metrics: distance, duration (active), avg_pace, current_pace, elapsed (includes pauses), distance_percent, distance_left, time_percent, time_left. " +
    "For distance progress supply meters (1–1000000), for active time progress seconds (1–604800). Reuse existing targets or ask if unknown. " +
    "For percent of a 5K instead of distance: replace distance with distance_percent and set meters to 5000. Use reset=true alone for defaults."

private const val DISPLAY_KEY = "RunDisplay"

enum class RunField(val key: String, val label: String) {
    Distance("distance", "Distance"),
    Duration("duration", "Duration"),
    Average("avg_pace", "Avg pace"),
    Current("current_pace", "Current pace"),
    Elapsed("elapsed", "Elapsed time"),
    DistancePercent("distance_percent", "Distance %"),
    DistanceLeft("distance_left", "Distance left"),
    TimePercent("time_percent", "Active time %"),
    TimeLeft("time_left", "Active time left");

    val needsMeters get() = this == DistancePercent || this == DistanceLeft
    val needsSeconds get() = this == TimePercent || this == TimeLeft
}

private fun field(key: String) = requireNotNull(RunField.entries.find { it.key == key.trim() }) {
    "Unknown display metric. Check get_run_display."
}

private fun JSONObject.target(key: String): Int? {
    if (!has(key)) return null
    return requireNotNull(opt(key) as? Int) { "Use a whole number for $key." }
}

internal fun distanceTarget(meters: Int) = if (meters < 1000) "$meters m"
    else "${BigDecimal.valueOf(meters.toLong(), 3).stripTrailingZeros().toPlainString()} km"

// Truncate rather than round up, so 100% always means the measured target has been reached.
private fun percent(actual: Double, target: Double) =
    "${(actual * 100 / target).toInt().coerceIn(0, 100)}%"

data class RunDisplay(
    val layout: List<RunField> = listOf(RunField.Distance, RunField.Duration, RunField.Average, RunField.Current),
    val meters: Int? = null,
    val seconds: Int? = null
) {
    init {
        require(layout.size in 1..4 && layout.distinct().size == layout.size) { "Choose 1–4 distinct metrics." }
        require(if (layout.any { it.needsMeters }) meters != null && meters in 1..1_000_000 else meters == null) {
            "Use a target of 1–1000000 meters only with distance progress."
        }
        require(if (layout.any { it.needsSeconds }) seconds != null && seconds in 1..604800 else seconds == null) {
            "Use a target of 1–604800 seconds only with active time progress."
        }
    }

    fun label(metric: RunField): String = when {
        metric.needsMeters -> metric.label + " · " + distanceTarget(requireNotNull(meters))
        metric.needsSeconds -> metric.label + " · " + duration(requireNotNull(seconds) * 1000L)
        else -> metric.label
    }

    fun value(metric: RunField, live: Live): String = when (metric) {
        RunField.Distance -> "%.2f km".format(live.meters / 1000)
        RunField.Duration -> duration(live.ms)
        RunField.Average -> pace(live.ms, live.meters)
        RunField.Current -> live.secondsPerKm?.let { duration((it * 1000).toLong()) + "/km" } ?: "—"
        RunField.Elapsed -> duration(live.elapsedMs)
        RunField.DistancePercent -> percent(live.meters, requireNotNull(meters).toDouble())
        RunField.TimePercent -> percent(live.ms.toDouble(), requireNotNull(seconds) * 1000.0)
        RunField.DistanceLeft -> distanceTarget(kotlin.math.ceil((requireNotNull(meters) - live.meters).coerceAtLeast(0.0)).toInt())
        RunField.TimeLeft -> duration((requireNotNull(seconds) * 1000L - live.ms + 999).coerceAtLeast(0L))
    }

    fun summary() = "Large · " + layout.joinToString("  /  ") { label(it) }

    fun json() = JSONObject().put("layout", layout.joinToString(",") { it.key })
        .put("meters", meters).put("seconds", seconds)

    fun request(args: JSONObject): RunDisplay {
        if (args.has("reset")) {
            require(args.length() == 1 && args.opt("reset") == true) { "Send reset=true by itself." }
            return RunDisplay()
        }
        require(args.length() > 0 && args.keys().asSequence().all { it in setOf("layout", "replace", "with", "meters", "seconds") })
        val next = when {
            args.has("replace") || args.has("with") -> {
                require(!args.has("layout") && args.has("replace") && args.has("with")) { "Specify replace and with, or a full layout." }
                val source = field(args.optString("replace"))
                val target = field(args.optString("with"))
                require(source in layout) { "That metric is no longer visible. Read get_run_display again." }
                layout.map { when (it) { source -> target; target -> source; else -> it } }
            }
            args.has("layout") -> args.optString("layout").split(',').map(::field)
            else -> layout
        }
        return RunDisplay(next,
            args.target("meters") ?: meters.takeIf { next.any { it.needsMeters } },
            args.target("seconds") ?: seconds.takeIf { next.any { it.needsSeconds } })
    }
}

private fun readDisplay(value: String?): RunDisplay {
    if (value.isNullOrEmpty()) return RunDisplay()
    return try {
        val args = JSONObject(value)
        require(args.has("layout"))
        RunDisplay().request(args)
    } catch (_: IllegalArgumentException) { RunDisplay() }
      catch (_: JSONException) { RunDisplay() }
}

internal fun List<Setting>.runDisplay(profile: String) =
    if (isPersonaId(profile)) readDisplay(setting(profile, DISPLAY_KEY)) else RunDisplay()

internal suspend fun Store.runDisplay(profile: String): RunDisplay {
    require(isPersonaId(profile))
    return readDisplay(savedSettingValue(profile, DISPLAY_KEY))
}

// Store.saveRunDisplay wraps the scope check, compare and write in one Room transaction.
internal suspend fun Store.writeRunDisplay(profile: String, old: RunDisplay, next: RunDisplay): Boolean {
    if (!isPersonaId(profile) || !isActiveProfile(profile) || runDisplay(profile) != old) return false
    val checked = next.copy(layout = next.layout.toList())
    if (checked == RunDisplay()) clear(profile, DISPLAY_KEY)
    else save(Setting(profile, DISPLAY_KEY, checked.json().toString()))
    return true
}
