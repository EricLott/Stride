package run.companion

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Access is granted for one conversation. No permission grants are stored in backups or prompts. */
internal data class CoachAccess(
    val training: Boolean = false, val nutrition: Boolean = false,
    val personal: Boolean = false, val calendar: Boolean = false, val headset: Boolean = true,
    val handsFree: Boolean = false
)

internal fun Live.metrics(): JSONObject {
    val result = JSONObject().put("status", status)
    if (id == 0L) return result
    result.put("activeSeconds", ms/1000).put("elapsedSecondsIncludingPauses", maxOf(ms,elapsedMs)/1000)
        .put("meters", meters.toInt()).put("gps", gps)
        .put("averagePace", pace(ms, meters))
    val current = secondsPerKm?.takeIf { status == "Running" && gps.startsWith("GPS ±") && it.isFinite() && it > 0 }
    return result.put("currentSecondsPerKm", current?.toInt() ?: JSONObject.NULL)
}

internal fun coachingBrief(history: List<Workout>, settings: List<Setting>, now: Instant, zone: ZoneId,
                           effort: Map<Long,Int?> = emptyMap()): JSONObject {
    val today = now.atZone(zone).toLocalDate()
    val finished = history.filter { it.status == "Finished" && it.id in 1..now.toEpochMilli() }.sortedByDescending { it.id }
    val recent = finished.take(8)
    val result = JSONObject().put("recent", JSONArray(recent.map {
        JSONObject().put("date", Instant.ofEpochMilli(it.id).atZone(zone).toLocalDate().toString())
            .put("meters", it.meters.toInt()).put("activeSec", it.ms/1000).put("manual",it.manual)
            .put("selfRatedEffortOutOf10",effort[it.id])
    }))
    fun week(daysAgo: Long): JSONObject {
        val from = today.minusDays(6 + daysAgo).atStartOfDay(zone).toInstant().toEpochMilli()
        val until = today.plusDays(1 - daysAgo).atStartOfDay(zone).toInstant().toEpochMilli()
        val runs = finished.filter { it.id in from until until }
        return JSONObject().put("minutes",runs.sumOf { it.ms } / 60000)
            .put("meters",runs.sumOf { it.meters }.toInt()).put("runs",runs.size)
            .put("effortRatings",JSONArray(runs.mapNotNull { effort[it.id] }))
    }
    result.put("lastSevenDays",week(0)).put("priorSevenDays",week(7))
    val periods = JSONObject()
    for (period in LogPeriod.values()) {
        val log = trainingLogPeriod(finished,period,today,now,zone)
        val target = settings.goals(period)
        periods.put(period.name, JSONObject().put("completedRuns",log.runs.size).put("meters",log.totalMeters.toInt())
            .put("minutes",log.activeMs/60000).put("targetKm",target.km).put("targetMinutes",target.minutes)
            .put("targetRuns",target.frequency))
    }
    result.put("progress",periods)
    result.put("goal",settings.setting("All","Goal").take(600)).put("plan",settings.setting("All","Plan").take(600))
    RunPlan.parse(settings.setting("training","runCalendar"))?.let { plan ->
        result.put("calendar",JSONObject().put("minutes",plan.minutes)
            .put("dates",JSONArray(plan.dates().filter { it >= today }.take(7).map { it.toString() })))
    }
    settings.raceTraining()?.let { result.put("raceTraining",it.summary(finished,today)) }
    return result
}

internal suspend fun Store.goalBrief(profile: String): JSONObject {
    val goals = coachGoals().first().take(12)
    val entries = recentCheckIns(16).first().filter { entry -> goals.any { it.id == entry.goalId } }
    return JSONObject().put("goals", JSONArray(goals.map {
        JSONObject().put("id",it.id).put("goal",it.title).put("next",it.nextStep)
            .put("done",it.done).put("skipped",it.skipped)
    })).put("checkIns", JSONArray(entries.map {
        JSONObject().put("goalId",it.goalId).put("tried",it.priorStep).put("done",it.completed)
            .put("note",it.note).put("date",Instant.ofEpochMilli(it.atMs).atZone(ZoneId.systemDefault()).toLocalDate().toString())
    })).put("approvedMemories", JSONArray(memories(profile).first().take(12).map { it.text }))
}

internal suspend fun Store.mealBrief(day: LocalDate, zone: ZoneId): JSONObject {
    val meals = mealsBetween(day.atStartOfDay(zone).toInstant().toEpochMilli(),
        day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()).first()
    val time = DateTimeFormatter.ofPattern("HH:mm")
    return JSONObject().put("localDate",day.toString()).put("loggedMeals",meals.size)
        .put("meals",JSONArray(meals.take(20).map {
            JSONObject().put("time",time.format(Instant.ofEpochMilli(it.atMs).atZone(zone)))
                .put("food",it.food).put("portion",it.portion).put("estimatedKcal",it.kcal)
                .put("estimatedProteinGrams",it.proteinGrams)
        })).put("estimatedKcalTotal",meals.mapNotNull { it.kcal }.takeIf { it.isNotEmpty() }?.sum())
        .put("kcalCoverage",meals.count { it.kcal != null })
        .put("estimatedProteinGramsTotal",meals.mapNotNull { it.proteinGrams }.takeIf { it.isNotEmpty() }?.sum())
        .put("proteinCoverage",meals.count { it.proteinGrams != null })
}

internal suspend fun Store.coachContext(profile: String, access: CoachAccess, live: Live): JSONObject {
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val settings = settings().first()
    require(settings.setting("App","profile","River") == profile)
    val result = JSONObject().put("localTime",now.atZone(zone).toString()).put("profile",settings.persona(profile).name)
        .put("tone",settings.dial(profile,Dial.Tone)).put("chattiness",settings.dial(profile,Dial.Chattiness))
    if (access.training) {
        val ratings = journalLabels().first().associate { it.runId to it.exertion }
        result.put("workout",live.metrics()).put("training",coachingBrief(history().first(),settings,now,zone,ratings))
    }
    if (access.personal) result.put("personal",goalBrief(profile))
        .put("profileNotes",settings.setting(profile,"Memory").take(600))
        .put("preferences",settings.setting(profile,"Instructions").take(600))
    if (access.nutrition) result.put("foodToday",mealBrief(now.atZone(zone).toLocalDate(),zone))
    return result
}

internal fun availableSlots(start: Long, end: Long, busy: List<Pair<Long,Long>>, minutes: Int): List<Pair<Long,Long>> {
    require(minutes in 5..240)
    var cursor = start
    val free = mutableListOf<Pair<Long,Long>>()
    for ((from,to) in busy.sortedBy { it.first } + (end to end)) {
        if (cursor >= end) break
        if (to <= cursor) continue
        val until = minOf(end,from)
        if (until - cursor >= minutes*60000L) free.add(cursor to until)
        cursor = maxOf(cursor,to)
    }
    return free
}

// Restrict Android's broad calendar permission to opaque availability intervals.
internal suspend fun Context.freeTime(day: LocalDate, minutes: Int): JSONObject = withContext(Dispatchers.IO) {
    require(checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
        "Calendar access is off. Start a new conversation to opt in."
    }
    val zone = ZoneId.systemDefault()
    val from = maxOf(System.currentTimeMillis(), day.atTime(7,0).atZone(zone).toInstant().toEpochMilli())
    val to = day.atTime(22,0).atZone(zone).toInstant().toEpochMilli()
    val busy = mutableListOf<Pair<Long,Long>>()
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(uri,from)
    ContentUris.appendId(uri,to)
    if (from < to) {
        val columns = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END)
        val filter = "visible=1 AND (availability IS NULL OR availability!=?) AND (eventStatus IS NULL OR eventStatus!=?)"
        val args = arrayOf(CalendarContract.Events.AVAILABILITY_FREE.toString(),CalendarContract.Events.STATUS_CANCELED.toString())
        val cursor = contentResolver.query(uri.build(),columns,filter,args,null)
            ?: error("Calendar unavailable")
        cursor.use {
            while (it.moveToNext()) busy.add(it.getLong(0) to it.getLong(1))
        }
    }
    val format = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
    val slots = availableSlots(from,to,busy,minutes).take(8).map { (a,b) ->
        format.format(Instant.ofEpochMilli(a)) + "–" + format.format(Instant.ofEpochMilli(b))
    }
    JSONObject().put("day",day.toString()).put("availableBetween07And22",JSONArray(slots))
        .put("scope","Visible Android calendars only. Confirm before committing.")
}
