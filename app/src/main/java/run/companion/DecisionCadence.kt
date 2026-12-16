package run.companion

/** A successful hold is a healthy response and restores the configured cadence. */
internal class DecisionCadence {
    private var failures=0
    fun delayMillis(seconds:Int):Long =
        (seconds.coerceIn(1,60)*1000L*(1L shl failures)).coerceAtMost(60_000L)
    fun failed(){failures=(failures+1).coerceAtMost(6)}
    fun succeeded(){failures=0}
}
