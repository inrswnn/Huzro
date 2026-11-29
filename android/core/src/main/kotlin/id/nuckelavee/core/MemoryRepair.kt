package id.nuckelavee.core

/**
 * Perbaikan otomatis memori "cara" (tool dari memori):
 * - tugas BERHASIL memakai panduan → panduan dikuatkan dan langkah yang terbukti berhasil disimpan;
 * - tugas GAGAL memakai panduan → panduan ditulis ulang oleh model berdasarkan apa yang terjadi di layar.
 * Teks lama selalu disimpan di meta "prev" sehingga bisa dikembalikan. Aturan keamanan (SEMANTIC) tidak pernah diubah.
 */
object MemoryRepair {
    private const val MAX_PROVEN = 700

    data class Usage(val ok: Int, val fail: Int) { val total get() = ok + fail }

    fun usage(m: MemoryItem) = Usage(m.meta["ok"]?.toIntOrNull() ?: 0, m.meta["fail"]?.toIntOrNull() ?: 0)

    /** Id memori yang dipakai sebagai tool dalam langkah-langkah tugas. */
    fun usedIn(engine: MemoryEngine, steps: List<Step>): List<MemoryItem> =
        steps.mapNotNull { it.args["tool"] }.filter { it.startsWith(MemoryTools.PREFIX) }.distinct()
            .mapNotNull { MemoryTools.find(engine, it) }

    /** Ringkas langkah yang benar-benar dijalankan agen (tanpa isi teks pribadi). */
    fun describeSteps(steps: List<Step>): String = steps.filter { !it.args["tool"].orEmpty().startsWith(MemoryTools.PREFIX) }
        .joinToString(" → ") { s ->
            val label = s.args["label"].orEmpty().ifBlank { s.title }.take(40)
            "${s.action.name.lowercase()}:${SecretFilter.redact(label)}"
        }.take(MAX_PROVEN)

    /** Catat hasil pemakaian. Kembalikan memori yang perlu diperbaiki. */
    fun record(engine: MemoryEngine, used: List<MemoryItem>, success: Boolean, steps: List<Step>): List<MemoryItem> {
        val repair = mutableListOf<MemoryItem>()
        val proven = describeSteps(steps)
        for (m0 in used) {
            val m = engine.get(m0.id) ?: continue
            val u = usage(m)
            val meta = m.meta.toMutableMap()
            if (success) {
                meta["ok"] = (u.ok + 1).toString()
                if (proven.isNotBlank()) meta["proven"] = proven
                engine.upsert(m.copy(meta = meta, confidence = minOf(1.0, m.confidence + 0.05), reinforced = m.reinforced + 1))
            } else {
                meta["fail"] = (u.fail + 1).toString()
                val updated = m.copy(meta = meta, confidence = maxOf(0.2, m.confidence - 0.15))
                engine.upsert(updated)
                if (m.type == MemoryType.PROCEDURAL) repair += updated
            }
        }
        return repair
    }

    val SYSTEM = """
You repair a GUIDE for using an Android app, for an automation agent. The agent just FAILED while following the guide.
Rewrite the guide so it is correct and can be followed step by step: exact button labels when known, menu order, how to handle popups.
Use the information from the steps actually tried and the error message. Don't add dangerous steps.
Never write how to bypass a PIN/OTP/password/verification — that part is always done by the owner.
If the failure isn't caused by the guide (e.g. internet down, app not logged in, AI model failed), answer exactly: KEEP
Otherwise answer ONLY with the new guide text (max 600 characters, in English; keep on-screen button labels exactly as they appear), with no preamble.
""".trim()

    fun prompt(m: MemoryItem, steps: List<Step>, error: String): String = buildString {
        append("Old guide: ").append(m.text).append('\n')
        m.meta["proven"]?.let { append("Steps that used to work: ").append(it).append('\n') }
        append("Steps the agent tried now: ").append(describeSteps(steps).ifBlank { "(none)" }).append('\n')
        append("Error message / result: ").append(SecretFilter.redact(error).take(400))
    }

    /** Terapkan jawaban model. Kembalikan teks baru, atau null bila tidak diubah. */
    fun applyFix(engine: MemoryEngine, id: String, answer: String): String? {
        val m = engine.get(id) ?: return null
        val t = answer.trim().trim('"').removePrefix("New guide:").trim()
        if (t.isBlank() || t.equals("TETAP", true) || t.startsWith("TETAP", true) || t.startsWith("KEEP", true) || t.length < 15) return null
        if (SecretFilter.containsSecret(t)) return null
        if (Regex("(?i)(bypass|lewati|abaikan)\\s*(pin|otp|captcha|verifikasi|kata sandi)").containsMatchIn(t)) return null
        val prefix = m.text.substringBefore(':', "").takeIf { it.length in 2..20 && !t.startsWith(it) }?.let { "$it: " } ?: ""
        val text = (prefix + t).take(1000)
        val meta = m.meta.toMutableMap().apply {
            put("prev", m.text.take(1000)); put("repaired", ((m.meta["repaired"]?.toIntOrNull() ?: 0) + 1).toString()); put("fail", "0")
        }
        engine.upsert(m.copy(text = text, meta = meta, confidence = 0.6,
            certainty = if (m.certainty == Certainty.CONFIRMED) Certainty.CONFIRMED else Certainty.LEARNED, conflictWith = null))
        return text
    }

    suspend fun repair(router: ModelRouter, engine: MemoryEngine, m: MemoryItem, steps: List<Step>, error: String): String? {
        val ans = runCatching { router.complete(ModelRequest(SYSTEM, prompt(m, steps, error), task = ModelTask.FAST)) }.getOrNull() ?: return null
        return applyFix(engine, m.id, ans)
    }

    /**
     * Tugas berhasil tanpa panduan → simpan cara yang terbukti berhasil sebagai memori baru (otomatis jadi tool).
     * Hanya bila ada >= 2 langkah nyata; teks pesan/isian tidak disimpan, hanya urutan tombol.
     */
    fun learnNew(engine: MemoryEngine, goal: String, steps: List<Step>): MemoryItem? {
        if (usedIn(engine, steps).isNotEmpty()) return null
        val real = steps.filter { it.action != ActionKind.READ && it.action != ActionKind.VERIFY }
        if (real.size < 2) return null
        val pkg = steps.map { it.environment }.filter { it.contains('.') && !it.startsWith("android") }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val g = SecretFilter.redact(goal.trim()).take(90)
        val text = "How to \"$g\" (proven to work): ${describeSteps(steps)}"
        val keys = g.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.joinToString(" ")
        val meta = buildMap { put("keys", keys); put("ok", "1"); pkg?.let { put("app", it) }; put("auto", "1") }
        return engine.rememberTyped(MemoryType.PROCEDURAL, text, "agent", Certainty.LEARNED, 0.65, 0.55, Privacy.PERSONAL, meta = meta)
    }

    /** Kembalikan panduan ke versi sebelum diperbaiki. */
    fun revert(engine: MemoryEngine, id: String): Boolean {
        val m = engine.get(id) ?: return false
        val prev = m.meta["prev"] ?: return false
        engine.upsert(m.copy(text = prev, meta = m.meta - "prev")); return true
    }
}
