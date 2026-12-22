package id.huzro.shared

import android.content.Context
import android.content.SharedPreferences
import id.huzro.core.ModelTask
import id.huzro.core.ProviderPerf
import id.huzro.core.MiniJson
import id.huzro.core.ModelProvider
import id.huzro.core.ModelRouter
import id.huzro.core.ProviderProfile
import id.huzro.core.toJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Where the AI brain runs. PHONE & VPS = the user's own infrastructure. */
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
    /** Shown as recommended for business use (fast, reliable, paid API). */
    val recommended: Boolean = false,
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
    /** Primary = tried first. */
    val primary: Boolean,
    val place: Place,
    val kind: ApiKind,
    /** Roles this model handles (empty = all). Names: FAST, REASONING, VISION, GENERAL, CODING. */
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
 * Catalogue of AI brain providers. Users are free to choose and combine: the router tries the "Primary" first,
 * then falls back to the backup on failure (internet down, quota exhausted, server down).
 */
object ProviderCatalog {
    val presets = listOf(
        ProviderPreset("anthropic", "Claude (Anthropic)", ApiKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-5-5", true, Place.CLOUD,
            "Most careful for the screen agent & can read images.", "console.anthropic.com", recommended = true),
        ProviderPreset("openai", "ChatGPT (OpenAI)", ApiKind.OPENAI, "https://api.openai.com/v1", "gpt-5.6-sol", true, Place.CLOUD,
            "GPT models, can read images.", "platform.openai.com/api-keys", recommended = true),
        ProviderPreset("gemini", "Gemini (Google)", ApiKind.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-flash-latest", true, Place.CLOUD,
            "Fast, can read images. Has a free daily quota; a paid plan for business use.", "aistudio.google.com/apikey", recommended = true),
        ProviderPreset("qwen", "Qwen (Alibaba Cloud)", ApiKind.OPENAI, "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "qwen3.7-plus", true, Place.CLOUD,
            "Model Qwen resmi (region internasional).", "modelstudio.console.alibabacloud.com"),
        ProviderPreset("openrouter", "OpenRouter", ApiKind.OPENAI, "https://openrouter.ai/api/v1", "openrouter/auto", false, Place.CLOUD,
            "One key for hundreds of models, including :free variants. Tap List models to pick.", "openrouter.ai/keys"),
        ProviderPreset("huzroai", "Huzro AI", ApiKind.OPENAI, "https://ai.huzro.com/v1", "minimax-m2.7", false, Place.CLOUD,
            "Huzro's AI gateway, many models with one key. Top up at ai.huzro.com. Tap List models to pick.", "ai.huzro.com"),
        ProviderPreset("together", "Together AI", ApiKind.OPENAI, "https://api.together.xyz/v1", "", false, Place.CLOUD,
            "Many open models with one key. Tap List models to pick.", "api.together.ai"),
        ProviderPreset("fireworks", "Fireworks AI", ApiKind.OPENAI, "https://api.fireworks.ai/inference/v1", "", false, Place.CLOUD,
            "Fast open models. Tap List models to pick.", "fireworks.ai"),
        ProviderPreset("groq", "Groq", ApiKind.OPENAI, "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", false, Place.CLOUD,
            "Very fast, has a free quota.", "console.groq.com/keys"),
        ProviderPreset("deepseek", "DeepSeek", ApiKind.OPENAI, "https://api.deepseek.com/v1", "deepseek-chat", false, Place.CLOUD,
            "Cheap, strong for text.", "platform.deepseek.com"),
        ProviderPreset("xai", "Grok (xAI)", ApiKind.OPENAI, "https://api.x.ai/v1", "grok-4", true, Place.CLOUD,
            "Model Grok.", "console.x.ai"),
        ProviderPreset("mistral", "Mistral", ApiKind.OPENAI, "https://api.mistral.ai/v1", "mistral-large-latest", false, Place.CLOUD,
            "Model Mistral (Eropa).", "console.mistral.ai"),
        ProviderPreset("ollama_hp", "Ollama on the phone (Termux)", ApiKind.OPENAI, "http://127.0.0.1:11434/v1", "qwen2.5:3b", false, Place.PHONE,
            "Optional. 100% on the phone, free and private, but slow, so replies to customers take longer."),
        ProviderPreset("vps", "Huzro Digital Home", ApiKind.OPENAI, "https://api.huzro.com/v1", "auto", true, Place.VPS,
            "AI brain in your Digital Home (model router on your server). Key = Digital Home token."),
        ProviderPreset("custom", "Custom (OpenAI-compatible)", ApiKind.OPENAI, "", "", false, Place.CLOUD,
            "LM Studio, vLLM, llama.cpp server, Together, Fireworks, dll."),
    )

    fun preset(id: String) = presets.firstOrNull { it.id == id }

    fun newConfig(p: ProviderPreset) = ProviderConfig(
        UUID.randomUUID().toString().take(8), p.id, p.name, p.baseUrl, "", p.model, p.vision, true, false, p.place, p.kind,
    )

    // ------------------------------------------------------------ storage
    private const val KEY = "providers_v2"

    /** The app's settings file (shared by both editions' code). */
    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE)

    @Suppress("UNCHECKED_CAST")
    fun load(ctx: Context): List<ProviderConfig> {
        val p = prefs(ctx)
        val stored = p.getString(KEY, null) ?: return migrate(ctx)
        val raw = if (SecretBox.isSealed(stored)) SecretBox.open(stored) ?: run {
            AppLog.w("AI brain settings can't be opened on this phone (security key changed). Add your AI brain again.")
            return emptyList()
        } else stored
        val list = runCatching { (MiniJson.parse(raw) as List<Map<String, Any?>>).mapNotNull { ProviderConfig.fromMap(it) } }.getOrDefault(emptyList())
        if (!SecretBox.isSealed(stored)) save(ctx, list) // older versions kept keys in plain text: seal them now
        return list
    }

    /** Provider settings (with API keys) are stored encrypted with a key kept in Android Keystore. */
    fun save(ctx: Context, list: List<ProviderConfig>) {
        val json = toJson(list.map { it.toMap() })
        val value = runCatching { SecretBox.seal(json) }.getOrElse { AppLog.w("Keystore not available, AI brain settings not saved"); return }
        prefs(ctx).edit().putString(KEY, value)
            .remove("anthropic_key").remove("local_key").apply() // oa_key stays: voice (Cloud STT/TTS) still reads it
    }

    /** Plain settings for Huzro's own password-protected backup (a Keystore key can't move to another phone). */
    fun plainForBackup(ctx: Context): String? = prefs(ctx).getString(KEY, null)?.let { if (SecretBox.isSealed(it)) SecretBox.open(it) else it }

    /** Migrate old settings (anthropic_key, oa_url, local_url) to the new catalogue. */
    private fun migrate(ctx: Context): List<ProviderConfig> {
        val p = prefs(ctx)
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
        save(ctx, out)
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

    /** Model roles: labels for the UI. */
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

    /** Provider performance shared across tasks (so the router learns which is fast and reliable). */
    val perf: MutableMap<String, ProviderPerf> = java.util.concurrent.ConcurrentHashMap()
    private val daily: MutableMap<String, Int> = java.util.concurrent.ConcurrentHashMap()

    /** Router over all active providers (can be filtered, e.g. VPS only for learning). */
    fun router(ctx: Context, filter: (ProviderConfig) -> Boolean = { true }): ModelRouter {
        val p = prefs(ctx)
        return ModelRouter(
            load(ctx).filter { it.usable && filter(it) }.map { profile(it) },
            timeoutMs = (p.getString("model_timeout_s", "60")?.toLongOrNull()?.coerceIn(5, 600) ?: 60) * 1000,
            dailyCallLimit = p.getString("llm_daily_limit", "0")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            perfStore = perf, dailyStore = daily,
            hedge = if (p.getBoolean("model_hedge", true)) 2 else 1,
        )
    }

    fun hasUsable(ctx: Context, filter: (ProviderConfig) -> Boolean = { true }) = load(ctx).any { it.usable && filter(it) }

    // ------------------------------------------------------------ utilities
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

    /** Quick test: send a small request, return (seconds, answer). */
    suspend fun test(c: ProviderConfig): Pair<Long, String> {
        val t0 = System.currentTimeMillis()
        val out = provider(c).complete("Reply with JSON only.", "Kembalikan {\"ok\": true}")
        return (System.currentTimeMillis() - t0) to out.take(200)
    }
}
