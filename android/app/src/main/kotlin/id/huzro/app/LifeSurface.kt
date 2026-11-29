package id.huzro.app

import id.huzro.core.*
import java.util.Calendar

/**
 * Living memory in the app: record moments manually, ask your memory, and automatic daily summaries.
 * All from your own data; secrets (OTP/PIN/cards/keys) are filtered out by LifeLog.
 */
object LifeSurface {
    // "catat: ..." / "ingat momen ..." -> manual moment. "tanya ingatan ..." / "aku ... kapan/siapa/dimana" -> answer from the lifelog.
    private val NOTE = Regex("(?i)^\\s*(?:catat|note|ingat momen|simpan momen)\\s*[:\\-]?\\s*(.+)$", RegexOption.DOT_MATCHES_ALL)
    private val ASK = Regex("(?i)^\\s*(?:ingatanku|tanya ingatan|ingatan)\\s*[:\\-]?\\s*(.+)$", RegexOption.DOT_MATCHES_ALL)
    private val ASK_IMPLICIT = Regex("(?i)\\b(kapan|siapa|di ?mana|dimana)\\b.*\\b(aku|saya|kemarin|tadi|minggu lalu|terakhir)\\b|\\b(aku|saya)\\b.*\\b(ketemu|janji|bilang|pergi|beli|lihat)\\b.*\\?")

    /** null = not a living-memory command. */
    suspend fun handle(app: HuzroApp, goal: String): String? {
        val g = goal.trim()
        NOTE.matchEntire(g)?.let { m ->
            val mm = app.lifelog.add(MomentKind.NOTE, m.groupValues[1].trim(), source = "you", people = Engines.graph.peopleIn(m.groupValues[1]))
                ?: return "Not noted (empty or contains secrets)."
            app.markLifelog(); app.flushLifelog()
            return "Noted to memory: ${mm.title}"
        }
        // Only capture clear memory questions ("ingatanku ...") so ordinary tasks are not hijacked.
        // Implicit questions ("aku kemarin ketemu siapa?") only when they end with a question mark and contain no action verb.
        val q = ASK.matchEntire(g)?.groupValues?.get(1)?.trim()
            ?: (if (g.endsWith("?") && ASK_IMPLICIT.containsMatchIn(g) && !Regex("(?i)\\b(buka|kirim|bayar|beli|posting|balas|cari)\\b").containsMatchIn(g)) g else return null)
        return answer(app, q)
    }

    suspend fun answer(app: HuzroApp, question: String): String {
        val router = runCatching { ProviderCatalog.router(app) }.getOrNull()
        val mems = runCatching { app.memory.retrieveResolved(question, limit = 5).map { it.text } }.getOrDefault(emptyList())
        if (router == null || !ProviderCatalog.hasUsable(app)) {
            val hits = app.lifelog.search(question, 12)
            return if (hits.isEmpty()) "Not in my memory for that."
            else "From memory:\n" + hits.joinToString("\n") { "• " + it.line() }
        }
        return runCatching { LifeQA.ask(router, question, app.lifelog, mems) }.getOrElse { "Failed to recall: ${it.message}" }
    }
}

/** Automatic daily summary once a day (around the configured hour), added as a DIGEST moment + notification. */
object DailyDigest {
    fun tick(app: HuzroApp) {
        if (!app.prefs().getBoolean("daily_digest", true)) return
        val hour = app.prefs().getString("digest_hour", "21")?.toIntOrNull()?.coerceIn(0, 23) ?: 21
        val now = Calendar.getInstance()
        if (now.get(Calendar.HOUR_OF_DAY) < hour) return
        val today = app.lifelog.dayKey(System.currentTimeMillis())
        if (app.prefs().getString("digest_day", "") == today) return
        app.prefs().edit().putString("digest_day", today).apply()
        if (TaskQueue.busy()) return
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    val router = ProviderCatalog.router(app)
                    if (!ProviderCatalog.hasUsable(app)) return@runBlocking
                    val moments = app.lifelog.day(today)
                    if (moments.size < 3) return@runBlocking
                    val text = LifeQA.digest(router, moments)
                    app.lifelog.add(MomentKind.DIGEST, "Daily summary", text, source = "clone")?.also { app.markLifelog() }
                    app.flushLifelog()
                    Notify.info(app, "Your day summary", text.take(400))
                    TaskQueue.report("Day summary:\n$text")
                }
            }.onFailure { AppLog.e("Daily summary failed", it) }
        }.start()
    }
}
