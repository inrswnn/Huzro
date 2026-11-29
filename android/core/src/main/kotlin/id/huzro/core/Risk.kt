package id.huzro.core

/** Action categories that may NEVER be approved silently (section 16). */
enum class CriticalReason(val label: String) {
    FINANCIAL("Transaksi keuangan"),
    SENSITIVE_DATA("Sending sensitive information"),
    PRIVATE_SHARE("Sharing personal data"),
    CREDENTIALS("Changing account credentials"),
    PERMISSION_GRANT("Granting sensitive permissions"),
    IRREVERSIBLE("Irreversible account action"),
}

/** Approval preview: WHAT happens, WHY, what DATA is involved, the possible EFFECT. */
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
 * Risk classifier: raises (never lowers) a step's risk based on its actual content:
 * the button tapped, the text typed, the app/screen, and money amounts.
 */
object RiskClassifier {
    private val credential = Regex("(?i)(ubah|ganti|reset|change|update|set|turn off|disable|nonaktifkan|matikan|remove|hapus|add|tambah)\\s*(\\w+\\s+){0,2}(kata\\s*sandi|sandi|password|passcode|pin|email|nomor\\s*hp|2fa|two.?factor|two.?step|2.?step|keamanan|verifikasi (dua|2) langkah|passkey|security key|recovery (phone|email)|(nomor|email) pemulihan|pemulihan)|kata sandi baru|new password")
    private val irreversible = Regex("(?i)(hapus|delete|tutup|close|deactivate|nonaktifkan)\\s*(\\w+\\s+){0,2}(akun|account)|factory reset|reset to factory|setelan pabrik|reset pabrik|erase all|hapus semua data|wipe (all|data|device)|keluar dari semua|log ?out (of )?all|hapus permanen|delete permanently|kosongkan sampah|empty trash")
    /** A short code next to a word like "code" or "PIN" in a message is almost certainly a one-time code or PIN. */
    private val codeWord = Regex("(?i)\\b(kode|kodenya|code|otp|pin|verif\\w*|token|sandi|password)\\b")
    private val shortCode = Regex("(?<![\\d.,])\\d{4,8}(?![\\d.,])")
    private val negative = Regex("(?i)^(batal|cancel|back|kembali|tutup|close|not now|nanti|jangan|deny|tolak|don.?t allow|jangan izinkan|keep|biarkan)\\b")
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
        val area = step.args["area"]
        val ownLabel = step.args["label"].orEmpty().trim()
        // Any change on a credential page (a toggle, a new PIN typed into a field) changes how the account is protected.
        if (area == "credential" && step.action != ActionKind.READ && step.action != ActionKind.NAVIGATE && !negative.containsMatchIn(ownLabel)) return CriticalReason.CREDENTIALS
        if (area == "credential" && step.args["op"] == "tap" && !negative.containsMatchIn(ownLabel) && Regex("(?i)^(turn (on|off)|on|off|matikan|nonaktifkan|aktifkan|enable|disable|remove|hapus|save|simpan|confirm|konfirmasi|ok|done|selesai|lanjut|continue|ubah|change|tambah|add)").containsMatchIn(ownLabel)) return CriticalReason.CREDENTIALS
        if (step.action == ActionKind.FILL && Regex("(?i)(password|sandi|pin|passcode)").containsMatchIn(step.args["field"].orEmpty())) return CriticalReason.CREDENTIALS
        if (irreversible.containsMatchIn(label)) return CriticalReason.IRREVERSIBLE
        if (env in permissionPkgs && permissionUi.containsMatchIn(step.args["label"].orEmpty().trim())) return CriticalReason.PERMISSION_GRANT
        // Special access in Settings (accessibility, notification access, unknown apps, device admin...) and sign-in consent screens.
        if ((area == "permission" || area == "oauth") && step.args["op"] == "tap" && ownLabel.isNotEmpty() && !negative.containsMatchIn(ownLabel) &&
            Regex("(?i)(allow|izinkan|permit|use |gunakan|activate|aktifkan|turn on|on$|enable|continue|lanjutkan|authori[sz]e|accept|terima|grant|ok)").containsMatchIn(ownLabel)) return CriticalReason.PERMISSION_GRANT
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH, ActionKind.FILL) && (SecretFilter.containsSecret(text) || (codeWord.containsMatchIn(text) && shortCode.containsMatchIn(text)))) return CriticalReason.SENSITIVE_DATA
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH) && privateData.containsMatchIn(text)) return CriticalReason.PRIVATE_SHARE
        if (step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH) && sharing.containsMatchIn(label) && privateData.containsMatchIn(label)) return CriticalReason.PRIVATE_SHARE
        return null
    }

    /** Raise the step's risk according to its content; CRITICAL is marked in the topic so it shows in approvals and the audit. */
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
