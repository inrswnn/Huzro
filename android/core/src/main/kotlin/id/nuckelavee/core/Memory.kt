package id.nuckelavee.core

/** Lapisan lama (dipertahankan untuk kompatibilitas). */
enum class MemoryLayer { TEMPORARY, TASK, LONG_TERM, PROCEDURE }

/** Tipe memori (bagian 6). */
enum class MemoryType(val label: String) {
    WORKING("Working (current task)"), EPISODIC("Peristiwa"), SEMANTIC("Facts & knowledge"),
    PROCEDURAL("How-to"), PREFERENCE("Preferences & habits"), RELATIONSHIP("People & relationships"),
}

/** Tingkat kepastian (bagian 20): satu pengamatan bukan preferensi permanen. */
enum class Certainty { OBSERVED, LEARNED, CONFIRMED }

enum class Privacy { PUBLIC, PERSONAL, SENSITIVE }

data class MemoryItem(
    val id: String,
    val layer: MemoryLayer,
    val text: String,
    val createdAt: Long,
    val expiresAt: Long? = null,
    val taskId: String? = null,
    val meta: Map<String, String> = emptyMap(),
    val type: MemoryType = typeOf(layer),
    val source: String = "user",
    val confidence: Double = 1.0,
    val importance: Double = 0.5,
    val privacy: Privacy = Privacy.PERSONAL,
    val lastAccessedAt: Long = createdAt,
    val certainty: Certainty = Certainty.CONFIRMED,
    val reinforced: Int = 1,
    val conflictWith: String? = null,
) {
    companion object {
        fun typeOf(l: MemoryLayer) = when (l) {
            MemoryLayer.TEMPORARY, MemoryLayer.TASK -> MemoryType.WORKING
            MemoryLayer.LONG_TERM -> MemoryType.SEMANTIC
            MemoryLayer.PROCEDURE -> MemoryType.PROCEDURAL
        }
        fun layerOf(t: MemoryType) = when (t) {
            MemoryType.WORKING -> MemoryLayer.TASK
            MemoryType.PROCEDURAL -> MemoryLayer.PROCEDURE
            else -> MemoryLayer.LONG_TERM
        }
    }
}

/** Rahasia tidak pernah disimpan atau dicatat. */
object SecretFilter {
    private val secretValue = Regex("(?i)\\b(otp|pin|password|kata sandi|sandi|cvv|kode verifikasi)\\b[^\\n]{0,25}\\d")
    private val card = Regex("\\b(?:\\d[ -]?){13,19}\\b")
    private val phone = Regex("\\+?\\d[\\d\\s-]{7,}\\d")
    private val email = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")
    private val longDigits = Regex("\\d{5,}")
    // Kunci API / token akses: awalan umum (gsk_ Groq, sk-/sk-ant- OpenAI·Anthropic, sk-or- OpenRouter,
    // xai-, AIza Google, ghp_/gho_ GitHub, hf_ HuggingFace, r8_ Replicate, nvapi-, pplx-), atau token acak panjang.
    private val apiKey = Regex("(?i)\\b(gsk_|sk-ant-|sk-or-|sk-|xai-|aiza[a-z0-9]|gh[posu]_|hf_|r8_|nvapi-|pplx-|bearer\\s+)[A-Za-z0-9_\\-]{12,}")
    private val longToken = Regex("(?=[A-Za-z0-9_\\-]*\\d)(?=[A-Za-z0-9_\\-]*[A-Za-z])[A-Za-z0-9_\\-]{32,}")

    fun containsSecret(t: String) = secretValue.containsMatchIn(t) || card.containsMatchIn(t) ||
        apiKey.containsMatchIn(t) || longToken.containsMatchIn(t)

    /** Redaksi untuk log/transkrip: kunci API, nomor telepon, email, deretan digit panjang. */
    fun redact(t: String): String = t
        .replace(apiKey, "[key]").replace(longToken, "[token]")
        .replace(email, "[email]").replace(phone, "[number]").replace(longDigits, "[digit]")
}

/** Laporan konsolidasi memori. */
data class ConsolidationReport(val merged: Int, val removed: Int, val promoted: Int, val conflicts: List<Pair<String, String>>)

/**
 * Memory Engine berlapis (bagian 6): WORKING, EPISODIC, SEMANTIC, PROCEDURAL, PREFERENCE, RELATIONSHIP.
 * Prinsip: rahasia tidak pernah disimpan; info tak pasti tidak diperlakukan sebagai fakta permanen;
 * hanya yang DIKONFIRMASI pemilik yang permanen, sisanya meluruh bila tidak dikuatkan.
 */
class MemoryEngine(private val clock: () -> Long = System::currentTimeMillis) {
    private val items = LinkedHashMap<String, MemoryItem>()
    private var counter = 0L

    /** API lama: LONG_TERM dan PROCEDURE wajib userApproved. Teks berisi rahasia ditolak (null). */
    @Synchronized
    fun remember(
        layer: MemoryLayer, text: String, userApproved: Boolean = false,
        ttlMs: Long? = null, taskId: String? = null, meta: Map<String, String> = emptyMap(),
    ): MemoryItem? {
        if ((layer == MemoryLayer.LONG_TERM || layer == MemoryLayer.PROCEDURE) && !userApproved) return null
        val ttl = ttlMs ?: if (layer == MemoryLayer.TEMPORARY) 30 * 60_000L else null
        return add(MemoryItem.typeOf(layer), text, "user", if (userApproved) Certainty.CONFIRMED else Certainty.OBSERVED,
            1.0, 0.6, Privacy.PERSONAL, ttl, taskId, meta, layer)
    }

    /**
     * API baru bertipe. Tanpa persetujuan pemilik, memori jangka panjang hanya boleh OBSERVED/LEARNED (bukan fakta).
     * Memori yang mirip dengan yang sudah ada akan MENGUATKAN yang lama, bukan menduplikasi.
     */
    @Synchronized
    fun rememberTyped(
        type: MemoryType, text: String, source: String, certainty: Certainty = Certainty.OBSERVED,
        confidence: Double = 0.6, importance: Double = 0.5, privacy: Privacy = Privacy.PERSONAL,
        userApproved: Boolean = false, ttlMs: Long? = null, meta: Map<String, String> = emptyMap(),
    ): MemoryItem? {
        val c = if (certainty == Certainty.CONFIRMED && !userApproved) Certainty.LEARNED else certainty
        val ttl = ttlMs ?: when {
            type == MemoryType.WORKING -> 6 * 3_600_000L
            c == Certainty.OBSERVED -> 30L * 86_400_000L
            else -> null
        }
        similar(type, text)?.let { old ->
            val up = old.copy(
                reinforced = old.reinforced + 1, lastAccessedAt = clock(), confidence = minOf(1.0, maxOf(old.confidence, confidence) + 0.05),
                importance = minOf(1.0, maxOf(old.importance, importance) + 0.03),
                certainty = maxOf(old.certainty, if (c == Certainty.CONFIRMED) c else if (old.reinforced + 1 >= 3 && old.certainty == Certainty.OBSERVED) Certainty.LEARNED else old.certainty),
                expiresAt = if (c == Certainty.CONFIRMED) null else old.expiresAt?.let { maxOf(it, clock() + (ttl ?: 0)) },
            )
            items[old.id] = up; return up
        }
        return add(type, text, source, c, confidence.coerceIn(0.0, 1.0), importance.coerceIn(0.0, 1.0), privacy, ttl, null, meta, MemoryItem.layerOf(type))
    }

    private fun add(type: MemoryType, text: String, source: String, certainty: Certainty, confidence: Double, importance: Double,
                    privacy: Privacy, ttl: Long?, taskId: String?, meta: Map<String, String>, layer: MemoryLayer): MemoryItem? {
        val t = text.trim()
        if (t.isBlank() || SecretFilter.containsSecret(t) || meta.values.any { SecretFilter.containsSecret(it) }) return null
        val now = clock()
        val it = MemoryItem("m${++counter}", layer, t.take(1000), now, ttl?.let { now + it }, taskId, meta, type, source, confidence, importance,
            privacy, now, certainty)
        items[it.id] = it
        return it
    }

    @Synchronized
    fun confirm(id: String): MemoryItem? = items[id]?.copy(certainty = Certainty.CONFIRMED, expiresAt = null, confidence = 1.0)?.also { items[id] = it }

    @Synchronized
    fun update(id: String, text: String): MemoryItem? {
        if (SecretFilter.containsSecret(text)) return null
        return items[id]?.let { it.copy(text = text.trim(), lastAccessedAt = clock(), certainty = Certainty.CONFIRMED, conflictWith = null,
            meta = it.meta + ("edited" to "1")) }?.also { items[id] = it }
    }

    /** Benarkan banyak memori sekaligus (mode konfirmasi otomatis / tombol "Benarkan semua"). */
    @Synchronized
    fun confirmAll(filter: (MemoryItem) -> Boolean = { true }): Int {
        var n = 0
        for (m in items.values.toList()) if (m.certainty != Certainty.CONFIRMED && m.type != MemoryType.WORKING && filter(m)) {
            items[m.id] = m.copy(certainty = Certainty.CONFIRMED, expiresAt = null, confidence = maxOf(m.confidence, 0.9)); n++
        }
        return n
    }

    @Synchronized
    fun retrieve(query: String, layers: Set<MemoryLayer> = setOf(MemoryLayer.LONG_TERM, MemoryLayer.PROCEDURE), limit: Int = 5): List<MemoryItem> {
        purgeExpired()
        val q = tokens(query)
        val hits = items.values.filter { it.layer in layers }
            .map { it to (itemTokens(it) intersect q).size * (0.5 + it.confidence * 0.5) * (0.6 + it.importance * 0.4) }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
        val now = clock()
        hits.forEach { items[it.id] = it.copy(lastAccessedAt = now, importance = minOf(1.0, it.importance + 0.02)) }
        return hits.map { items[it.id]!! }
    }

    /**
     * Seperti retrieve, tetapi memori "variasi perintah" (meta for) diganti dengan memori inti yang dirujuknya.
     * Jadi kalimat santai seperti "chatin budi di wa" menemukan panduan WhatsApp yang benar.
     */
    @Synchronized
    fun retrieveResolved(query: String, layers: Set<MemoryLayer> = setOf(MemoryLayer.LONG_TERM, MemoryLayer.PROCEDURE), limit: Int = 5): List<MemoryItem> {
        val all = if (MemoryLayer.LONG_TERM in layers) layers else layers + MemoryLayer.LONG_TERM
        val out = LinkedHashMap<String, MemoryItem>()
        for (m in retrieve(query, all, limit * 4)) {
            val target = m.meta["for"]?.let { items[it] } ?: m
            if (target.layer in layers && !target.meta.containsKey("for")) out.putIfAbsent(target.id, target)
            if (out.size >= limit) break
        }
        return out.values.toList()
    }

    @Synchronized
    fun byType(type: MemoryType): List<MemoryItem> { purgeExpired(); return items.values.filter { it.type == type }.sortedByDescending { it.importance } }

    /**
     * Konsolidasi berkala (bagian 6): gabungkan duplikat, buang info sementara bernilai rendah, naikkan yang sering dikuatkan,
     * dan tandai memori yang saling bertentangan. Tidak pernah menaikkan sesuatu menjadi CONFIRMED sendiri.
     */
    @Synchronized
    fun consolidate(): ConsolidationReport {
        val now = clock(); var merged = 0; var removed = 0; var promoted = 0
        purgeExpired()
        val list = items.values.filter { it.source != "seed" }.toMutableList()
        for (i in list.indices) for (j in i + 1 until list.size) {
            val a = items[list[i].id] ?: continue; val b = items[list[j].id] ?: continue
            if (a.source == "seed" && b.source == "seed") continue
            if (a.type == b.type && jaccard(a.text, b.text) >= 0.8) {
                val (keep, drop) = if (a.certainty > b.certainty || a.certainty == b.certainty && a.confidence >= b.confidence) a to b else b to a
                items[keep.id] = keep.copy(reinforced = keep.reinforced + drop.reinforced, importance = maxOf(keep.importance, drop.importance),
                    certainty = maxOf(keep.certainty, drop.certainty)); items.remove(drop.id); merged++
            }
        }
        for (m in items.values.toList()) {
            val idleDays = (now - m.lastAccessedAt) / 86_400_000L
            if (m.certainty == Certainty.OBSERVED && m.reinforced < 2 && m.importance < 0.4 && idleDays >= 14) { items.remove(m.id); removed++; continue }
            if (m.certainty == Certainty.OBSERVED && m.reinforced >= 3) { items[m.id] = m.copy(certainty = Certainty.LEARNED); promoted++ }
            else if (m.certainty != Certainty.CONFIRMED && idleDays >= 30) items[m.id] = m.copy(importance = maxOf(0.0, m.importance - 0.1))
        }
        val conflicts = mutableListOf<Pair<String, String>>()
        val longTerm = items.values.filter { it.source != "seed" }.filter { it.type == MemoryType.PREFERENCE || it.type == MemoryType.SEMANTIC || it.type == MemoryType.RELATIONSHIP }
        for (i in longTerm.indices) for (j in i + 1 until longTerm.size) {
            val a = longTerm[i]; val b = longTerm[j]
            if (a.source == "seed" && b.source == "seed") continue
            if (contradicts(a.text, b.text)) {
                conflicts += a.id to b.id
                items[a.id] = items[a.id]!!.copy(conflictWith = b.id); items[b.id] = items[b.id]!!.copy(conflictWith = a.id)
            }
        }
        return ConsolidationReport(merged, removed, promoted, conflicts)
    }

    private val neg = Regex("(?i)\\b(tidak|tak|nggak|gak|ga|bukan|jangan|never|not|don't|dont|no)\\b")
    /** Dua pernyataan hampir sama tetapi salah satunya negasi → bertentangan. */
    fun contradicts(a: String, b: String): Boolean {
        val na = neg.containsMatchIn(a); val nb = neg.containsMatchIn(b)
        if (na == nb) return false
        val ta = tokens(neg.replace(a, " ")); val tb = tokens(neg.replace(b, " "))
        if (ta.isEmpty() || tb.isEmpty()) return false
        return (ta intersect tb).size.toDouble() / (ta union tb).size >= 0.6
    }

    private fun similar(type: MemoryType, text: String) = items.values.firstOrNull { it.type == type && jaccard(it.text, text) >= 0.8 && !contradicts(it.text, text) }
    private fun jaccard(a: String, b: String): Double { val x = tokens(a); val y = tokens(b); return if (x.isEmpty() || y.isEmpty()) 0.0 else (x intersect y).size.toDouble() / (x union y).size }

    @Synchronized fun forget(id: String): Boolean { if (id.startsWith("seed:")) tombstones += id; return items.remove(id) != null }
    @Synchronized fun forgetLayer(layer: MemoryLayer) { items.values.removeAll { it.layer == layer } }
    @Synchronized fun forgetType(type: MemoryType) { items.values.removeAll { it.type == type } }
    @Synchronized fun endTask(taskId: String) { items.values.removeAll { it.layer == MemoryLayer.TASK && it.taskId == taskId } }
    @Synchronized fun purgeExpired() { val n = clock(); items.values.removeAll { it.expiresAt != null && it.expiresAt <= n } }
    @Synchronized fun all(): List<MemoryItem> { purgeExpired(); return items.values.toList() }

    @Synchronized
    fun export(): String = toJson(items.values.filter { it.type != MemoryType.WORKING }.map {
        mapOf("id" to it.id, "layer" to it.layer, "text" to it.text, "createdAt" to it.createdAt, "meta" to it.meta,
            "type" to it.type, "src" to it.source, "conf" to it.confidence, "imp" to it.importance, "priv" to it.privacy,
            "acc" to it.lastAccessedAt, "cert" to it.certainty, "rf" to it.reinforced, "exp" to it.expiresAt, "cw" to it.conflictWith)
    })

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun load(json: String) {
        val list = runCatching { MiniJson.parse(json) as? List<Map<String, Any?>> }.getOrNull() ?: return
        for (m in list) {
            val layer = runCatching { MemoryLayer.valueOf(m["layer"].toString()) }.getOrNull() ?: continue
            val id = m["id"] as? String ?: continue
            val meta = (m["meta"] as? Map<String, Any?>)?.mapValues { it.value.toString() } ?: emptyMap()
            val created = (m["createdAt"] as? Number)?.toLong() ?: clock()
            items[id] = MemoryItem(
                id, layer, m["text"] as? String ?: continue, created, (m["exp"] as? Number)?.toLong(), null, meta,
                runCatching { MemoryType.valueOf(m["type"].toString()) }.getOrDefault(MemoryItem.typeOf(layer)),
                m["src"]?.toString() ?: "user", (m["conf"] as? Number)?.toDouble() ?: 1.0, (m["imp"] as? Number)?.toDouble() ?: 0.5,
                runCatching { Privacy.valueOf(m["priv"].toString()) }.getOrDefault(Privacy.PERSONAL),
                (m["acc"] as? Number)?.toLong() ?: created,
                runCatching { Certainty.valueOf(m["cert"].toString()) }.getOrDefault(Certainty.CONFIRMED),
                (m["rf"] as? Number)?.toInt() ?: 1, m["cw"]?.toString(),
            )
            counter = maxOf(counter, id.removePrefix("m").toLongOrNull() ?: 0)
        }
    }

    private val tokCache = HashMap<String, Pair<String, Set<String>>>()
    private fun itemTokens(m: MemoryItem): Set<String> {
        val key = m.text + "\u0000" + m.meta["keys"].orEmpty()
        tokCache[m.id]?.let { if (it.first == key) return it.second }
        val t = tokens(m.text + " " + m.meta["keys"].orEmpty()); tokCache[m.id] = key to t; return t
    }

    private fun tokens(s: String): Set<String> {
        val raw = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        return raw.flatMap { w -> ALIASES[w]?.let { listOf(w, it) } ?: listOf(w) }.filter { it.length > 2 }.toSet()
    }

    // ---------------------------------------------------------------- paket memori awal (seed)
    /** Sisipkan/ganti item apa adanya (dipakai paket memori awal). */
    @Synchronized
    fun upsert(item: MemoryItem): MemoryItem? {
        if (SecretFilter.containsSecret(item.text)) return null
        items[item.id] = item; return item
    }
    @Synchronized fun get(id: String): MemoryItem? = items[id]

    private val tombstones = LinkedHashSet<String>()
    /** Id memori awal yang dihapus pemilik — tidak dipasang lagi saat paket diperbarui. */
    @Synchronized fun tombstones(): Set<String> = tombstones.toSet()
    @Synchronized fun loadTombstones(ids: Collection<String>) { tombstones += ids }

    companion object {
        /** Singkatan umum → kata lengkap agar "buka wa" cocok dengan memori "whatsapp". */
        val ALIASES = mapOf(
            "wa" to "whatsapp", "wab" to "business", "ig" to "instagram", "tg" to "telegram", "yt" to "youtube",
            "fb" to "facebook", "tf" to "transfer", "trf" to "transfer", "gp" to "gopay", "tt" to "tiktok",
            "dm" to "pesan", "chat" to "pesan", "msg" to "pesan", "sms" to "pesan", "foto" to "gambar", "pic" to "gambar",
            "hp" to "ponsel", "notif" to "notifikasi", "gofood" to "gojek", "goride" to "gojek", "shopee" to "shopee",
            "tokped" to "tokopedia", "gmaps" to "maps", "jadwal" to "kalender", "ingetin" to "ingatkan", "kirimin" to "kirim",
        )
    }
}
