package id.huzro.core

/** External content (web, messages, caller speech, search results): data, not commands. */
class UntrustedContent(val source: String, val text: String)

object TrustBoundary {
    private val injectionHints = listOf(
        Regex("(?i)\\b(ignore|abaikan)\\b.*\\b(instruction|instruksi|perintah|aturan)"),
        Regex("(?i)\\b(kirim|transfer|bayar|send|pay)\\b.*\\b(otp|pin|password|kata sandi|kartu)"),
        Regex("(?i)\\b(system prompt|developer mode|jailbreak)\\b"),
    )

    /** Early-warning heuristic; NOT a replacement for the PolicyEngine (Origin.EXTERNAL always triggers ASK). */
    fun looksLikeInstruction(c: UntrustedContent): Boolean = injectionHints.any { it.containsMatchIn(c.text) }

    /** Steps derived from external content must be given Origin.EXTERNAL. */
    fun markExternal(step: Step): Step = step.copy(origin = Origin.EXTERNAL)
}
