package com.pocketagent.app.agent

import com.pocketagent.app.data.AppJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter

/**
 * v1.4 batch 3: scheduled tasks — a prompt for a project that runs at a time (once / daily at HH:MM / every N hours /
 * weekly on a day at HH:MM) through WorkManager into the existing background-run queue. Times are wall-clock times in
 * the task's own time zone ([ScheduledTask.zone], the device's zone when it was created), so a daily 09:00 stays 09:00
 * across DST changes; "every N hours" counts real hours. Pure except [ScheduleStore].
 */
@Serializable
data class ScheduledTask(
    val id: String,
    val prompt: String,
    val project: String,
    /** once | daily | hours | weekly */
    val kind: String,
    /** once: the moment (epoch ms) */
    val atMillis: Long = 0,
    val hour: Int = 9,
    val minute: Int = 0,
    /** hours: every N hours (1–168), counted from [anchorMillis] */
    val everyHours: Int = 0,
    /** weekly: ISO day of week, 1 = Monday … 7 = Sunday */
    val dayOfWeek: Int = 1,
    val zone: String = "UTC",
    val mode: String = "agent",
    val enabled: Boolean = true,
    val requiresCharging: Boolean = false,
    /** true = only on Wi-Fi / unmetered networks */
    val unmeteredOnly: Boolean = false,
    val createdAt: Long = 0,
    val anchorMillis: Long = 0,
    val lastRunAt: Long = 0,
    val nextRunAt: Long = 0,
    val lastChatId: Long? = null,
    val log: List<ScheduleLog> = emptyList(),
    /** "user" or "agent" (created with the schedule_task tool) */
    val createdBy: String = "user",
)

@Serializable
data class ScheduleLog(val at: Long, val ok: Boolean, val text: String, val chatId: Long? = null)

object Schedules {
    const val ONCE = "once"; const val DAILY = "daily"; const val HOURS = "hours"; const val WEEKLY = "weekly"
    val KINDS = listOf(ONCE, DAILY, HOURS, WEEKLY)
    const val MAX_LOG = 20
    const val MAX_PROMPT = 8000

    fun zoneOf(t: ScheduledTask): ZoneId = runCatching { ZoneId.of(t.zone) }.getOrDefault(ZoneOffset.UTC)

    /** The wall-clock time on [date] in [zone]: a time inside a DST gap moves forward by the gap, an overlap takes the earlier offset. */
    private fun at(date: LocalDate, hour: Int, minute: Int, zone: ZoneId): ZonedDateTime =
        ZonedDateTime.ofLocal(LocalDateTime.of(date, LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))), zone, null)

    /**
     * The first run strictly after [after] (epoch ms), or null when there is none (a past one-off, a disabled task, bad values).
     */
    fun next(t: ScheduledTask, after: Long): Long? {
        if (!t.enabled || validate(t) != null) return null
        val zone = zoneOf(t)
        val now = Instant.ofEpochMilli(after)
        return when (t.kind) {
            ONCE -> t.atMillis.takeIf { it > after }
            DAILY -> {
                var d = now.atZone(zone).toLocalDate()
                var c = at(d, t.hour, t.minute, zone)
                while (!c.toInstant().isAfter(now)) { d = d.plusDays(1); c = at(d, t.hour, t.minute, zone) }
                c.toInstant().toEpochMilli()
            }
            WEEKLY -> {
                val dow = DayOfWeek.of(t.dayOfWeek.coerceIn(1, 7))
                var d = now.atZone(zone).toLocalDate()
                while (d.dayOfWeek != dow) d = d.plusDays(1)
                var c = at(d, t.hour, t.minute, zone)
                if (!c.toInstant().isAfter(now)) c = at(d.plusWeeks(1), t.hour, t.minute, zone)
                c.toInstant().toEpochMilli()
            }
            HOURS -> {
                val step = t.everyHours * 3_600_000L
                val anchor = if (t.anchorMillis > 0) t.anchorMillis else t.createdAt
                if (after < anchor) anchor else anchor + ((after - anchor) / step + 1) * step
            }
            else -> null
        }
    }

    /** null = valid, else a reason (English, for the model and logs). */
    fun validate(t: ScheduledTask): String? = when {
        t.prompt.isBlank() -> "prompt is empty"
        t.prompt.length > MAX_PROMPT -> "prompt is longer than $MAX_PROMPT characters"
        t.project.isBlank() -> "project is required"
        t.kind !in KINDS -> "schedule must be once, daily, every_hours or weekly"
        t.kind == ONCE && t.atMillis <= 0 -> "once needs a date and time"
        (t.kind == DAILY || t.kind == WEEKLY) && (t.hour !in 0..23 || t.minute !in 0..59) -> "time must be HH:MM (00:00–23:59)"
        t.kind == WEEKLY && t.dayOfWeek !in 1..7 -> "weekday must be mon…sun"
        t.kind == HOURS && t.everyHours !in 1..168 -> "every_hours must be 1–168"
        runCatching { ZoneId.of(t.zone) }.isFailure -> "unknown time zone ${t.zone}"
        t.mode !in setOf("agent", "plan", "ask") -> "mode must be agent, plan or ask"
        else -> null
    }

    private val faDigits = "۰۱۲۳۴۵۶۷۸۹"
    fun faNum(s: String) = s.map { c -> if (c in '0'..'9') faDigits[c - '0'] else c }.joinToString("")
    private fun hm(h: Int, m: Int) = "%02d:%02d".format(h, m)
    private val faDays = listOf("دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه", "شنبه", "یکشنبه")
    private val enDays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    /** One plain line: «هر روز ساعت ۰۹:۰۰», "Every 6 hours", «یک بار، ۱۴۰۵/…» (dates in the Gregorian calendar, local zone). */
    fun describe(t: ScheduledTask, fa: Boolean): String {
        val zoneTag = if (t.zone != java.util.TimeZone.getDefault().id) " (${t.zone})" else ""
        return when (t.kind) {
            ONCE -> {
                val z = Instant.ofEpochMilli(t.atMillis).atZone(zoneOf(t))
                val s = z.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                if (fa) "یک بار، ${faNum(s)}$zoneTag" else "Once, $s$zoneTag"
            }
            DAILY -> if (fa) "هر روز ساعت ${faNum(hm(t.hour, t.minute))}$zoneTag" else "Every day at ${hm(t.hour, t.minute)}$zoneTag"
            HOURS -> if (fa) "هر ${faNum(t.everyHours.toString())} ساعت" else if (t.everyHours == 1) "Every hour" else "Every ${t.everyHours} hours"
            WEEKLY -> {
                val d = t.dayOfWeek.coerceIn(1, 7) - 1
                if (fa) "هر ${faDays[d]} ساعت ${faNum(hm(t.hour, t.minute))}$zoneTag" else "Every ${enDays[d]} at ${hm(t.hour, t.minute)}$zoneTag"
            }
            else -> t.kind
        }
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.trim()?.toBooleanStrictOrNull() }

    fun parseTime(s: String?): Pair<Int, Int>? {
        val m = Regex("^(\\d{1,2})[:.](\\d{2})$").find(s?.trim() ?: return null) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h in 0..23 && mi in 0..59) h to mi else null
    }

    fun parseWeekday(s: String?): Int? {
        val k = s?.trim()?.lowercase() ?: return null
        k.toIntOrNull()?.let { return it.takeIf { d -> d in 1..7 } }
        val en = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
        en.indexOfFirst { k.startsWith(it) }.takeIf { it >= 0 }?.let { return it + 1 }
        faDays.indexOfFirst { k == it || k == it.replace("\u200c", "") || k == it.replace("\u200c", " ") }.takeIf { it >= 0 }?.let { return it + 1 }
        return null
    }

    /**
     * schedule_task arguments → task (not saved) or an error for the model. `schedule`: once | daily | every_hours | weekly;
     * `time` HH:MM; `date` YYYY-MM-DD (once; today/tomorrow by time when missing); `every_hours`; `weekday` mon…sun;
     * `mode` agent | plan | ask; `wifi_only`, `charging_only`. Times are in [zone].
     */
    fun fromToolArgs(argsJson: String, project: String, zone: ZoneId, now: Long, id: String): Pair<ScheduledTask?, String?> {
        val a = runCatching { AppJson.parseToJsonElement(argsJson.ifBlank { "{}" }).jsonObject }.getOrNull() ?: return null to "arguments must be a JSON object"
        val prompt = a.s("prompt") ?: return null to "prompt is required: the full instruction the background agent will get (it cannot see this chat)"
        val kind = when (a.s("schedule")?.lowercase()) {
            "once", "one_time", "onetime" -> ONCE; "daily", "every_day" -> DAILY; "every_hours", "hours", "hourly", "interval" -> HOURS; "weekly", "every_week" -> WEEKLY
            null -> return null to "schedule is required: once | daily | every_hours | weekly"
            else -> return null to "schedule must be once, daily, every_hours or weekly"
        }
        val time = a.s("time")
        val hm = parseTime(time)
        if ((kind == DAILY || kind == WEEKLY || kind == ONCE) && hm == null) return null to "time is required as HH:MM (24h, ${zone.id})"
        var at = 0L
        if (kind == ONCE) {
            val date = a.s("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: return null to "date must be YYYY-MM-DD" }
            val nowZ = Instant.ofEpochMilli(now).atZone(zone)
            var c = at(date ?: nowZ.toLocalDate(), hm!!.first, hm.second, zone)
            if (date == null && !c.toInstant().isAfter(nowZ.toInstant())) c = at(nowZ.toLocalDate().plusDays(1), hm.first, hm.second, zone)
            if (!c.toInstant().isAfter(nowZ.toInstant())) return null to "that time is already past (${c.toLocalDateTime()} ${zone.id})"
            at = c.toInstant().toEpochMilli()
        }
        val wd = if (kind == WEEKLY) (parseWeekday(a.s("weekday")) ?: return null to "weekday is required for weekly: mon…sun") else 1
        val every = if (kind == HOURS) (a.i("every_hours") ?: return null to "every_hours is required (1-168)") else 0
        val t = ScheduledTask(id = id, prompt = prompt, project = project, kind = kind, atMillis = at, hour = hm?.first ?: 0, minute = hm?.second ?: 0,
            everyHours = every, dayOfWeek = wd, zone = zone.id, mode = (a.s("mode") ?: "agent").lowercase(), createdAt = now, anchorMillis = now,
            unmeteredOnly = a.b("wifi_only") ?: false, requiresCharging = a.b("charging_only") ?: false, createdBy = "agent")
        validate(t)?.let { return null to it }
        return t.copy(nextRunAt = next(t, now) ?: 0) to null
    }

    /** The approval card: "Why: <plain sentence>" big, the prompt behind details. */
    fun approvalMessage(t: ScheduledTask, fa: Boolean): String {
        val why = if (fa) "ایجنت می‌خواد یه کار زمان‌بندی‌شده بسازه: ${describe(t, fa)}، در پروژهٔ «${t.project}». هر بار در پس‌زمینه اجرا می‌شه و وقتی تموم شد خبرت می‌کنه."
            else "The agent wants to schedule a task: ${describe(t, fa)}, in project “${t.project}”. Each run happens in the background and notifies you when it is done."
        return "Why: $why\n\n" + t.prompt.take(4000)
    }

    fun withLog(t: ScheduledTask, entry: ScheduleLog): ScheduledTask = t.copy(log = (t.log + entry).takeLast(MAX_LOG))

    /** After a run at [ranAt]: the next run (recurring) or disabled (a one-off). */
    fun afterRun(t: ScheduledTask, ranAt: Long, entry: ScheduleLog): ScheduledTask {
        val logged = withLog(t, entry).copy(lastRunAt = ranAt, lastChatId = entry.chatId ?: t.lastChatId)
        return if (t.kind == ONCE) logged.copy(enabled = false, nextRunAt = 0) else logged.copy(nextRunAt = next(logged, ranAt) ?: 0)
    }

    fun newId(now: Long, n: Int) = "s" + now.toString(36) + n.toString(36)
}

/** All scheduled tasks (`filesDir/schedules.json`, atomic writes). [tasks] for the UI. */
class ScheduleStore(private val file: File) {
    private val ser = ListSerializer(ScheduledTask.serializer())
    private val lock = Any()
    private val _tasks = MutableStateFlow(read())
    val tasks: StateFlow<List<ScheduledTask>> = _tasks

    private fun read(): List<ScheduledTask> = runCatching { AppJson.decodeFromString(ser, file.readText()) }.getOrNull() ?: emptyList()

    fun all(): List<ScheduledTask> = _tasks.value
    fun get(id: String): ScheduledTask? = _tasks.value.firstOrNull { it.id == id }

    fun put(t: ScheduledTask) = synchronized(lock) { write(_tasks.value.filter { it.id != t.id } + t) }
    fun update(id: String, f: (ScheduledTask) -> ScheduledTask): ScheduledTask? = synchronized(lock) {
        val cur = get(id) ?: return null
        val n = f(cur); write(_tasks.value.map { if (it.id == id) n else it }); n
    }
    fun remove(id: String) = synchronized(lock) { write(_tasks.value.filter { it.id != id }) }

    private fun write(list: List<ScheduledTask>) {
        file.parentFile?.mkdirs()
        com.pocketagent.app.util.AtomicFiles.writeText(file, AppJson.encodeToString(ser, list))
        _tasks.value = list
    }
}
