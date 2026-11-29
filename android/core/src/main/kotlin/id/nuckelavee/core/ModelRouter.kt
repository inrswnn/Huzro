package id.nuckelavee.core

import kotlinx.coroutines.launch

/** Penyedia kecerdasan yang dapat diganti (bagian 18): model adalah komponen, NUCKELAVEE adalah sistemnya. */
interface ModelProvider {
    val id: String
    suspend fun complete(system: String, user: String): String
    /** Penyedia dengan visi meng-override; default mengabaikan gambar. */
    suspend fun completeVision(system: String, user: String, jpeg: ByteArray): String = complete(system, user)
}

data class ProviderProfile(
    val provider: ModelProvider,
    val local: Boolean = false,      // data tidak keluar perangkat
    val costTier: Int = 2,           // 1 murah .. 3 mahal
    val quality: Int = 2,            // 1 cepat/ringan .. 3 penalaran terbaik
    val vision: Boolean = false,
    val speed: Int = 2,              // 1 lambat .. 3 sangat cepat
    val coding: Boolean = false,
    /** Peran yang ditugaskan pemilik ke model ini (mis. hanya untuk layar/cepat). Kosong = semua peran. */
    val roles: Set<ModelTask> = emptySet(),
)

/** Jenis kebutuhan tugas untuk pemilihan model (bagian 9). */
enum class ModelTask { GENERAL, FAST, REASONING, VISION, CODING, LOCAL }

data class ModelRequest(
    val system: String,
    val user: String,
    val requireLocal: Boolean = false,
    val preferQuality: Boolean = false,
    /** Tangkapan layar JPEG (opsional). Hanya dikirim ke penyedia dengan visi. */
    val image: ByteArray? = null,
    val task: ModelTask = ModelTask.GENERAL,
)

class NoProviderException(msg: String) : Exception(msg)

/** Performa per penyedia (bagian 9): sukses/gagal & latensi rata-rata. */
data class ProviderPerf(val ok: Int = 0, val fail: Int = 0, val avgMs: Long = 0, val lastError: String = "") {
    val successRate: Double get() = (ok + 1.0) / (ok + fail + 2.0)
}

/**
 * Model Router: memilih penyedia sesuai jenis tugas, kualitas, kecepatan, biaya, dan privasi; fallback otomatis;
 * batas waktu per panggilan; batas panggilan harian (biaya); menjeda penyedia yang sakit; mencatat performa.
 * Kegagalan satu penyedia tidak menghentikan tugas selama masih ada penyedia lain.
 */
class ModelRouter(
    private val profiles: List<ProviderProfile>,
    private val failuresBeforeCooldown: Int = 2,
    private val cooldownMs: Long = 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Batas waktu per panggilan penyedia (ms). 0 = tanpa batas. */
    private val timeoutMs: Long = 0,
    /** Batas panggilan per hari per penyedia cloud (biaya). 0 = tanpa batas. */
    private val dailyCallLimit: Int = 0,
    /** Penyimpanan performa & hitungan harian bersama (supaya bertahan antar-tugas). */
    private val perfStore: MutableMap<String, ProviderPerf> = mutableMapOf(),
    private val dailyStore: MutableMap<String, Int> = mutableMapOf(),
    /** Untuk tugas CEPAT: kirim ke N model sekaligus, pakai jawaban tercepat (mengurangi lambat karena satu server). */
    private val hedge: Int = 1,
) {
    private val failures = mutableMapOf<String, Int>()
    private val coolUntil = mutableMapOf<String, Long>()
    val stats = mutableMapOf<String, Pair<Int, Int>>() // id -> (sukses, gagal)
    val perf: Map<String, ProviderPerf> get() = perfStore

    private fun dayKey(id: String) = "$id|${clock() / 86_400_000L}"
    private fun overBudget(p: ProviderProfile) = dailyCallLimit > 0 && !p.local && (dailyStore[dayKey(p.provider.id)] ?: 0) >= dailyCallLimit

    private fun order(req: ModelRequest): Comparator<ProviderProfile> {
        val reliability = compareByDescending<ProviderProfile> { perfStore[it.provider.id]?.successRate ?: 0.5 }
        val task = if (req.image != null) ModelTask.VISION else req.task
        return when (task) {
            ModelTask.VISION -> compareByDescending<ProviderProfile> { it.vision }.thenByDescending { it.quality }.thenBy { it.costTier }
            ModelTask.FAST -> compareByDescending<ProviderProfile> { it.speed }.thenBy { it.costTier }.thenByDescending { it.quality }
            ModelTask.REASONING -> compareByDescending<ProviderProfile> { it.quality }.thenBy { it.costTier }
            ModelTask.CODING -> compareByDescending<ProviderProfile> { it.coding }.thenByDescending { it.quality }.thenBy { it.costTier }
            ModelTask.LOCAL -> compareByDescending<ProviderProfile> { it.local }.thenByDescending { it.quality }
            ModelTask.GENERAL -> if (req.preferQuality) compareByDescending<ProviderProfile> { it.quality }.thenBy { it.costTier }
                else compareBy<ProviderProfile> { it.costTier }.thenByDescending { it.quality }
        }.then(reliability)
    }

    suspend fun complete(req: ModelRequest): String {
        val now = clock()
        val needLocal = req.requireLocal || req.task == ModelTask.LOCAL
        val eligible = profiles.filter { !needLocal || it.local }
        if (eligible.isEmpty()) throw NoProviderException(
            if (profiles.isEmpty()) "No AI brain ready yet. Add one in Agents → AI brain (paste an API key, then Test)."
            else "No local AI brain (phone/VPS) for this task. Turn off 'Local only' or add a model on the phone/VPS.",
        )
        val affordable = eligible.filter { !overBudget(it) }
        if (affordable.isEmpty()) throw NoProviderException("Daily AI brain call limit reached ($dailyCallLimit/day per provider). Raise it in Settings → Limits, or add another provider.")
        // Yang tidak sedang dijeda; bila SEMUA sedang dijeda, tetap coba lagi (jangan mengaku 'tidak ada penyedia').
        val ready = affordable.filter { (coolUntil[it.provider.id] ?: 0L) <= now }
        val sorted = (ready.ifEmpty { coolUntil.clear(); affordable }).sortedWith(order(req))
        // Model yang ditugaskan khusus untuk peran ini dicoba lebih dulu; model tanpa peran = umum; sisanya cadangan.
        val task = if (req.image != null) ModelTask.VISION else req.task
        val dedicated = sorted.filter { task in it.roles }
        val general = sorted.filter { it.roles.isEmpty() }
        val ordered = (dedicated + general + sorted).distinct()
        var last: Exception? = null
        if (hedge > 1 && task == ModelTask.FAST && req.image == null) {
            val racers = ordered.take(hedge)
            if (racers.size > 1) race(racers, req)?.let { return it }
        }
        for (p in ordered) {
            val id = p.provider.id
            val t0 = clock()
            try {
                suspend fun call(): String = if (req.image != null && p.vision) {
                    try { p.provider.completeVision(req.system, req.user, req.image) }
                    catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e; p.provider.complete(req.system, req.user) }
                } else p.provider.complete(req.system, req.user)
                if (dailyCallLimit > 0 && !p.local) dailyStore[dayKey(id)] = (dailyStore[dayKey(id)] ?: 0) + 1
                val out = if (timeoutMs > 0) kotlinx.coroutines.withTimeout(timeoutMs) { call() } else call()
                failures[id] = 0
                stats[id] = (stats[id]?.first ?: 0) + 1 to (stats[id]?.second ?: 0)
                val pf = perfStore[id] ?: ProviderPerf()
                val ms = clock() - t0
                perfStore[id] = pf.copy(ok = pf.ok + 1, avgMs = if (pf.ok == 0) ms else (pf.avgMs * 4 + ms) / 5)
                return out
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                val err = if (e is kotlinx.coroutines.TimeoutCancellationException) Exception("timeout: no answer within ${timeoutMs / 1000} s") else e
                last = err
                val n = (failures[id] ?: 0) + 1
                failures[id] = n
                stats[id] = (stats[id]?.first ?: 0) to (stats[id]?.second ?: 0) + 1
                val pf = perfStore[id] ?: ProviderPerf()
                perfStore[id] = pf.copy(fail = pf.fail + 1, lastError = err.message.orEmpty().take(160))
                if (n >= failuresBeforeCooldown) coolUntil[id] = clock() + cooldownMs
            }
        }
        throw NoProviderException(humanError(last))
    }

    /** Balapan: panggil beberapa model sekaligus, kembalikan jawaban sukses pertama (sisanya dibatalkan). */
    private suspend fun race(racers: List<ProviderProfile>, req: ModelRequest): String? = kotlinx.coroutines.coroutineScope {
        val results = kotlinx.coroutines.channels.Channel<Pair<ProviderProfile, Result<String>>>(racers.size)
        val jobs = racers.map { p ->
            launch {
                val t0 = clock()
                val r = runCatching {
                    if (timeoutMs > 0) kotlinx.coroutines.withTimeout(timeoutMs) { p.provider.complete(req.system, req.user) } else p.provider.complete(req.system, req.user)
                }
                if (r.isSuccess) { val pf = perfStore[p.provider.id] ?: ProviderPerf(); val ms = clock() - t0
                    perfStore[p.provider.id] = pf.copy(ok = pf.ok + 1, avgMs = if (pf.ok == 0) ms else (pf.avgMs * 4 + ms) / 5) }
                results.trySend(p to r)
            }
        }
        var got = 0
        while (got < racers.size) {
            val (_, r) = results.receive(); got++
            if (r.isSuccess) { jobs.forEach { it.cancel() }; return@coroutineScope r.getOrNull() }
        }
        null
    }

    /** Pesan jujur: ubah galat teknis jadi sebab yang bisa ditindak (limit kuota, kunci salah, dll). */
    private fun humanError(e: Exception?): String {
        val m = e?.message.orEmpty()
        return when {
            Regex("429|rate.?limit|quota|tokens per|TPM|RPM").containsMatchIn(m) ->
                "AI brain quota/limit reached (429). Use a lighter model (e.g. llama-3.1-8b-instant), reduce load, or add a backup provider. Detail: ${m.take(160)}"
            Regex("401|403|invalid.?api|unauthor|authentication").containsMatchIn(m) ->
                "API key rejected (401/403). Check/replace the key in Agents → AI brain. Detail: ${m.take(160)}"
            Regex("404|model.*(not|tidak).*(found|ada)|decommission|does not exist").containsMatchIn(m) ->
                "Model not found. Tap 'Model list' and pick an available one. Detail: ${m.take(160)}"
            Regex("413|too large|context length|maximum context|too many tokens").containsMatchIn(m) ->
                "Prompt too large for this model. Use a model with a bigger context or disable some tools. Detail: ${m.take(160)}"
            Regex("timeout").containsMatchIn(m) -> "Otak AI terlalu lama menjawab (timeout). Coba model lebih cepat atau cek internet. Detail: ${m.take(120)}"
            m.isBlank() -> "Couldn't reach the AI brain (check internet/VPS)."
            else -> "AI brain failed: ${m.take(200)}"
        }
    }
}
