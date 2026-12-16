package run.companion

import java.util.Locale

internal const val JOURNAL_NOTE_LIMIT = 2000
internal const val RUN_LABEL_LIMIT = 60
internal val journalTags=listOf("Race","Workout","Recovery")
private val labelSpace = Regex("\\s+")

private fun tidyLabel(value:String) = value.trim().replace(labelSpace, " ")
private fun labelKey(value:String) = tidyLabel(value).lowercase(Locale.ROOT)

internal fun WorkoutJournalEntry.validatedJournal():WorkoutJournalEntry {
    require(runId > 0 && (exertion == null || exertion in 1..10))
    val clean = copy(note=note.trim(), shoe=tidyLabel(shoe), loopName=tidyLabel(loopName),title=tidyLabel(title))
    require(clean.title.length<=100 && (tag.isEmpty() || tag in journalTags))
    require(clean.note.length <= JOURNAL_NOTE_LIMIT && clean.shoe.length <= RUN_LABEL_LIMIT && clean.loopName.length <= RUN_LABEL_LIMIT)
    return clean
}

internal fun sessionLoad(activeMs:Long, exertion:Int?):Double? {
    if (activeMs < 0 || exertion == null || exertion !in 1..10) return null
    return activeMs / 60_000.0 * exertion
}

internal data class ShoeMileage(val shoe:String, val meters:Double, val runs:Int)

internal fun shoeMileage(history:List<Workout>, labels:List<RunLabels>):List<ShoeMileage> {
    val names = labels.associate { it.runId to tidyLabel(it.shoe) }
    val totals = linkedMapOf<String,ShoeMileage>()
    for (run in history.sortedByDescending { it.id }.distinctBy { it.id }) {
        if (run.status != "Finished" || !run.meters.isFinite() || run.meters < 0) continue
        val name = names[run.id].orEmpty()
        if (name.isEmpty()) continue
        val key = labelKey(name)
        val prior = totals[key] ?: ShoeMileage(name, 0.0, 0)
        totals[key] = prior.copy(meters=prior.meters+run.meters, runs=prior.runs+1)
    }
    return totals.values.sortedWith(compareByDescending<ShoeMileage> { it.meters }.thenBy { labelKey(it.shoe) })
}

internal fun priorNamedLoopRuns(run:Workout, loopName:String, history:List<Workout>, labels:List<RunLabels>):List<Workout> {
    val key = labelKey(loopName)
    if (key.isEmpty()) return emptyList()
    val matching = labels.asSequence().filter { labelKey(it.loopName) == key }.map { it.runId }.toSet()
    return history.asSequence().filter { it.id < run.id && it.status == "Finished" && it.id in matching }
        .distinctBy { it.id }.sortedByDescending { it.id }.toList()
}
