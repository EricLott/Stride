package run.companion

import kotlin.math.roundToInt

/** One runner-requested pace alert for the current workout. */
internal class PaceWatch {
    data class Alert(val episode: Long, val text: String)

    private var runId: Long? = null
    private var requestedLimit = 0
    private var limit: Int? = null
    private var slowSince: Long? = null
    private var previousSample: Long? = null
    private var alerted = false
    private var episode = 0L

    @Synchronized fun configure(enabled: Boolean, limitSecondsPerKm: Int, run: Live): String {
        if (!enabled) {
            runId = null
            limit = null
            return describe()
        }
        if (run.id <= 0 || run.status != "Running") return "Start or resume the run to set a pace alert."
        if (limitSecondsPerKm != 0 && limitSecondsPerKm !in 60..3600) {
            return "Use a pace from 1:00 to 60:00 per kilometer, or use the current pace."
        }
        if (runId == run.id && requestedLimit == limitSecondsPerKm) return describe()
        runId = run.id
        requestedLimit = limitSecondsPerKm
        limit = limitSecondsPerKm.takeIf { it > 0 }
        slowSince = null
        previousSample = null
        alerted = false
        due(run)
        return describe()
    }

    @Synchronized fun describe(): String {
        if (runId == null) return "Pace alert is off."
        val cutoff = limit ?: return "Pace alert is waiting for GPS pace. It will use your first pace plus 10%."
        return "Pace alert is on for this run above " + duration(cutoff * 1000L) + " per kilometer."
    }

    @Synchronized fun due(run: Live): Alert? {
        if (runId == null) return null
        if (run.id != runId) {
            runId = null
            return null
        }
        val pace = run.secondsPerKm
        if (run.status != "Running" || !run.gps.startsWith("GPS ±") || pace == null || !pace.isFinite() || pace <= 0) {
            slowSince = null
            previousSample = null
            return null
        }
        val last = previousSample
        if (last != null && run.ms - last !in 0L..15_000L) slowSince = null
        previousSample = run.ms
        val cutoff = limit
        if (cutoff == null) {
            if (pace in 60.0..3600.0) limit = (pace * 1.1).roundToInt()
            return null
        }
        if (pace <= cutoff) {
            slowSince = null
            alerted = false
            return null
        }
        val since = slowSince ?: run.ms.also { slowSince = it; episode++ }
        if (alerted || run.ms - since < 15_000L) return null
        return Alert(episode, "Your pace has slowed to " + duration(pace.roundToInt() * 1000L) + " per kilometer.")
    }

    @Synchronized fun delivered(deliveredEpisode: Long) {
        if (runId != null && slowSince != null && episode == deliveredEpisode) alerted = true
    }

    @Synchronized fun sample(run: Live, canSpeak: Boolean): String? {
        val alert = due(run) ?: return null
        if (!canSpeak) return null
        delivered(alert.episode)
        return alert.text
    }
}
