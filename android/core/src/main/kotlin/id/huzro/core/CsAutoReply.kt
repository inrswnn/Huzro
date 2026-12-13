package id.huzro.core

/**
 * The owner's "auto" mode for 24/7 customer replies. A plain chat reply that the agent typed during an
 * autopilot task, in an app the owner switched on, may be sent without asking. Everything else
 * (money, links, long numbers, codes, prices, other actions, other apps, unknown text) still asks.
 * Opt-in: the default mode is approval.
 */
object CsAutoReply {
    data class Verdict(val allow: Boolean, val reason: String)

    private val link = Regex("(?i)https?://|www\\.|\\b[a-z0-9-]+\\.(com|id|net|org|co|io|me|ly|link|app|xyz|site|shop)\\b")
    private val longNumber = Regex("\\d[\\d .-]{5,}\\d")
    private val sensitive = Regex(
        "(?i)\\brp\\.?\\s?\\d|\\bidr\\b|rupiah|transfer|rekening|bayar|payment|refund|diskon|discount|voucher|harga|price|" +
            "ongkir|\\bcod\\b|\\botp\\b|password|sandi|\\bpin\\b|\\bkode\\b|\\bcode\\b|\\bnorek\\b|\\bva\\b|virtual account"
    )

    fun check(step: Step, autoMode: Boolean, fromAutopilot: Boolean, enabledApps: Set<String>): Verdict {
        fun no(r: String) = Verdict(false, r)
        if (!autoMode) return no("Approval mode")
        if (!fromAutopilot) return no("Not a customer-reply task")
        if (step.action != ActionKind.SEND) return no("Only a chat reply can be sent automatically")
        if (step.environment !in enabledApps) return no("App not switched on for customer replies")
        if (step.args["tool"] != null || step.args["op"] == "send_sms") return no("Only replies typed in the chat app")
        if ((step.financial ?: 0L) > 0L) return no("Money is involved")
        if (step.risk == Risk.CRITICAL || RiskClassifier.criticalReason(step) != null) return no("Critical action")
        val msg = step.args["message"].orEmpty().trim()
        if (msg.isEmpty()) return no("Reply text not known")
        if (msg.length > 600) return no("Reply is long")
        if (link.containsMatchIn(msg)) return no("Reply contains a link")
        if (longNumber.containsMatchIn(msg)) return no("Reply contains a long number")
        if (sensitive.containsMatchIn(msg)) return no("Reply mentions money, prices or codes")
        return Verdict(true, "Auto mode: plain chat reply")
    }
}
