package id.huzro.core

/** Result of installing the starter memory pack. */
data class SeedResult(val added: Int, val updated: Int, val kept: Int, val skipped: Int, val version: Int)

/**
 * Starter memory pack (seed): hundreds of ready-to-use pieces of knowledge (how to use apps, safety rules, default habits).
 * - Stored on the phone as regular memories with id "seed:<key>", source "seed", certainty LEARNED (not owner facts).
 * - Upgradable: a new version updates the text of items the owner has not changed.
 * - Items changed by the owner (CONFIRMED) are not overwritten; items deleted by the owner are not reinstalled.
 */
object SeedMemory {
    const val SOURCE = "seed"

    @Suppress("UNCHECKED_CAST")
    fun apply(engine: MemoryEngine, json: String, now: Long = System.currentTimeMillis()): SeedResult {
        val root = runCatching { MiniJson.obj(json) }.getOrNull() ?: return SeedResult(0, 0, 0, 0, 0)
        val version = (root["version"] as? Number)?.toInt() ?: 1
        val list = root["items"] as? List<Map<String, Any?>> ?: return SeedResult(0, 0, 0, 0, version)
        val dead = engine.tombstones()
        var added = 0; var updated = 0; var kept = 0; var skipped = 0
        for (m in list) {
            val key = m["k"]?.toString()?.trim().orEmpty()
            val text = m["x"]?.toString()?.trim().orEmpty()
            if (key.isEmpty() || text.isEmpty()) { skipped++; continue }
            val id = "seed:$key"
            if (id in dead) { skipped++; continue }
            val type = runCatching { MemoryType.valueOf(m["t"].toString()) }.getOrDefault(MemoryType.PROCEDURAL)
            val meta = buildMap {
                put("keys", m["keys"]?.toString().orEmpty())
                m["app"]?.toString()?.takeIf { it.isNotBlank() }?.let { put("app", it) }
                m["f"]?.toString()?.takeIf { it.isNotBlank() }?.let { put("for", "seed:$it") }
                put("seed_v", version.toString())
            }
            val imp = (m["imp"] as? Number)?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.5
            val old = engine.get(id)
            if (old != null) {
                val ownerEdited = old.meta["edited"] == "1" || old.source != SOURCE
                if (ownerEdited || (old.text == text && old.meta["keys"] == meta["keys"])) { kept++; continue }
                engine.upsert(old.copy(text = text, meta = old.meta + meta, conflictWith = null, type = type, layer = MemoryItem.layerOf(type),
                    importance = maxOf(old.importance, imp)))
                updated++; continue
            }
            val item = MemoryItem(id, MemoryItem.layerOf(type), text, now, null, null, meta, type, SOURCE, 0.75, imp,
                Privacy.PUBLIC, now, Certainty.LEARNED)
            if (engine.upsert(item) != null) added++ else skipped++
        }
        return SeedResult(added, updated, kept, skipped, version)
    }

    fun count(engine: MemoryEngine) = engine.all().count { it.source == SOURCE }
}

/** Lessons from the owner: "ajari: ..." (teach), "ingat: ..." (remember), "lupakan: ..." (forget). */
sealed class Lesson {
    data class Teach(val type: MemoryType, val text: String) : Lesson()
    data class Forget(val query: String) : Lesson()
}

object Lessons {
    private val teach = Regex("^\\s*/?(ajari|ajarin|pelajari|pelajaran|ingat|ingatlah|inget|catat|remember|learn|teach)\\b\\s*[:,-]?\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val forget = Regex("^\\s*/?(lupakan|lupain|hapus ingatan|forget)\\b\\s*[:,-]?\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private val procWords = Regex("(?i)\\b(kalau|jika|kalo|setiap|tiap|caranya|cara|langkah|lalu|kemudian|terus|buka|ketuk|tekan|klik|pilih|when|if|then|steps?)\\b")
    private val prefWords = Regex("(?i)\\b(suka|lebih suka|nggak suka|tidak suka|gak suka|benci|selalu|jangan|biasanya|prefer|favorit|pengen|ingin|maunya|gaya)\\b")
    private val relWords = Regex("(?i)\\b(ibu|ayah|mama|papa|bapak|bunda|istri|suami|pacar|adik|kakak|abang|teman|sahabat|bos|atasan|dosen|klien|pelanggan|rekan|sepupu|om|tante|anak)\\b")

    fun parse(input: String): Lesson? {
        forget.find(input)?.let { m -> return m.groupValues[2].trim().takeIf { it.isNotEmpty() }?.let { Lesson.Forget(it) } }
        val m = teach.find(input) ?: return null
        val body = m.groupValues[2].trim().trim('"', '\'', '“', '”')
        if (body.isEmpty()) return null
        return Lesson.Teach(classify(body), body)
    }

    fun classify(t: String): MemoryType = when {
        relWords.containsMatchIn(t) && Regex("(?i)\\b(adalah|itu|namanya|nomornya|tinggal|kerja|ulang tahun)\\b").containsMatchIn(t) -> MemoryType.RELATIONSHIP
        procWords.containsMatchIn(t) && !prefWords.containsMatchIn(t.take(30)) -> MemoryType.PROCEDURAL
        prefWords.containsMatchIn(t) -> MemoryType.PREFERENCE
        procWords.containsMatchIn(t) -> MemoryType.PROCEDURAL
        else -> MemoryType.SEMANTIC
    }

    /** Apply a lesson to memory; returns a sentence to show the owner. */
    fun apply(engine: MemoryEngine, lesson: Lesson, type: MemoryType? = null): String = when (lesson) {
        is Lesson.Teach -> {
            val t = type ?: lesson.type
            val item = engine.rememberTyped(t, lesson.text, "user", Certainty.CONFIRMED, 1.0, 0.85, Privacy.PERSONAL, userApproved = true)
            when {
                item == null -> "Not saved: empty or contains a secret (OTP/PIN/password/card/API key)."
                item.text != lesson.text.trim() -> { engine.update(item.id, lesson.text); "Updated (${t.label}): ${lesson.text}" }
                else -> "Learned (${t.label}): ${lesson.text}"
            }
        }
        is Lesson.Forget -> {
            val words = lesson.query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }
            val hits = engine.retrieveResolved(lesson.query, MemoryLayer.values().toSet(), 3).filter { h ->
                val t = h.text.lowercase(); words.isNotEmpty() && words.count { t.contains(it) } * 2 >= words.size
            }
            if (hits.isEmpty()) "No memory matches \"${lesson.query}\"."
            else { val h = hits.first(); engine.forget(h.id); "Forgotten: ${h.text.take(120)}" }
        }
    }
}
