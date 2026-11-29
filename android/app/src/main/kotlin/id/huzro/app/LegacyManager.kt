package id.huzro.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import id.huzro.core.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** ECDSA P-256 key that lives in the Android Keystore; the private key can never be read out of the phone. */
class KeystoreSigner(private val alias: String) : RecordSigner {
    private val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        if (!ks.containsAlias(alias)) KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
    }

    override val publicKey: String = java.util.Base64.getEncoder().encodeToString(ks.getCertificate(alias).publicKey.encoded)

    override fun sign(data: ByteArray): String = java.util.Base64.getEncoder().encodeToString(
        Signature.getInstance(Signatures.ALGORITHM).run { initSign(ks.getKey(alias, null) as PrivateKey); update(data); sign() })
}

/**
 * Legacy edition: builds an identity snapshot from the owner's own data, keeps it in an encrypted vault with signed
 * authenticity records, anchors the newest record outside the vault, and runs the guardian-based activation gate.
 * The successor is always transparent that it is a representation (no impersonation).
 */
object LegacyManager {
    private lateinit var app: HuzroApp

    /** The owner's signing key (snapshots). */
    val ownerSigner: KeystoreSigner by lazy { KeystoreSigner("huzro_legacy_owner") }
    /** This phone's guardian key: used when this person is a guardian for someone else. */
    val guardianSigner: KeystoreSigner by lazy { KeystoreSigner("huzro_legacy_guardian") }

    // ------------------------------------------------------------ vault encrypted at rest
    private val vaultKey: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("huzro_legacy_vault", null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("huzro_legacy_vault", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, vaultKey)
        return "enc1:" + Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun open(s: String): String? {
        if (!s.startsWith("enc1:")) return s // vault written before encryption
        return runCatching {
            val d = Base64.decode(s.removePrefix("enc1:"), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, vaultKey, GCMParameterSpec(128, d, 0, 12))
            String(c.doFinal(d, 12, d.size - 12))
        }.getOrNull()
    }

    // ------------------------------------------------------------ anchor: on this phone (separate from the vault) and on the server
    private val anchor = object : HeadAnchor {
        override fun publish(version: Int, recordHash: String) {
            app.prefs().edit().putInt("legacy_anchor_v", version).putString("legacy_anchor_h", recordHash).apply()
            Thread { runCatching { publishRemote(version, recordHash) } }.start()
        }
        override fun latest(): Pair<Int, String>? {
            val v = app.prefs().getInt("legacy_anchor_v", 0)
            return if (v == 0) null else v to app.prefs().getString("legacy_anchor_h", "").orEmpty()
        }
    }

    private fun publishRemote(version: Int, hash: String) {
        val p = app.prefs()
        val base = p.getString("vps_url", "").orEmpty().trim().trimEnd('/').ifBlank { VpsLink.DEFAULT_HOME }
        val tok = p.getString("vps_token", "").orEmpty().trim()
        if (tok.isBlank()) return
        val body = toJson(mapOf("version" to version, "hash" to hash)).toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$base/api/legacy/anchor").header("authorization", "Bearer $tok").post(body).build()
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build().newCall(req).execute().close()
    }

    val vault: LegacyVault by lazy {
        val f = File(app.filesDir, "legacy_vault.json")
        LegacyVault({ if (f.exists()) open(f.readText()) else null }, { runCatching { f.writeText(seal(it)) } },
            signer = ownerSigner, anchor = anchor)
    }

    // ------------------------------------------------------------ plan and gate (fully persisted)
    var plan: LegacyPlan?
        get() = app.prefs().getString("legacy_plan", null)?.let { runCatching { LegacyPlan.fromMap(MiniJson.obj(it)) }.getOrNull() }
        set(v) { app.prefs().edit().putString("legacy_plan", v?.let { toJson(it.toMap()) }).apply(); _gate = null }

    private var _gate: ActivationGate? = null
    val gate: ActivationGate
        get() = _gate ?: ActivationGate(plan, onChange = { st, note ->
            saveGate()
            runCatching { app.audit.record("legacy", "", "Activation: ${st.label}", note, st.name, ApprovalStatus.NOT_NEEDED, Risk.HIGH, "legacy") }
            app.saveAudit()
        }, notifyOwner = { Notify.info(app, "Huzro Legacy", "$it Open Legacy and tap \"I am alive\".") }).also { g ->
            app.prefs().getString("legacy_gate", null)?.let { runCatching { g.restore(MiniJson.obj(it)) } }
            _gate = g
        }

    private fun saveGate() { _gate?.let { app.prefs().edit().putString("legacy_gate", toJson(it.toMap())).apply() } }

    fun init(a: HuzroApp) { app = a }

    /** The owner's explicit sign of life (from the notification or the Legacy screen) cancels any activation in progress. */
    fun signOfLife() {
        if (!::app.isInitialized || plan == null) return
        val g = gate
        if (g.state == ActivationState.DEATH_PENDING || g.state == ActivationState.VERIFYING || g.state == ActivationState.AUTHORIZED) {
            g.ownerAlive(); saveGate()
        }
    }

    /** Assembles the snapshot from the profile, language style (twin), memory summary and lifelog, through the privacy filter. */
    fun capture(): IdentitySnapshot {
        val name = app.prefs().getString("owner_name", "")?.ifBlank { "Owner" } ?: "Owner"
        val insights = runCatching { TwinBrain.insights(app) }.getOrDefault(emptyList())
        val parts = SnapshotComposer.compose(name, app.memory.all(), app.lifelog.recent(40), insights)
        val sources = buildList {
            add("profile & confirmed memory (${app.memory.all().size})")
            if (parts.style.length > 20) add("writing style")
            add("life memory (${app.lifelog.all().size} moments)")
            if (parts.preferences.isNotBlank()) add("preferences")
        }
        val snap = vault.capture(name, License.deviceId(app), parts.profile, parts.style, parts.memoryDigest, parts.preferences,
            app.lifelog.all().size, app.memory.all().size, sources)
        runCatching { app.audit.record("legacy", "", "Identity snapshot v${snap.version} captured", snap.contentHash().take(16), "snapshot", ApprovalStatus.NOT_NEEDED, Risk.MEDIUM, "legacy") }
        app.saveAudit()
        return snap
    }

    /** Mandatory transparency: the sentence the successor says at the start of every interaction. */
    fun disclosure(): String? = vault.representation()?.disclosure()
    fun representation(): RepresentationIdentity? = vault.representation()
    fun check(): ChainCheck = vault.check()
    fun authentic(): Boolean = vault.verifyChain()
}
