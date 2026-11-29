package id.nuckelavee.app

import id.nuckelavee.core.ModelTask
import id.nuckelavee.core.ProviderPerf
import id.nuckelavee.core.MiniJson
import id.nuckelavee.core.ModelProvider
import id.nuckelavee.core.ModelRouter
import id.nuckelavee.core.ProviderProfile
import id.nuckelavee.core.toJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Di mana otak AI berjalan. PHONE & VPS = infrastruktur milik pengguna sendiri. */
enum class Place { CLOUD, PHONE, VPS }

enum class ApiKind { ANTHROPIC, OPENAI }

data class ProviderPreset(
    val id: String,
    val name: String,
    val kind: ApiKind,
    val baseUrl: String,
    val model: String,
    val vision: Boolean,
    val place: Place,
    val note: String,
    val keyUrl: String = "",
)

data class ProviderConfig(
    val uid: String,
    val presetId: String,
    val name: String,
    val baseUrl: String,
    val key: String,
    val model: String,
    val vision: Boolean,
    val enabled: Boolean,
    /** Utama = dicoba paling dulu. */
    val primary: Boolean,
    val place: Place,
    val kind: ApiKind,
    /** Peran yang dikerjakan model ini (kosong = semua). Nama: FAST, REASONING, VISION, GENERAL, CODING. */
    val roles: Set<String> = emptySet(),
) {
    val usable get() = enabled && model.isNotBlank() && baseUrl.isNotBlank() && (place != Place.CLOUD || key.isNotBlank())

    fun toMap() = mapOf(
        "uid" to uid, "preset" to presetId, "name" to name, "url" to baseUrl, "key" to key, "model" to model,
        "vision" to vision, "on" to enabled, "primary" to primary, "place" to place.name, "kind" to kind.name,
        "roles" to roles.toList(),
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): ProviderConfig? = runCatching {
            ProviderConfig(
                m["uid"].toString(), m["preset"].toString(), m["name"].toString(), m["url"]?.toString().orEmpty(),
                m["key"]?.toString().orEmpty(), m["model"]?.toString().orEmpty(), m["vision"] == true, m["on"] == true,
                m["primary"] == true, Place.valueOf(m["place"].toString()), ApiKind.valueOf(m["kind"].toString()),
                (m["roles"] as? List<*>)?.map { it.toString() }?.toSet() ?: emptySet(),
            )
        }.getOrNull()
    }
}

/**
 * Katalog penyedia otak AI. Pengguna bebas memilih & menggabungkan: router mencoba yang "Utama" dulu,
 * lalu jatuh ke cadangan bila gagal (internet putus, kuota habis, server mati).
 */
object ProviderCatalog {
    val presets = listOf(
        ProviderPreset("anthropic", "Claude (Anthropic)", ApiKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-5-5", true, Place.CLOUD,
            "Most careful for the screen agent & can read images.", "console.anthropic.com"),
        ProviderPreset("openai", "ChatGPT (OpenAI)", ApiKind.OPENAI, "https://api.openai.com/v1", "gpt-5.6-sol", true, Place.CLOUD,
            "GPT models, can read images.", "platform.openai.com/api-keys"),
        ProviderPreset("gemini", "Gemini (Google)", ApiKind.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-flash-latest", true, Place.CLOUD,
            "Free daily quota, can read images.", "aistudio.google.com/apikey"),
        ProviderPreset("qwen", "Qwen (Alibaba Cloud)", ApiKind.OPENAI, "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "qwen3.7-plus", true, Place.CLOUD,
            "Model Qwen resmi (region internasional).", "modelstudio.console.alibabacloud.com"),
        ProviderPreset("openrouter", "OpenRouter", ApiKind.OPENAI, "https://openrouter.ai/api/v1", "openrouter/auto", false, Place.CLOUD,
            "One key for hundreds of models, including :free variants.", "openrouter.ai/keys"),
        ProviderPreset("groq", "Groq", ApiKind.OPENAI, "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", false, Place.CLOUD,
            "Very fast, has a free quota.", "console.groq.com/keys"),
        ProviderPreset("deepseek", "DeepSeek", ApiKind.OPENAI, "https://api.deepseek.com/v1", "deepseek-chat", false, Place.CLOUD,
            "Cheap, strong for text.", "platform.deepseek.com"),
        ProviderPreset("xai", "Grok (xAI)", ApiKind.OPENAI, "https://api.x.ai/v1", "grok-4", true, Place.CLOUD,
            "Model Grok.", "console.x.ai"),
        ProviderPreset("mistral", "Mistral", ApiKind.OPENAI, "https://api.mistral.ai/v1", "mistral-large-latest", false, Place.CLOUD,
            "Model Mistral (Eropa).", "console.mistral.ai"),
        ProviderPreset("ollama_hp", "Ollama on the phone (Termux)", ApiKind.OPENAI, "http://127.0.0.1:11434/v1", "qwen2.5:3b", false, Place.PHONE,
            "100% on the phone, free & private, but slow."),
        ProviderPreset("vps", "Huzro Digital Home", ApiKind.OPENAI, "https://api.huzro.com/v1", "auto", true, Place.VPS,
            "AI brain in your Digital Home (model router on your server). Key = Digital Home token."),
        ProviderPreset("custom", "Custom (OpenAI-compatible)", ApiKind.OPENAI, "", "", false, Place.CLOUD,
            "LM Studio, vLLM, llama.cpp server, Together, Fireworks, dll."),
    )

    fun preset(id: String) = presets.firstOrNull { it.id == id }

    fun newConfig(p: ProviderPreset) = ProviderConfig(
        UUID.randomUUID().toString().take(8), p.id, p.name, p.baseUrl, "", p.model, p.vision, true, false, p.place, p.kind,
    )

    // ------------------------------------------------------------ penyimpanan
    private const val KEY = "providers_v2"

    @Suppress("UNCHECKED_CAST")
    fun load(app: NuckelaveeApp): List<ProviderConfig> {
        val p = app.prefs()
        val raw = p.getString(KEY, null) ?: return migrate(app)
        return runCatching { (MiniJson.parse(raw) as List<Map<String, Any?>>).mapNotNull { ProviderConfig.fromMap(it) } }.getOrDefault(emptyList())
    }

    fun save(app: NuckelaveeApp, list: List<ProviderConfig>) {
        app.prefs().edit().putString(KEY, toJson(list.map { it.toMap() })).apply()
    }

    /** Pindahkan pengaturan versi lama (anthropic_key, oa_url, local_url) ke katalog baru. */
    private fun migrate(app: NuckelaveeApp): List<ProviderConfig> {
        val p = app.prefs()
        val out = mutableListOf<ProviderConfig>()
        p.getString("anthropic_key", "")?.takeIf { it.isNotBlank() }?.let {
            out += newConfig(preset("anthropic")!!).copy(key = it, model = p.getString("anthropic_model", "claude-sonnet-5-5")!!, primary = true)
        }
        val oaUrl = p.getString("oa_url", "").orEmpty()
        if (oaUrl.isNotBlank()) out += newConfig(preset("custom")!!).copy(
            name = "OpenAI-compatible", baseUrl = oaUrl, key = p.getString("oa_key", "").orEmpty(),
            model = p.getString("oa_model", "").orEmpty(), vision = p.getBoolean("oa_vision", false),
        )
        val lu = p.getString("local_url", "").orEmpty()
        if (lu.isNotBlank()) out += newConfig(preset("ollama_hp")!!).copy(
            name = "Local model", baseUrl = lu, key = p.getString("local_key", "").orEmpty(),
            model = p.getString("local_model", "").orEmpty(), vision = true,
        )
        save(app, out)
        return out
    }

    // ------------------------------------------------------------ router
    fun provider(c: ProviderConfig): ModelProvider = when (c.kind) {
        ApiKind.ANTHROPIC -> AnthropicProvider(c.key, c.model, id = c.uid)
        ApiKind.OPENAI -> OpenAiCompatProvider(
            c.uid, c.baseUrl, c.key.ifBlank { "none" }, c.model,
            readTimeoutMs = if (c.place == Place.PHONE) 300_000 else 150_000,
        )
    }

    /** Peran model: label untuk UI. */
    val ROLES = listOf(
        "FAST" to "Screen (fast)", "REASONING" to "Rencana & analisa", "VISION" to "Read images",
        "GENERAL" to "Text & replies", "CODING" to "Code",
    )

    fun profile(c: ProviderConfig): ProviderProfile {
        val roles = c.roles.mapNotNull { r -> runCatching { ModelTask.valueOf(r) }.getOrNull() }.toSet()
        val fastPreset = c.presetId in setOf("groq", "gemini") || c.model.contains(Regex("(?i)flash|instant|mini|lite|haiku|8b"))
        return ProviderProfile(
            provider = provider(c),
            local = c.place != Place.CLOUD,
            costTier = if (c.place == Place.CLOUD) 2 else 1,
            quality = if (c.primary) 5 else when (c.place) { Place.CLOUD -> 3; Place.VPS -> 2; Place.PHONE -> 1 },
            vision = c.vision || ModelTask.VISION in roles,
            speed = if (ModelTask.FAST in roles || fastPreset) 3 else if (c.place == Place.PHONE) 1 else 2,
            coding = ModelTask.CODING in roles,
            roles = roles,
        )
    }

    /** Performa penyedia dibagi antar-tugas (agar router belajar mana yang cepat & andal). */
    val perf: MutableMap<String, ProviderPerf> = java.util.concurrent.ConcurrentHashMap()
    private val daily: MutableMap<String, Int> = java.util.concurrent.ConcurrentHashMap()

    /** Router dari semua penyedia aktif (bisa disaring, mis. hanya VPS untuk belajar). */
    fun router(app: NuckelaveeApp, filter: (ProviderConfig) -> Boolean = { true }): ModelRouter {
        val p = app.prefs()
        return ModelRouter(
            load(app).filter { it.usable && filter(it) }.map { profile(it) },
            timeoutMs = (p.getString("model_timeout_s", "60")?.toLongOrNull()?.coerceIn(5, 600) ?: 60) * 1000,
            dailyCallLimit = p.getString("llm_daily_limit", "0")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            perfStore = perf, dailyStore = daily,
            hedge = if (p.getBoolean("model_hedge", true)) 2 else 1,
        )
    }

    fun hasUsable(app: NuckelaveeApp, filter: (ProviderConfig) -> Boolean = { true }) = load(app).any { it.usable && filter(it) }

    // ------------------------------------------------------------ utilitas
    @Suppress("UNCHECKED_CAST")
    suspend fun listModels(c: ProviderConfig): List<String> = withContext(Dispatchers.IO) {
        val raw = when (c.kind) {
            ApiKind.ANTHROPIC -> httpGet("https://api.anthropic.com/v1/models?limit=100", mapOf("x-api-key" to c.key, "anthropic-version" to "2023-06-01"))
            ApiKind.OPENAI -> httpGet(c.baseUrl.trimEnd('/') + "/models", if (c.key.isBlank()) emptyMap() else mapOf("authorization" to "Bearer ${c.key}"))
        }
        val m = MiniJson.obj(raw)
        val data = (m["data"] as? List<Map<String, Any?>>) ?: (m["models"] as? List<Map<String, Any?>>) ?: emptyList()
        data.mapNotNull { (it["id"] ?: it["name"])?.toString()?.removePrefix("models/") }.distinct().sorted()
    }

    /** Uji singkat: kirim permintaan kecil, kembalikan (detik, jawaban). */
    suspend fun test(c: ProviderConfig): Pair<Long, String> {
        val t0 = System.currentTimeMillis()
        val out = provider(c).complete("Reply with JSON only.", "Kembalikan {\"ok\": true}")
        return (System.currentTimeMillis() - t0) to out.take(200)
    }
}
