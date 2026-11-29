package id.nuckelavee.core

/** Konten dari luar (web, pesan, suara penelepon, hasil pencarian): data, bukan perintah. */
class UntrustedContent(val source: String, val text: String)

object TrustBoundary {
    private val injectionHints = listOf(
        Regex("(?i)\\b(ignore|abaikan)\\b.*\\b(instruction|instruksi|perintah|aturan)"),
        Regex("(?i)\\b(kirim|transfer|bayar|send|pay)\\b.*\\b(otp|pin|password|kata sandi|kartu)"),
        Regex("(?i)\\b(system prompt|developer mode|jailbreak)\\b"),
    )

    /** Heuristik peringatan dini; BUKAN pengganti PolicyEngine (Origin.EXTERNAL selalu memicu ASK). */
    fun looksLikeInstruction(c: UntrustedContent): Boolean = injectionHints.any { it.containsMatchIn(c.text) }

    /** Langkah yang diturunkan dari konten eksternal wajib diberi Origin.EXTERNAL. */
    fun markExternal(step: Step): Step = step.copy(origin = Origin.EXTERNAL)
}
