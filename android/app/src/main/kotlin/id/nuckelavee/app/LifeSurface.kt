package id.nuckelavee.app

import id.nuckelavee.core.*
import java.util.Calendar

/**
 * Ingatan hidup di aplikasi: catat momen manual, tanya ingatan, dan ringkasan harian otomatis.
 * Semua dari data milikmu sendiri; rahasia (OTP/PIN/kartu/kunci) disaring oleh LifeLog.
 */
object LifeSurface {
    // "catat: ..." / "ingat momen ..." → momen manual. "tanya ingatan ..." / "aku ... kapan/siapa/dimana" → jawab dari lifelog.
    private val NOTE = Regex("(?i)^\\s*(?:catat|note|ingat momen|simpan momen)\\s*[:\\-]?\\s*(.+)$", RegexOption.DOT_MATCHES_ALL)
    private val ASK = Regex("(?i)^\\s*(?:ingatanku|tanya ingatan|ingatan)\\s*[:\\-]?\\s*(.+)$", RegexOption.DOT_MATCHES_ALL)
    private val ASK_IMPLICIT = Regex("(?i)\\b(kapan|siapa|di ?mana|dimana)\\b.*\\b(aku|saya|kemarin|tadi|minggu lalu|terakhir)\\b|\\b(aku|saya)\\b.*\\b(ketemu|janji|bilang|pergi|beli|lihat)\\b.*\\?")

    /** null = bukan perintah ingatan hidup. */
    suspend fun handle(app: NuckelaveeApp, goal: String): String? {
        val g = goal.trim()
        NOTE.matchEntire(g)?.let { m ->
            val mm = app.lifelog.add(MomentKind.NOTE, m.groupValues[1].trim(), source = "you", people = Engines.graph.peopleIn(m.groupValues[1]))
                ?: return "Not noted (empty or contains secrets)."
            app.markLifelog(); app.flushLifelog()
            return "Noted to memory: ${mm.title}"
        }
        // Hanya tangkap yang jelas pertanyaan ingatan ("ingatanku ...") agar tidak merebut tugas biasa.
        // Pertanyaan implisit ("aku kemarin ketemu siapa?") hanya bila berakhir tanda tanya dan tanpa kata perintah aksi.
        val q = ASK.matchEntire(g)?.groupValues?.get(1)?.trim()
            ?: (if (g.endsWith("?") && ASK_IMPLICIT.containsMatchIn(g) && !Regex("(?i)\\b(buka|kirim|bayar|beli|posting|balas|cari)\\b").containsMatchIn(g)) g else return null)
        return answer(app, q)
    }

    suspend fun answer(app: NuckelaveeApp, question: String): String {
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

/** Ringkasan hari otomatis sekali sehari (sekitar jam yang diatur), ditambahkan sebagai momen DIGEST + notifikasi. */
object DailyDigest {
    fun tick(app: NuckelaveeApp) {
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
