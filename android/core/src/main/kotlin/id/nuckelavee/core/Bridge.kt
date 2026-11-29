package id.nuckelavee.core

import org.yaml.snakeyaml.Yaml
import java.security.MessageDigest

enum class CallPath { A, B }

data class BridgeConfig(
    val enabled: Boolean = false,
    val port: Int = 8765,
    val pingIntervalSec: Int = 15,
    val offlineAfterMissed: Int = 3,
    val maxTurns: Int = 12,
    val silenceTimeoutSec: Int = 8,
    val allowedIntents: Set<String> = setOf("take_message", "ask_purpose", "schedule_callback", "share_business_hours", "transfer_to_owner"),
    val defaultPath: CallPath = CallPath.A,
)

object BridgeConfigLoader {
    @Suppress("UNCHECKED_CAST")
    fun parse(yaml: String): BridgeConfig {
        val ch = (Yaml().load<Map<String, Any?>>(yaml)?.get("call_handling") as? Map<String, Any?>) ?: return BridgeConfig()
        val b = ch["path_b"] as? Map<String, Any?> ?: return BridgeConfig(defaultPath = path(ch["default_path"]))
        val pipe = b["pipeline"] as? Map<String, Any?> ?: emptyMap()
        val hc = b["health_check"] as? Map<String, Any?> ?: emptyMap()
        val d = BridgeConfig()
        return BridgeConfig(
            enabled = b["enabled"] as? Boolean ?: false,
            pingIntervalSec = (hc["ping_interval_seconds"] as? Number)?.toInt() ?: d.pingIntervalSec,
            offlineAfterMissed = (hc["offline_after_missed"] as? Number)?.toInt() ?: d.offlineAfterMissed,
            maxTurns = (pipe["max_turns"] as? Number)?.toInt() ?: d.maxTurns,
            silenceTimeoutSec = (pipe["silence_timeout_seconds"] as? Number)?.toInt() ?: d.silenceTimeoutSec,
            allowedIntents = (b["allowed_intents"] as? List<*>)?.map { it.toString() }?.toSet() ?: d.allowedIntents,
            defaultPath = path(ch["default_path"]),
        )
    }
    private fun path(v: Any?) = if (v?.toString()?.uppercase() == "B") CallPath.B else CallPath.A
}

/** Jembatan mati -> otomatis turun ke Jalur A (fallback_chain). Mengemudi -> tanpa suara dua arah. */
class PathSelector(private val config: BridgeConfig, enabledOverride: Boolean? = null) {
    private val enabled = enabledOverride ?: config.enabled
    @Volatile private var missed = 0
    fun onPong() { missed = 0 }
    fun onPingTimeout() { missed++ }
    fun bridgeOnline() = enabled && missed < config.offlineAfterMissed
    fun choose(situation: Situation): CallPath =
        if (bridgeOnline() && situation != Situation.DRIVING) CallPath.B else CallPath.A
}

object BridgeAuth {
    /** Perbandingan waktu-konstan untuk token bersama (mutual_token). */
    fun matches(expected: String, provided: String): Boolean =
        expected.isNotEmpty() && MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())
}

/** Protokol pesan jembatan <-> HP (JSON teks; audio sebagai base64 pada field "pcm"). Jembatan tidak menyentuh vault. */
object BridgeProtocol {
    const val HELLO = "hello"; const val PING = "ping"; const val PONG = "pong"
    const val AUDIO_IN = "audio_in"; const val AUDIO_OUT = "audio_out"; const val CALL_STATE = "call_state"
    fun msg(type: String, vararg kv: Pair<String, Any?>): String = toJson(mapOf("type" to type) + kv)
}
