package id.huzro.app

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Local schedules on the phone (no VPS): reminders or agent tasks at a given time / recurring. */
data class LocalSchedule(
    val id: Int,
    val task: String,
    val nextAt: Long,
    /** 0 = run once. */
    val everyMs: Long = 0,
    /** true = reminder notification only, does not run the agent. */
    val notifyOnly: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    /** Extra condition (e.g. "while charging", "while online", "battery > 50", "while the phone is idle"). */
    val cond: String = "",
)

object LocalSchedules {
    private const val PREF = "local_schedules"
    private const val MIN_EVERY = 5 * 60_000L

    @Synchronized
    fun all(app: HuzroApp): List<LocalSchedule> = runCatching {
        val arr = JSONArray(app.prefs().getString(PREF, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LocalSchedule(o.getInt("id"), o.getString("task"), o.getLong("next"), o.optLong("every"), o.optBoolean("notify"), o.optLong("created"), o.optString("cond"))
        }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun save(app: HuzroApp, list: List<LocalSchedule>) {
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().put("id", s.id).put("task", s.task).put("next", s.nextAt).put("every", s.everyMs)
                .put("notify", s.notifyOnly).put("created", s.createdAt).put("cond", s.cond))
        }
        app.prefs().edit().putString(PREF, arr.toString()).apply()
    }

    /** Time: "+30m", "+2h", "+1d", "HH:mm" (next occurrence), or "yyyy-MM-dd HH:mm". */
    fun parseAt(text: String, now: Long = System.currentTimeMillis()): Long? {
        val t = text.trim().lowercase(Locale.ROOT)
        Regex("^\\+?(\\d{1,4})\\s*(s|dtk|detik|m|mnt|menit|min|h|j|jam|hour|d|hari|day)$").find(t)?.let { m ->
            val n = m.groupValues[1].toLong()
            val ms = when (m.groupValues[2]) {
                "s", "dtk", "detik" -> 1_000L; "m", "mnt", "menit", "min" -> 60_000L
                "h", "j", "jam", "hour" -> 3_600_000L; else -> 86_400_000L
            }
            return now + n * ms
        }
        Regex("^(\\d{1,2})[:.](\\d{2})$").find(t)?.let { m ->
            val c = Calendar.getInstance().apply {
                timeInMillis = now; set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt()); set(Calendar.MINUTE, m.groupValues[2].toInt())
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            if (m.groupValues[1].toInt() > 23 || m.groupValues[2].toInt() > 59) return null
            if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
            return c.timeInMillis
        }
        for (f in listOf("yyyy-MM-dd HH:mm", "dd/MM/yyyy HH:mm", "yyyy-MM-dd'T'HH:mm")) {
            runCatching { SimpleDateFormat(f, Locale.ROOT).apply { isLenient = false }.parse(text.trim())?.time }.getOrNull()?.let { return it }
        }
        return null
    }

    /** Interval: "30m", "2h", "1d", "harian/daily", "per jam/hourly". */
    fun parseEvery(text: String): Long? {
        val t = text.trim().lowercase(Locale.ROOT)
        if (t.isBlank()) return 0
        if (t in setOf("daily", "harian", "setiap hari", "tiap hari")) return 86_400_000L
        if (t in setOf("hourly", "per jam", "tiap jam")) return 3_600_000L
        val ms = parseAt("+$t", 0) ?: return null
        return ms.coerceAtLeast(MIN_EVERY)
    }

    fun add(app: HuzroApp, task: String, at: Long, everyMs: Long, notifyOnly: Boolean, cond: String = ""): LocalSchedule {
        val list = all(app)
        val s = LocalSchedule((list.maxOfOrNull { it.id } ?: 0) + 1, task.trim().take(500), at, everyMs, notifyOnly, cond = cond.trim())
        save(app, list + s)
        return s
    }

    fun cancel(app: HuzroApp, id: Int): Boolean {
        val list = all(app)
        if (list.none { it.id == id }) return false
        save(app, list.filterNot { it.id == id }); return true
    }

    /** Called by the KeepAliveService scheduler every 15 seconds. */
    fun tick(app: HuzroApp, now: Long = System.currentTimeMillis()) {
        val list = all(app)
        val due0 = list.filter { it.nextAt <= now }
        if (due0.isEmpty()) return
        val b = app.battery()
        // Condition not met yet -> postpone 1 minute (check again), not discarded.
        val waiting = due0.filter { s -> s.cond.isNotBlank() && !id.huzro.core.Condition.parse(s.cond)
            .met(app.online(), b?.second == true, b?.first, idleMinutes(), { gid -> Engines.goalStore.get(gid)?.state }) }
        val due = due0 - waiting.toSet()
        val keep = (list.filterNot { d -> due0.any { it.id == d.id } } + waiting.map { it.copy(nextAt = now + 60_000) }).toMutableList()
        due.forEach { s ->
            if (s.notifyOnly) Notify.info(app, tr("reminder"), s.task)
            else TaskQueue.submit(s.task, "jadwal-lokal")
            if (s.everyMs > 0) {
                var next = s.nextAt
                while (next <= now) next += s.everyMs // skip runs missed while the phone was off, without piling up
                keep += s.copy(nextAt = next)
            }
        }
        save(app, keep)
    }

    /** Minutes since the owner's last touch (estimated from accessibility). */
    private fun idleMinutes(): Long {
        val last = HuzroAccessibilityService.instance?.lastEventAt ?: return 0
        return (android.os.SystemClock.uptimeMillis() - last) / 60_000
    }

    fun describe(s: LocalSchedule): String {
        val f = SimpleDateFormat("EEE dd/MM HH:mm", Locale("id", "ID"))
        val every = when {
            s.everyMs == 0L -> "sekali"
            s.everyMs % 86_400_000L == 0L -> "every ${s.everyMs / 86_400_000L} days"
            s.everyMs % 3_600_000L == 0L -> "every ${s.everyMs / 3_600_000L} hours"
            else -> "every ${s.everyMs / 60_000L} min"
        }
        return "#${s.id} ${f.format(s.nextAt)} ($every)${if (s.notifyOnly) " pengingat" else" tugas"}" +
            (if (s.cond.isNotBlank()) " [syarat: ${id.huzro.core.Condition.parse(s.cond).describe()}]" else "") + ": ${s.task}"
    }
}
