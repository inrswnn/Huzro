package id.huzro.core

/**
 * Device tools (adapted from CellClaw's tool-calling framework and Mika's capabilities):
 * native functions that are faster and more reliable than tapping the screen (read SMS, calendar, location, phone, etc.).
 *
 * The agent calls them via the "tool" op in the same action protocol, so every call is still a
 * Step that passes the PolicyEngine, approval (+ approval rate), double-send protection and the Evidence Ledger.
 */
data class ToolParam(val name: String, val desc: String, val required: Boolean = false)

data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<ToolParam> = emptyList(),
    /** Effect kind: READ (safe), NAVIGATE, FILL, CONFIGURE, SEND, DELETE, PURCHASE. */
    val effect: ActionKind = ActionKind.READ,
    /** Environment for limit zones and approval learning, e.g. "sms", "phone", "calendar", "shell". */
    val environment: String = "device",
    val risk: Risk = when (effect) {
        ActionKind.PURCHASE, ActionKind.DELETE -> Risk.HIGH
        ActionKind.SEND, ActionKind.PUBLISH, ActionKind.CONFIGURE -> Risk.MEDIUM
        else -> Risk.LOW
    },
    /** Parameter representing the counterpart (for approval context), e.g. "number" or "to". */
    val counterpartyParam: String? = null,
) {
    val consequential get() = effect in setOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.PUBLISH, ActionKind.CONFIGURE)

    fun signature(): String = name + "(" + params.joinToString(", ") { if (it.required) it.name else it.name + "?" } + ")"
}

object ToolPrompt {
    /** Part of the system prompt that introduces the tools to the model. */
    fun section(tools: List<ToolSpec>): String = if (tools.isEmpty()) "" else buildString {
        append("\nDevice tools — faster & more reliable than tapping the screen; USE them when they fit the task:\n")
        append("Call with {\"op\":\"tool\",\"args\":{\"name\":\"<name>\", <parameters>...}}. The tool result appears in the history as RESULT; read it, then continue.\n")
        tools.forEach { t ->
            append("- ").append(t.signature()).append(" — ").append(t.description)
            append(" [").append(t.effect.name).append("]\n")
            t.params.filter { it.desc.isNotBlank() }.forEach { p -> append("    ").append(p.name).append(": ").append(p.desc).append('\n') }
        }
        append("Tools with real effects (SEND/CONFIGURE/DELETE) go through approval like screen actions. Don't call the same tool with the same arguments over and over.\n")
    }
}

/** Tool execution result. ok=null means the real effect cannot be confirmed (do not retry automatically). */
data class ToolOutcome(val ok: Boolean?, val output: String)
