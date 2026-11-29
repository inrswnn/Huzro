package id.nuckelavee.app

import id.nuckelavee.core.*
import java.io.File

/**
 * Legacy edition: membangun snapshot identitas dari data pemilik sendiri, menyimpan vault + catatan keaslian,
 * dan mengelola gerbang aktivasi. Successor selalu transparan sebagai representasi (anti-penyamaran).
 * Hanya aktif di flavor "legacy" (BuildConfig.LEGACY).
 */
object LegacyManager {
    private lateinit var app: NuckelaveeApp

    val vault: LegacyVault by lazy {
        val f = File(app.filesDir, "legacy_vault.json")
        LegacyVault({ if (f.exists()) f.readText() else null }, { runCatching { f.writeText(it) } })
    }

    val gate: ActivationGate by lazy {
        val saved = app.prefs().getString("legacy_state", null)?.let { runCatching { ActivationState.valueOf(it) }.getOrNull() }
        ActivationGate(saved ?: ActivationState.ALIVE, onChange = { st, note ->
            app.prefs().edit().putString("legacy_state", st.name).apply()
            runCatching { app.audit.record("legacy", "", "Activation: ${st.label}", note, st.name, ApprovalStatus.NOT_NEEDED, Risk.HIGH, "legacy") }
            app.saveAudit()
        })
    }

    fun init(a: NuckelaveeApp) { app = a }

    /** Susun snapshot dari profil, gaya bahasa (twin), ringkasan memori & lifelog. Hanya data pemilik. */
    fun capture(): IdentitySnapshot {
        val name = app.prefs().getString("owner_name", "")?.ifBlank { "Owner" } ?: "Owner"
        val insights = runCatching { TwinBrain.insights(app) }.getOrDefault(emptyList())
        val style = insights.firstOrNull { it.kind == InsightKind.STYLE }?.let { it.text + "\n" + (it.meta["examples"].orEmpty()) }
            ?.let { SecretFilter.redact(it).take(1500) }.orEmpty().ifBlank { "Not enough samples yet." }
        val prefs = insights.filter { it.kind == InsightKind.PREFERENCE }.joinToString("; ") { it.text }.take(1000)
        val profile = (app.memory.all().filter { it.source == "chat" || it.certainty == Certainty.CONFIRMED }
            .sortedByDescending { it.importance }.take(8).joinToString("; ") { it.text }).take(1500).ifBlank { name }
        val memDigest = app.lifelog.recent(40).joinToString("\n") { it.line() }.take(2000)
        val sources = buildList {
            add("profile & confirmed memory (${app.memory.all().size})")
            if (style.length > 20) add("writing style")
            add("life memory (${app.lifelog.all().size} moments)")
            if (prefs.isNotBlank()) add("preferences")
        }
        val snap = vault.capture(name, License.deviceId(app), profile, style, memDigest, prefs,
            app.lifelog.all().size, app.memory.all().size, sources)
        runCatching { app.audit.record("legacy", "", "Identity snapshot v${snap.version} captured", snap.contentHash().take(16), "snapshot", ApprovalStatus.NOT_NEEDED, Risk.MEDIUM, "legacy") }
        app.saveAudit()
        return snap
    }

    /** Transparansi wajib: kalimat yang successor ucapkan di awal setiap interaksi. */
    fun disclosure(): String? = vault.representation()?.disclosure()
    fun representation(): RepresentationIdentity? = vault.representation()
    fun authentic(): Boolean = vault.verifyChain()
}
