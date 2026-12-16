package run.companion

import kotlin.math.roundToInt

private const val MINUTE_MS = 60_000L
private const val STOP_COUNT = 3
private val stopMinutes = 3..12
internal const val AURORA_OWNER = "game:river-to-the-aurora"
internal const val AURORA_DEPARTURE = "departure"

data class AuroraDeparture(val startedAt:Long, val minutesPerStop:Int) {
    init {
        require(startedAt > 0)
        require(minutesPerStop in stopMinutes)
    }
}

internal fun parseAuroraDeparture(value:String):AuroraDeparture? {
    val fields = value.split(':', limit=2)
    if (fields.size != 2) return null
    val start = fields[0].toLongOrNull() ?: return null
    val minutes = fields[1].toIntOrNull() ?: return null
    return if (start > 0 && minutes in stopMinutes) AuroraDeparture(start, minutes) else null
}

fun List<Setting>.auroraDeparture():AuroraDeparture? =
    parseAuroraDeparture(setting(AURORA_OWNER, AURORA_DEPARTURE))

private fun List<Workout>.expeditionRuns() = asSequence()
    .filter { it.id > 0 && it.status == "Finished" && it.ms >= MINUTE_MS }
    .distinctBy { it.id }

fun auroraMinutesPerStop(history:List<Workout>, asOf:Long):Int {
    val durations = history.expeditionRuns().filter { it.id < asOf }
        .sortedByDescending { it.id }.take(5).map { it.ms }.sorted().toList()
    if (durations.isEmpty()) return 5
    val lower = durations[(durations.size - 1) / 2]
    val upper = durations[durations.size / 2]
    val median = lower + (upper - lower) / 2
    return (median / (2.0 * MINUTE_MS)).roundToInt().coerceIn(stopMinutes)
}

fun auroraActiveMillis(history:List<Workout>, departure:AuroraDeparture, asOf:Long):Long {
    val cap = departure.minutesPerStop * MINUTE_MS * STOP_COUNT
    return history.expeditionRuns()
        .filter { it.id in departure.startedAt..asOf }
        .sumOf { it.ms.coerceAtMost(cap) }
        .coerceAtMost(cap)
}
