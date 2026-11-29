package id.huzro.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Kinds of moments in the living memory. */
enum class MomentKind(val label: String) {
    SEEN("Seen"), PLACE("Place"), MESSAGE("Message"), CALL("Call"), TASK("Task"), NOTE("Note"),
    HEALTH("Health/activity"), DEVICE("Device"), CLONE("Clone"), DIGEST("Daily summary"),
}

/** One life moment: what, when, where, with whom. No raw recordings; photos are only referenced (ref). */
data class Moment(
    val id: String,
    val at: Long,
    val kind: MomentKind,
    val title: String,
    val text: String = "",
    val people: List<String> = emptyList(),
    val place: String = "",
    val source: String = "",
    /** File reference (e.g. a content:// photo); the file stays in the owner's gallery. */
    val ref: String = "",
    val tags: List<String> = emptyList(),
) {
    fun toMap() = mapOf("id" to id, "at" to at, "k" to kind.name, "t" to title, "x" to text, "p" to people, "pl" to place, "s" to source, "r" to ref, "g" to tags)
    fun line(tz: TimeZone = TimeZone.getDefault()): String {
        val f = SimpleDateFormat("EEE dd/MM HH:mm", Locale.ENGLISH).apply { timeZone = tz }
        return "[${f.format(Date(at))}] ${kind.label}: $title" + (if (text.isNotBlank()) " — ${text.take(220)}" else "") +
            (if (place.isNotBlank()) " @ $place" else "") + (if (people.isNotEmpty()) " (with ${people.joinToString()})" else "")
    }
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): Moment? = runCatching {
            Moment(m["id"].toString(), (m["at"] as Number).toLong(), MomentKind.valueOf(m["k"].toString()), m["t"].toString(), m["x"]?.toString().orEmpty(),
                (m["p"] as? List<*>)?.map { it.toString() }.orEmpty(), m["pl"]?.toString().orEmpty(), m["s"]?.toString().orEmpty(),
                m["r"]?.toString().orEmpty(), (m["g"] as? List<*>)?.map { it.toString() }.orEmpty())
        }.getOrNull()
    }
}

/**
 * Living memory (lifelog): moments from the phone, glasses/camera, smartwatch, IoT devices, messages and tasks.
 * Secrets (OTP, PIN, cards, API keys) are filtered before saving. Stored locally with a retention limit.
 */
class LifeLog(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val max: Int = 30_000,
) {
    private val items = ArrayList<Moment>()
    private var counter = 0L
    private var tokCache = HashMap<String, Set<String>>()

    init {
        @Suppress("UNCHECKED_CAST")
        runCatching { (MiniJson.parse(read() ?: "[]") as List<Map<String, Any?>>).mapNotNull { Moment.fromMap(it) }.forEach { items += it } }
        items.sortBy { it.at }
        counter = items.size.toLong()
    }

    @Synchronized fun save() = write(toJson(items.takeLast(max).map { it.toMap() }))

    @Synchronized
    fun add(kind: MomentKind, title: String, text: String = "", people: List<String> = emptyList(), place: String = "",
            source: String = "", ref: String = "", tags: List<String> = emptyList(), at: Long = clock()): Moment? {
        val t = SecretFilter.redact(title.trim()).take(200)
        if (t.isBlank()) return null
        val x = if (SecretFilter.containsSecret(text)) "[filtered: contains a code/secret]" else SecretFilter.redact(text.trim()).take(1500)
        // Merge consecutive duplicates (e.g. an updated notification).
        items.lastOrNull()?.let { l -> if (l.kind == kind && l.title == t && l.text == x && at - l.at < 120_000) return l }
        val m = Moment("mo${clock()}-${++counter}", at, kind, t, x, people.map { it.take(60) }.distinct().take(8), place.take(120), source.take(80), ref.take(300), tags.take(8))
        items += m
        if (items.size > max + 500) { items.subList(0, items.size - max).clear(); tokCache.clear() }
        return m
    }

    /** Replace a moment's text (e.g. a photo description that just finished). Secrets are still filtered. */
    @Synchronized
    fun updateText(id: String, text: String): Boolean {
        val i = items.indexOfFirst { it.id == id }; if (i < 0) return false
        val x = if (SecretFilter.containsSecret(text)) return false else SecretFilter.redact(text.trim()).take(1500)
        items[i] = items[i].copy(text = x); tokCache.remove(id); return true
    }

    @Synchronized fun all(): List<Moment> = items.toList()
    @Synchronized fun recent(n: Int = 50): List<Moment> = items.takeLast(n).reversed()
    @Synchronized fun delete(id: String) = items.removeAll { it.id == id }.also { tokCache.remove(id) }
    @Synchronized fun forgetBefore(ts: Long): Int { val n = items.count { it.at < ts }; items.removeAll { it.at < ts }; tokCache.clear(); return n }
    @Synchronized fun forgetDay(day: String, tz: TimeZone = TimeZone.getDefault()): Int { val n = items.count { dayKey(it.at, tz) == day }; items.removeAll { dayKey(it.at, tz) == day }; return n }

    fun dayKey(ts: Long, tz: TimeZone = TimeZone.getDefault()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }.format(Date(ts))
    @Synchronized fun days(tz: TimeZone = TimeZone.getDefault()): List<String> = items.map { dayKey(it.at, tz) }.distinct().sortedDescending()
    @Synchronized fun day(day: String, tz: TimeZone = TimeZone.getDefault()): List<Moment> = items.filter { dayKey(it.at, tz) == day }

    private fun tokens(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.toSet()
    private fun tok(m: Moment) = tokCache.getOrPut(m.id) { tokens(m.title + " " + m.text + " " + m.people.joinToString(" ") + " " + m.place + " " + m.tags.joinToString(" ")) }

    /** Find relevant moments. Time words ("today", "yesterday", "last week") filter the date range. */
    @Synchronized
    fun search(query: String, limit: Int = 30, now: Long = clock(), tz: TimeZone = TimeZone.getDefault()): List<Moment> {
        val q = query.lowercase()
        val day = 86_400_000L
        val range: LongRange? = when {
            "today" in q || "so far today" in q || "hari ini" in q || "tadi" in q -> startOfDay(now, tz)..now
            "yesterday" in q || "kemarin" in q -> (startOfDay(now, tz) - day) until startOfDay(now, tz)
            "last week" in q || "this week" in q || "past week" in q || "minggu lalu" in q || "seminggu" in q -> (now - 7 * day)..now
            "last month" in q || "this month" in q || "past month" in q || "bulan lalu" in q || "sebulan" in q -> (now - 30 * day)..now
            else -> null
        }
        val qt = tokens(query) - setOf("today", "this", "yesterday", "last", "past", "week", "month", "day", "so", "far", "what", "who", "when", "where", "any", "anything", "that",
            "hari", "ini", "kemarin", "minggu", "lalu", "bulan", "tadi", "apa", "aja", "aku", "saya", "siapa", "kapan", "dimana", "mana", "itu")
        val pool = if (range != null) items.filter { it.at in range } else items
        if (qt.isEmpty()) return pool.takeLast(limit).reversed()
        return pool.map { it to (tok(it) intersect qt).size }.filter { it.second > 0 || range != null }
            .sortedWith(compareByDescending<Pair<Moment, Int>> { it.second }.thenByDescending { it.first.at })
            .take(limit).map { it.first }
    }

    private fun startOfDay(ts: Long, tz: TimeZone): Long {
        val c = java.util.Calendar.getInstance(tz).apply { timeInMillis = ts; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        return c.timeInMillis
    }
}

/** Query living memory and daily summaries. */
object LifeQA {
    const val SYSTEM = """
You are the owner\u2019s digital memory. Answer the owner\u2019s question ONLY from the given moments and memories.
State when (day/date/time) and the source if available. If it is not in the data, say honestly "not in my memory" — do not make it up.
Answer briefly, in English.
"""
    const val DIGEST = """
Summarize the owner\u2019s day from the moments: main activities, people contacted, appointments/tasks to follow up, important things seen.
At most 8 short bullets. Do not write codes/secrets. Do not make things up.
"""

    fun prompt(question: String, moments: List<Moment>, memories: List<String>): String = buildString {
        append("Question: ").append(question).append("\n\nMoments (newest first):\n")
        moments.take(40).forEach { append("- ").append(it.line()).append('\n') }
        if (memories.isNotEmpty()) { append("\nMemory:\n"); memories.take(10).forEach { append("- ").append(it).append('\n') } }
    }

    suspend fun ask(router: ModelRouter, question: String, log: LifeLog, memories: List<String>): String {
        val hits = log.search(question, 40)
        if (hits.isEmpty() && memories.isEmpty()) return "Not in my memory for that question."
        return router.complete(ModelRequest(SYSTEM.trim(), prompt(question, hits, memories), task = ModelTask.REASONING)).trim()
    }

    suspend fun digest(router: ModelRouter, day: List<Moment>): String {
        if (day.isEmpty()) return "No moments today yet."
        val body = day.filter { it.kind != MomentKind.DIGEST }.takeLast(150).joinToString("\n") { "- " + it.line() }
        return router.complete(ModelRequest(DIGEST.trim(), body, task = ModelTask.GENERAL)).trim()
    }
}
