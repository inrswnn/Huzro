package id.nuckelavee.app

import id.nuckelavee.core.MiniJson
import id.nuckelavee.core.ModelProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private fun esc(s: String) = buildString {
    for (c in s) when (c) {
        '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
        else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
    }
}

internal fun post(url: String, headers: Map<String, String>, body: String, readTimeoutMs: Int = 120_000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.requestMethod = "POST"; c.connectTimeout = 15_000; c.readTimeout = readTimeoutMs; c.doOutput = true
        c.setRequestProperty("content-type", "application/json")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) error("HTTP $code: ${text.take(200)}")
        return text
    } finally { c.disconnect() }
}

internal fun httpGet(url: String, headers: Map<String, String>, readTimeoutMs: Int = 20_000): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.requestMethod = "GET"; c.connectTimeout = 15_000; c.readTimeout = readTimeoutMs
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) error("HTTP $code: ${text.take(200)}")
        return text
    } finally { c.disconnect() }
}

internal fun jsonEsc(s: String) = esc(s)

class AnthropicProvider(private val key: String, private val model: String, override val id: String = "anthropic") : ModelProvider {
    override suspend fun complete(system: String, user: String): String =
        call("""[{"type":"text","text":"${esc(user)}"}]""", system)

    override suspend fun completeVision(system: String, user: String, jpeg: ByteArray): String {
        val b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
        return call("""[{"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"$b64"}},{"type":"text","text":"${esc(user)}"}]""", system)
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun call(contentJson: String, system: String): String = withContext(Dispatchers.IO) {
        val body = """{"model":"${esc(model)}","max_tokens":1500,"system":"${esc(system)}","messages":[{"role":"user","content":$contentJson}]}"""
        val r = MiniJson.obj(post("https://api.anthropic.com/v1/messages", mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), body))
        ((r["content"] as List<Map<String, Any?>>).firstOrNull { it["type"] == "text" }?.get("text") as? String) ?: error("Empty response")
    }
}

/** Endpoint kompatibel OpenAI (OpenAI, OpenRouter, Gemini-compat, server lokal). baseUrl tanpa /chat/completions. */
class OpenAiCompatProvider(
    override val id: String, private val baseUrl: String, private val key: String, private val model: String,
    private val readTimeoutMs: Int = 120_000,
) : ModelProvider {
    override suspend fun complete(system: String, user: String): String = call("\"${esc(user)}\"", system)

    override suspend fun completeVision(system: String, user: String, jpeg: ByteArray): String {
        val b64 = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
        return call("""[{"type":"text","text":"${esc(user)}"},{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,$b64"}}]""", system)
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun call(contentJson: String, system: String): String = withContext(Dispatchers.IO) {
        val body = """{"model":"${esc(model)}","messages":[{"role":"system","content":"${esc(system)}"},{"role":"user","content":$contentJson}]}"""
        val r = MiniJson.obj(post(baseUrl.trimEnd('/') + "/chat/completions", mapOf("authorization" to "Bearer $key"), body, readTimeoutMs))
        (((r["choices"] as List<Map<String, Any?>>).first()["message"] as Map<String, Any?>)["content"] as? String) ?: error("Empty response")
    }
}
