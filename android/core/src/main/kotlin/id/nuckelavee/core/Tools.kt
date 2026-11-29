package id.nuckelavee.core

/**
 * Tool perangkat (diadaptasi dari kerangka tool-calling CellClaw & kapabilitas Mika):
 * fungsi native yang lebih cepat & andal daripada mengetuk layar (baca SMS, kalender, lokasi, telepon, dll).
 *
 * Agen memanggilnya lewat op "tool" di protokol aksi yang sama, sehingga setiap pemanggilan tetap menjadi
 * Step yang melewati PolicyEngine, persetujuan (+ approval rate), perlindungan kirim-ganda, dan Evidence Ledger.
 */
data class ToolParam(val name: String, val desc: String, val required: Boolean = false)

data class ToolSpec(
    val name: String,
    val description: String,
    val params: List<ToolParam> = emptyList(),
    /** Jenis efek: READ (aman), NAVIGATE, FILL, CONFIGURE, SEND, DELETE, PURCHASE. */
    val effect: ActionKind = ActionKind.READ,
    /** Lingkungan untuk zona batasan & pembelajaran persetujuan, mis. "sms", "phone", "calendar", "shell". */
    val environment: String = "device",
    val risk: Risk = when (effect) {
        ActionKind.PURCHASE, ActionKind.DELETE -> Risk.HIGH
        ActionKind.SEND, ActionKind.PUBLISH, ActionKind.CONFIGURE -> Risk.MEDIUM
        else -> Risk.LOW
    },
    /** Parameter yang mewakili lawan bicara (untuk konteks persetujuan), mis. "number" atau "to". */
    val counterpartyParam: String? = null,
) {
    val consequential get() = effect in setOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.PUBLISH, ActionKind.CONFIGURE)

    fun signature(): String = name + "(" + params.joinToString(", ") { if (it.required) it.name else it.name + "?" } + ")"
}

object ToolPrompt {
    /** Bagian prompt sistem yang memperkenalkan tool ke model. */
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

/** Hasil eksekusi tool. ok=null berarti efek nyata tidak bisa dipastikan (jangan diulang otomatis). */
data class ToolOutcome(val ok: Boolean?, val output: String)
