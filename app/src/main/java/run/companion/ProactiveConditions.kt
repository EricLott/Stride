package run.companion

import android.location.Location
import android.os.SystemClock
import org.json.JSONObject
import kotlin.math.floor

// Do not retain a fix or pass coordinates to the coach. Loss of signal is not a stop.
internal fun proactiveSpeed(fix: Location?): Double? {
    if (fix == null || !fix.hasAccuracy() || fix.accuracy !in 0f..10f ||
        !fix.hasSpeed() || !fix.hasSpeedAccuracy() || fix.speedAccuracyMetersPerSecond !in 0f..0.5f ||
        SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos !in 0L..3_000_000_000L) return null
    return fix.speed.toDouble().takeIf { it in 0.0..12.0 }
}

/** Evidence from independent samples. Tracker filters jumps and only adds segments of at least 3 m. */
internal class ProactiveMotion {
    private var movingSince: Long? = null
    private var stoppedSince: Long? = null
    private var lastGain = 0L
    var moving: Boolean? = null
        private set

    fun reset() {
        movingSince = null
        stoppedSince = null
        moving = null
    }

    fun observe(previous: Live, run: Live, speed: Double?) {
        val gain = run.meters - previous.meters
        val dt = run.ms - previous.ms
        if (dt <= 0 || gain !in 0.0..(dt * 0.012 + 3) || run.gps == "GPS disabled") {
            reset()
            return
        }
        if (speed != null && speed <= 0.35 && gain < 3) {
            movingSince = null
            val since = stoppedSince ?: run.ms.also { stoppedSince = it }
            moving = if (run.ms - since >= 9000) false else null
            return
        }
        stoppedSince = null
        if (!run.hasPace() || (speed != null && speed < 0.8)) {
            movingSince = null
            moving = null
            return
        }
        // Low-speed walkers can have an empty sample between two accepted fixes.
        if (gain >= 3.0) {
            val since = movingSince ?: previous.ms.also { movingSince = it }
            lastGain = run.ms
            moving = if (since < previous.ms && run.ms - since >= 4000) true else null
        } else if (run.ms - lastGain > 6000) {
            movingSince = null
            moving = null
        }
    }
}

internal fun Live.hasPace() = gps.startsWith("GPS ±") && secondsPerKm?.let { it in 60.0..3600.0 } == true

internal enum class ProactiveMetric {
    STARTS_MOVING, STOPS_MOVING, FASTER, SLOWER, INSIDE_PACE, OUTSIDE_PACE,
    AVERAGE_FASTER, AVERAGE_SLOWER, AVERAGE_INSIDE_PACE, AVERAGE_OUTSIDE_PACE,
    DISTANCE, ACTIVE_TIME, ELAPSED_TIME, PERCENT;

    val motion get() = this == STARTS_MOVING || this == STOPS_MOVING
    val total get() = this == DISTANCE || this == ACTIVE_TIME || this == ELAPSED_TIME || this == PERCENT
    val pace get() = !motion && !total
    val average get() = name.startsWith("AVERAGE_")
    val range get() = name.endsWith("_PACE")
}

internal data class ProactiveCondition(val metric: ProactiveMetric, val value: Int = 0, val upper: Int = 0) {
    val step: Double get() = if (metric == ProactiveMetric.PERCENT) upper * value / 100.0 else value.toDouble()

    private fun measurement(run: Live) = when (metric) {
        ProactiveMetric.ACTIVE_TIME -> run.ms / 1000.0
        ProactiveMetric.ELAPSED_TIME -> maxOf(run.elapsedMs,run.ms) / 1000.0
        else -> run.meters
    }

    fun nextStep(run: Live) = floor(measurement(run) / step).toInt() + 1

    // null means no current evidence. It must not rearm an already spoken episode.
    fun matches(run: Live, moving: Boolean?, multiple: Int): Boolean? {
        if (metric.total) return measurement(run) >= step * multiple
        if (metric.motion) {
            if (run.gps == "GPS disabled" || (moving == true && !run.hasPace())) return null
            return moving?.let { it == (metric == ProactiveMetric.STARTS_MOVING) }
        }
        if (!run.hasPace() || moving == false) return null
        val pace = if (metric.average) {
            if (run.meters < 50 || run.ms <= 0) return null
            run.ms / run.meters
        } else run.secondsPerKm!!
        return when (metric) {
            ProactiveMetric.FASTER, ProactiveMetric.AVERAGE_FASTER -> pace < value
            ProactiveMetric.SLOWER, ProactiveMetric.AVERAGE_SLOWER -> pace > value
            ProactiveMetric.INSIDE_PACE, ProactiveMetric.AVERAGE_INSIDE_PACE -> pace in value.toDouble()..upper.toDouble()
            ProactiveMetric.OUTSIDE_PACE, ProactiveMetric.AVERAGE_OUTSIDE_PACE -> pace !in value.toDouble()..upper.toDouble()
            else -> error("Unknown pace rule.")
        }
    }

    fun describe(multiple: Int = 1): String = when (metric) {
        ProactiveMetric.STARTS_MOVING -> "you started moving"
        ProactiveMetric.STOPS_MOVING -> "you stopped moving"
        ProactiveMetric.ACTIVE_TIME -> "you reached ${duration(value * multiple * 1000L)} of active time"
        ProactiveMetric.ELAPSED_TIME -> "you reached ${duration(value * multiple * 1000L)} including pauses"
        ProactiveMetric.DISTANCE -> "you reached ${value * multiple} meters"
        ProactiveMetric.PERCENT -> "you reached ${value * multiple}% of $upper meters"
        else -> {
            val pace = if (metric.average) "your average pace" else "your pace"
            val how = when (metric) {
                ProactiveMetric.FASTER, ProactiveMetric.AVERAGE_FASTER -> "faster than"
                ProactiveMetric.SLOWER, ProactiveMetric.AVERAGE_SLOWER -> "slower than"
                ProactiveMetric.INSIDE_PACE, ProactiveMetric.AVERAGE_INSIDE_PACE -> "inside"
                else -> "outside"
            }
            val range = if (metric.range) " to ${timeLabel(upper.toDouble())}" else ""
            "$pace is $how ${timeLabel(value.toDouble())}$range per kilometer"
        }
    }

    companion object {
        fun parse(args: JSONObject, suffix: String = ""): ProactiveCondition {
            val metric = requireNotNull(ProactiveMetric.values().find {
                it.name.lowercase() == args.opt("condition$suffix")
            }) { "Choose a supported alert condition." }
            fun number(key: String, needed: Boolean): Int {
                val field = key + suffix
                if (needed) return requireNotNull(args.opt(field) as? Int) { "Ask for $field." }
                require(!args.has(field)) { "Omit $field for this condition." }
                return 0
            }
            val value = number("value", !metric.motion)
            val upper = number("upper",metric.range || metric == ProactiveMetric.PERCENT)
            when (metric) {
                ProactiveMetric.DISTANCE -> require(value in 1..1_000_000) { "Use 1 to 1000000 meters." }
                ProactiveMetric.ACTIVE_TIME, ProactiveMetric.ELAPSED_TIME ->
                    require(value in 1..86400) { "Use 1 to 86400 seconds." }
                ProactiveMetric.PERCENT -> require(value in 1..100 && upper in 1..1_000_000) {
                    "Use 1 to 100 percent and a target distance in meters."
                }
                else -> if (metric.pace) require(value in 60..3600 && (!metric.range || upper in value+1..3600)) {
                    "Use 60 to 3600 seconds per km, fastest first."
                }
            }
            return ProactiveCondition(metric,value,upper)
        }
    }
}
