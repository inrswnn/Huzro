package id.huzro.core

/** Huzro features that can each follow the main setting, always ask, or run automatically. */
enum class AutoFeature { CS_REPLIES, POSTING, APP_COMMANDS, SCHEDULED }

/**
 * The owner's "automatic (no asking)" mode. When the owner picks automatic for a feature, an action that would
 * normally wait for approval runs straight away, except the actions below, which always ask:
 * money, deleting, critical actions (credentials, sensitive data, permissions, irreversible), text with links,
 * long numbers, codes or money-transfer words, and anything triggered by someone else's message other than a
 * plain customer reply in an app the owner switched on. Default is "ask".
 */
object AutoMode {
    data class Verdict(val allow: Boolean, val reason: String)

    private val scheduledSources = setOf("routine", "jadwal-lokal", "proaktif", "saran", "recovery")

    fun feature(step: Step, source: String?): AutoFeature = when {
        source == "autopilot" -> AutoFeature.CS_REPLIES
        step.action == ActionKind.PUBLISH -> AutoFeature.POSTING
        source != null && (source in scheduledSources || source.startsWith("trigger:")) -> AutoFeature.SCHEDULED
        else -> AutoFeature.APP_COMMANDS
    }

    private val link = Regex("(?i)https?://|www\\.|\\b[a-z0-9-]+\\.(com|id|net|org|co|io|me|ly|link|app|xyz|site|shop)\\b")
    private val longNumber = Regex("\\d[\\d .-]{5,}\\d")
    /** Codes, passwords and money movement: always ask, whoever wrote the text. */
    private val secretOrMoney = Regex(
        "(?i)\\botp\\b|password|sandi|\\bpin\\b|\\bkode\\b|\\bcode\\b|transfer|rekening|\\bnorek\\b|bayar|payment|\\bva\\b|virtual account"
    )
    /** Promises a customer reply must not make on its own. */
    private val promises = Regex("(?i)\\brp\\.?\\s?\\d|\\bidr\\b|rupiah|refund|diskon|discount|voucher|harga|price|ongkir|\\bcod\\b")

    private fun textOf(step: Step): String =
        listOf("message", "text", "body", "caption").mapNotNull { step.args[it] }.joinToString("\n").trim()

    fun check(step: Step, feature: AutoFeature, auto: Boolean, csApps: Set<String> = emptySet()): Verdict {
        fun no(r: String) = Verdict(false, r)
        if (!auto) return no("Ask-first mode")
        if (step.action == ActionKind.PURCHASE || (step.financial ?: 0L) > 0L) return no("Money is involved")
        if (step.action == ActionKind.DELETE) return no("Deleting always asks")
        if (step.risk == Risk.CRITICAL) return no("Critical action")
        RiskClassifier.criticalReason(step)?.let { return no(it.label) }
        val text = textOf(step)
        if (text.length > 2000) return no("Text is long")
        if (link.containsMatchIn(text)) return no("Text contains a link")
        if (longNumber.containsMatchIn(text)) return no("Text contains a long number")
        if (secretOrMoney.containsMatchIn(text)) return no("Text mentions codes, passwords or money transfers")
        if (feature == AutoFeature.CS_REPLIES || step.origin == Origin.EXTERNAL) {
            // Someone else's message started this: only a plain chat reply, typed in an app the owner switched on.
            if (feature != AutoFeature.CS_REPLIES) return no("Started by someone else's message")
            if (step.action != ActionKind.SEND) return no("Only a chat reply can be sent automatically")
            if (step.environment !in csApps) return no("App not switched on for customer replies")
            if (step.args["tool"] != null || step.args["op"] == "send_sms") return no("Only replies typed in the chat app")
            val msg = step.args["message"].orEmpty().trim()
            if (msg.isEmpty()) return no("Reply text not known")
            if (msg.length > 600) return no("Reply is long")
            if (promises.containsMatchIn(msg)) return no("Reply mentions prices, discounts or refunds")
        }
        return Verdict(true, "Automatic mode")
    }
}
