package id.huzro.core

enum class Situation { NORMAL, FOCUS, MEETING, SLEEP, DRIVING }

data class DeviceContext(
    val foregroundApp: String? = null,
    val screenText: String = "",
    val batteryPct: Int? = null,
    val charging: Boolean? = null,
    val online: Boolean? = null,
    val situation: Situation = Situation.NORMAL,
)

/** Context Engine (section 9): relevant context only; data minimisation; secret redaction. */
object ContextEngine {
    fun relevantFor(intent: IntentContract, ctx: DeviceContext, maxScreenChars: Int = 1500): String {
        val needsScreen = intent.allowedActions.isEmpty() ||
            intent.allowedActions.any { it in setOf(ActionKind.READ, ActionKind.NAVIGATE, ActionKind.FILL, ActionKind.VERIFY) }
        val sb = StringBuilder()
        ctx.foregroundApp?.let { sb.append("Active app: ").append(it).append('\n') }
        ctx.online?.let { sb.append("Online: ").append(it).append('\n') }
        sb.append("Situasi: ").append(ctx.situation).append('\n')
        if (needsScreen && ctx.screenText.isNotBlank()) {
            sb.append("<screen>\n").append(SecretFilter.redact(ctx.screenText).take(maxScreenChars)).append("\n</screen>")
        }
        return sb.toString().trim()
    }
}

/** The situation tightens call screening (never loosens it). */
fun CallPolicy.actionFor(c: CallerClass, situation: Situation): CallAction {
    val base = actionFor(c)
    if (c == CallerClass.BLOCKED || c == CallerClass.SUSPECTED_SPAM) return base
    return when (situation) {
        Situation.SLEEP -> if (c == CallerClass.VIP) base else CallAction.SILENT_THEN_PATH
        Situation.MEETING, Situation.FOCUS ->
            if (c == CallerClass.VIP) base else if (base == CallAction.RING_THEN_PATH || base == CallAction.RING) CallAction.SILENT_THEN_PATH else base
        else -> base
    }
}
