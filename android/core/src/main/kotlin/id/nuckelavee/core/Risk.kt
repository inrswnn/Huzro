package id.nuckelavee.core

/** Kategori aksi yang TIDAK PERNAH boleh disetujui diam-diam (bagian 16). */
enum class CriticalReason(val label: String) {
    FINANCIAL("Transaksi keuangan"),
    SENSITIVE_DATA("Sending sensitive information"),
    PRIVATE_SHARE("Sharing personal data"),
    CREDENTIALS("Changing account credentials"),
    PERMISSION_GRANT("Granting sensitive permissions"),
    IRREVERSIBLE("Irreversible account action"),
}

/** Pratinjau persetujuan: APA yang terjadi, KENAPA, DATA apa yang terlibat, AKIBAT yang mungkin. */
data class ApprovalPreview(
    val what: String,
    val why: String,
    val data: String,
    val consequences: String,
    val risk: Risk,
    val critical: CriticalReason? = null,
) {
    fun text(): String = buildString {
        append("Apa: ").append(what)
        if (why.isNotBlank()) append("\nKenapa: ").append(why)
        if (data.isNotBlank()) append("\nData: ").append(data)
        append("\nAkibat: ").append(consequences)
        append("\nRisiko: ").append(risk.name).append(critical?.let { " — ${it.label}" }.orEmpty())
    }
}

/**
 * Pengklasifikasi risiko: menaikkan (tidak pernah menurunkan) risiko langkah berdasarkan isi nyata —
 * tombol yang diketuk, teks yang diketik, aplikasi/layar, dan nominal uang.
 */
object RiskClassifier {
    private val credential = Regex("(?i)(ubah|ganti|reset|change|update|set)\\s*(kata\\s*sandi|sandi|password|passcode|pin|email|nomor\\s*hp|2fa|two.?factor|keamanan)|kata sandi baru|new password")
    private val irreversible = Regex("(?i)(hapus|delete|tutup|close|deactivate|nonaktifkan)\\s*(akun|account)|factory reset|reset pabrik|keluar dari semua|log ?out (of )?all|hapus permanen|delete permanently|kosongkan sampah|empty trash")
    private val permissionUi = Regex("(?i)^(izinkan|allow|while using the app|saat aplikasi digunakan|hanya kali ini|only this time|berikan akses|grant)\\b")
    private val permissionPkgs = setOf("com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.packageinstaller")
    private val privateData = Regex("(?i)\\b(nik|ktp|no\\.? ?rek|rekening|npwp|alamat rumah|tanggal lahir|ibu kandung|paspor|passport|kk\\b|kartu keluarga)\\b")
    private val sharing = Regex("(?i)(bagikan|share|kirim|send|forward|teruskan|unggah|upload)")

    fun criticalReason(step: Step): CriticalReason? {
        val label = step.args["label"].orEmpty() + " " + step.title
        val text = step.args["text"].orEmpty()
        val env = step.environment
        if (step.action == ActionKind.PURCHASE || (step.financial ?: 0L) > 0L) return CriticalReason.FINANCIAL
        if (credential.containsMatchIn(label) || credential.containsMatchIn(text)) return CriticalReason.CREDENTIALS
        if (irreversible.containsMatchIn(label)) return CriticalReason.IRREVERSIBLE
        if (env in permissionPkgs && permissionUi.containsMatchIn(step.args["label"].orEmpty().trim())) return CriticalReason.PERMISSION_GRANT
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH, ActionKind.FILL) && SecretFilter.containsSecret(text)) return CriticalReason.SENSITIVE_DATA
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH) && privateData.containsMatchIn(text)) return CriticalReason.PRIVATE_SHARE
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH) && sharing.containsMatchIn(label) && privateData.containsMatchIn(label)) return CriticalReason.PRIVATE_SHARE
        return null
    }

    /** Naikkan risiko langkah sesuai isi; CRITICAL ditandai di topic supaya terlihat di persetujuan & audit. */
    fun elevate(step: Step): Step {
        val crit = criticalReason(step)
        if (crit != null) return step.copy(risk = Risk.CRITICAL, consequential = true, topic = step.topic ?: "critical:${crit.name}")
        return if (step.action == ActionKind.DELETE && step.risk < Risk.HIGH) step.copy(risk = Risk.HIGH) else step
    }

    fun isCritical(step: Step) = step.risk == Risk.CRITICAL || criticalReason(step) != null

    fun preview(step: Step, why: String = ""): ApprovalPreview {
        val crit = criticalReason(step)
        val text = step.args["text"].orEmpty()
        val target = step.args["ctx"] ?: step.args["number"] ?: step.args["to"]
        val data = buildList {
            if (text.isNotBlank()) add("text \"" + (if (SecretFilter.containsSecret(text)) "[contains a secret]" else text.take(120)) + "\"")
            if (target != null) add("tujuan: $target")
            step.financial?.takeIf { it > 0 }?.let { add("nominal Rp" + "%,d".format(it).replace(',', '.')) }
            if (step.environment.isNotBlank()) add("app: ${step.environment}")
        }.joinToString("; ")
        val consequences = when {
            crit == CriticalReason.FINANCIAL -> "Money leaves and usually can't be pulled back."
            crit == CriticalReason.CREDENTIALS -> "Account access changes; if wrong, you could be locked out."
            crit == CriticalReason.IRREVERSIBLE -> "Can't be undone once run."
            crit == CriticalReason.PERMISSION_GRANT -> "An app gets new access to your data/device."
            crit == CriticalReason.SENSITIVE_DATA || crit == CriticalReason.PRIVATE_SHARE -> "Personal data is sent to someone else and can't be pulled back."
            step.action == ActionKind.SEND || step.action == ActionKind.PUBLISH -> "A message/content is sent in your name."
            step.action == ActionKind.DELETE -> "Data deleted."
            step.action == ActionKind.CONFIGURE -> "Device/app settings change."
            else -> "Small impact and reversible."
        }
        return ApprovalPreview(step.title, why, data, consequences, if (crit != null) Risk.CRITICAL else step.risk, crit)
    }
}
