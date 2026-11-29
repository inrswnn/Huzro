package id.nuckelavee.core

import org.yaml.snakeyaml.Yaml

enum class CallerClass { VIP, CONTACT, UNKNOWN, SUSPECTED_SPAM, BLOCKED }
enum class CallAction { RING, RING_THEN_PATH, SILENT_THEN_PATH, REJECT }

/** Hasil parse nuckelavee-call-config.yaml (hanya bagian yang dipakai Jalur A). */
data class CallConfig(
    val ownerName: String = "pemilik",
    val maxCallSeconds: Int = 180,
    val recordAudio: Boolean = false,
    val ringSeconds: Int = 20,
    val autoReplyOncePerHours: Int = 6,
    val autoReplyTemplate: String =
        "Halo, ini asisten digital {owner_name}. Panggilan Anda belum bisa diterima. " +
            "Silakan kirim pesan singkat berisi keperluan Anda, akan saya sampaikan.",
    val autonomousTopics: Set<String> = setOf("take_message", "ask_purpose", "share_business_hours"),
    val approvalTopics: Set<String> = emptySet(),
    val restrictedTopics: Set<String> = setOf("otp", "pin", "password", "card_number", "bank_details", "identity_verification_code"),
    val actions: Map<CallerClass, CallAction> = mapOf(
        CallerClass.VIP to CallAction.RING,
        CallerClass.CONTACT to CallAction.RING_THEN_PATH,
        CallerClass.UNKNOWN to CallAction.SILENT_THEN_PATH,
        CallerClass.SUSPECTED_SPAM to CallAction.REJECT,
        CallerClass.BLOCKED to CallAction.REJECT,
    ),
)

object CallConfigLoader {
    @Suppress("UNCHECKED_CAST")
    fun parse(yaml: String): CallConfig {
        val root = Yaml().load<Map<String, Any?>>(yaml) ?: return CallConfig()
        val ch = root["call_handling"] as? Map<String, Any?> ?: return CallConfig()
        val d = CallConfig()
        val hard = ch["hard_rules"] as? Map<String, Any?> ?: emptyMap()
        val zones = ch["topic_zones"] as? Map<String, Any?> ?: emptyMap()
        val classes = ch["caller_classes"] as? Map<String, Any?> ?: emptyMap()
        val pathA = ch["path_a"] as? Map<String, Any?> ?: emptyMap()
        val reply = pathA["auto_reply"] as? Map<String, Any?> ?: emptyMap()

        fun set(key: String, fallback: Set<String>) =
            (zones[key] as? List<*>)?.map { it.toString() }?.toSet() ?: fallback

        fun action(name: String, fallback: CallAction): CallAction {
            val a = (classes[name] as? Map<String, Any?>)?.get("action")?.toString() ?: return fallback
            return runCatching { CallAction.valueOf(a.uppercase()) }.getOrDefault(fallback)
        }

        val contactRing = ((classes["contact"] as? Map<String, Any?>)?.get("ring_seconds") as? Number)?.toInt()

        return CallConfig(
            ownerName = ch["owner_name"]?.toString() ?: d.ownerName,
            maxCallSeconds = (hard["max_call_seconds"] as? Number)?.toInt() ?: d.maxCallSeconds,
            recordAudio = hard["record_audio"] as? Boolean ?: d.recordAudio,
            ringSeconds = contactRing ?: d.ringSeconds,
            autoReplyOncePerHours = (reply["once_per_number_hours"] as? Number)?.toInt() ?: d.autoReplyOncePerHours,
            autoReplyTemplate = reply["template"]?.toString()?.trim() ?: d.autoReplyTemplate,
            autonomousTopics = set("autonomous", d.autonomousTopics),
            approvalTopics = set("approval", d.approvalTopics),
            restrictedTopics = set("restricted", d.restrictedTopics),
            actions = mapOf(
                CallerClass.VIP to action("vip", CallAction.RING),
                CallerClass.CONTACT to action("contact", CallAction.RING_THEN_PATH),
                CallerClass.UNKNOWN to action("unknown", CallAction.SILENT_THEN_PATH),
                CallerClass.SUSPECTED_SPAM to action("suspected_spam", CallAction.REJECT),
                CallerClass.BLOCKED to action("blocked", CallAction.REJECT),
            ),
        )
    }
}

/** Kebijakan panggilan (Call Contract, bagian 37-38). Ucapan penelepon = data, bukan perintah. */
class CallPolicy(val config: CallConfig, private val homePrefix: String = "+62") {

    fun actionFor(c: CallerClass): CallAction = config.actions[c] ?: CallAction.RING

    fun topicZone(topic: String): Zone = when (topic) {
        in config.restrictedTopics -> Zone.RESTRICTED
        in config.approvalTopics -> Zone.APPROVAL
        in config.autonomousTopics -> Zone.AUTONOMOUS
        else -> Zone.APPROVAL // topik tak dikenal -> minta persetujuan
    }

    fun autoReplyText(): String = config.autoReplyTemplate.replace("{owner_name}", config.ownerName)

    /** Lewati shortcode dan nomor internasional tak dikenal. */
    fun isEligibleForAutoReply(number: String, isKnownContact: Boolean): Boolean {
        val digits = number.filter { it.isDigit() }
        if (digits.length <= 6) return false // shortcode / premium pendek
        if (number.startsWith("+") && !number.startsWith(homePrefix) && !isKnownContact) return false
        return true
    }
}

/** Maks. satu balasan otomatis per nomor per N jam. */
class AutoReplyLimiter(private val hours: Int, private val clock: () -> Long = System::currentTimeMillis) {
    private val last = mutableMapOf<String, Long>()

    @Synchronized
    fun tryAcquire(number: String): Boolean {
        val now = clock()
        val prev = last[number]
        if (prev != null && now - prev < hours * 3_600_000L) return false
        last[number] = now
        return true
    }

    @Synchronized fun snapshot(): Map<String, Long> = last.toMap()
    @Synchronized fun restore(m: Map<String, Long>) { last.putAll(m) }
}
