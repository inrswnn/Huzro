package id.huzro.legacy

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import id.huzro.core.*
import id.huzro.shared.AppLog
import id.huzro.shared.ProviderCatalog
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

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
 * Everything Huzro Legacy keeps, on this phone only:
 * - the identity vault: the owner's own words and memories, each labelled with how it is known (recorded, inferred);
 * - signed identity snapshots with an authenticity chain, anchored outside the vault;
 * - the guardian plan and the activation gate.
 * Files are encrypted with an AES key that lives in the Android Keystore. Key aliases and file names are the same as
 * in the earlier combined app, so snapshots made there keep verifying after the update.
 */
object LegacyStore {
    private lateinit var ctx: Context
    fun prefs(): SharedPreferences = ProviderCatalog.prefs(ctx)

    fun init(c: Context) { ctx = c.applicationContext }

    val ownerSigner: KeystoreSigner by lazy { KeystoreSigner("huzro_legacy_owner") }
    val guardianSigner: KeystoreSigner by lazy { KeystoreSigner("huzro_legacy_guardian") }

    var ownerName: String
        get() = prefs().getString("owner_name", "").orEmpty()
        set(v) { prefs().edit().putString("owner_name", v.trim()).apply() }

    /** The names the owner appears under in chat exports (so their own messages can be told apart). */
    var chatNames: Set<String>
        get() = prefs().getString("owner_chat_names", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        set(v) { prefs().edit().putString("owner_chat_names", v.joinToString(",")).apply() }

    // ------------------------------------------------------------ encryption at rest
    private val fileKey: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("huzro_legacy_vault", null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("huzro_legacy_vault", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, fileKey)
        return "enc1:" + Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun open(s: String): String? {
        if (!s.startsWith("enc1:")) return s
        return runCatching {
            val d = Base64.decode(s.removePrefix("enc1:"), Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, fileKey, GCMParameterSpec(128, d, 0, 12))
            String(c.doFinal(d, 12, d.size - 12))
        }.getOrNull()
    }

    private fun readFile(name: String): String? = File(ctx.filesDir, name).takeIf { it.exists() }?.let { open(it.readText()) }
    private fun writeFile(name: String, text: String) {
        val f = File(ctx.filesDir, name); val tmp = File(ctx.filesDir, "$name.tmp")
        tmp.writeText(seal(text)); tmp.renameTo(f)
    }

    // ------------------------------------------------------------ identity vault (memories)
    private var _vault: IdentityVault? = null
    val vault: IdentityVault
        @Synchronized get() = _vault ?: (readFile("identity_vault.json")?.let { runCatching { IdentityVault.import(it) }.getOrNull() }
            ?: IdentityVault(ownerName.ifBlank { "Owner" })).also { _vault = it }

    /** The owner's own read grant (all scopes); the vault logs every read through it. */
    val ownerGrant: String
        @Synchronized get() {
            val id = prefs().getString("owner_grant", null)
            if (id != null && vault.grants().any { it.id == id && it.active(System.currentTimeMillis()) }) return id
            return vault.grant("owner", VaultScope.values().toSet()).id.also { prefs().edit().putString("owner_grant", it).apply(); saveVault() }
        }

    @Synchronized fun saveVault() { runCatching { writeFile("identity_vault.json", vault.export()) }.onFailure { AppLog.e("Vault not saved", it) } }

    /** A memory written by the owner: their own word, so it is RECORDED and confirmed. */
    fun write(kind: RecordKind, text: String): IdentityRecord =
        vault.record(kind, text.trim(), Evidence.RECORDED, 1.0, author = "owner", confirmed = true).also { saveVault() }

    fun confirm(id: String) { vault.confirm(id); saveVault() }
    fun delete(id: String) { vault.delete(id, "deleted by owner"); saveVault() }

    /** Imports a chat export; only the owner's own messages become their words. */
    fun importChat(text: String, file: String, format: String): VaultImporter.Report {
        val chat = file.substringBeforeLast('.')
        val names = chatNames.ifEmpty { setOf(ownerName) }
        val msgs = when (format) {
            "telegram" -> ChatImport.telegram(text, chat)
            "discord" -> ChatImport.discord(text, chat)
            "plain" -> ChatImport.plain(text, chat, names.first(), System.currentTimeMillis())
            else -> ChatImport.whatsapp(text, chat)
        }
        require(msgs.isNotEmpty()) { "No messages found in this file. Check the format." }
        require(msgs.any { it.sender in names }) {
            "None of the messages are from ${names.joinToString(", ")}. Add the name you use in this chat in Settings."
        }
        return VaultImporter(vault, names).import(msgs, file, format).also { saveVault() }
    }

    fun ownWords(): List<String> = vault.all().filter { it.kind == RecordKind.UTTERANCE && it.evidence == Evidence.RECORDED }
        .sortedBy { it.at }.map { it.text }

    // ------------------------------------------------------------ snapshots and authenticity
    private val anchor = object : HeadAnchor {
        override fun publish(version: Int, recordHash: String) {
            prefs().edit().putInt("legacy_anchor_v", version).putString("legacy_anchor_h", recordHash).apply()
        }
        override fun latest(): Pair<Int, String>? {
            val v = prefs().getInt("legacy_anchor_v", 0)
            return if (v == 0) null else v to prefs().getString("legacy_anchor_h", "").orEmpty()
        }
    }

    val snapshots: LegacyVault by lazy {
        LegacyVault({ readFile("legacy_vault.json") }, { runCatching { writeFile("legacy_vault.json", it) } }, signer = ownerSigner, anchor = anchor)
    }

    /** A snapshot of who the owner is, built only from their own records, through the privacy filter. */
    fun capture(): IdentitySnapshot {
        val name = ownerName.ifBlank { "Owner" }
        val now = System.currentTimeMillis()
        val all = vault.all().filter { it.evidence == Evidence.RECORDED || it.confirmedByOwner }
        val memories = all.filter { it.kind in setOf(RecordKind.PROFILE, RecordKind.MEMORY, RecordKind.VALUE, RecordKind.DECISION, RecordKind.BOUNDARY) }
            .map { r ->
                MemoryItem(r.id, MemoryLayer.LONG_TERM, r.text, r.at, source = "chat",
                    importance = if (r.kind == RecordKind.PROFILE || r.kind == RecordKind.VALUE) 0.9 else 0.6)
            }
        val moments = all.filter { it.kind == RecordKind.MEMORY }.sortedByDescending { it.at }.take(40)
            .map { Moment(it.id, it.at, MomentKind.NOTE, it.text.take(60), it.text) }
        val words = ownWords()
        val style = if (words.size >= 20) StyleProfile.of(words.takeLast(2000)).describe() else null
        val prefs = all.filter { it.kind == RecordKind.PREFERENCE }.map { it.text }
        val parts = SnapshotComposer.compose(name, memories, moments, style, words.takeLast(6).joinToString("\n"), prefs)
        val sources = buildList {
            add("own records (${all.size})")
            if (style != null) add("writing style (${words.size} messages)")
            if (prefs.isNotEmpty()) add("preferences")
        }
        val deviceId = prefs().getString("device_id", null) ?: java.util.UUID.randomUUID().toString().also { prefs().edit().putString("device_id", it).apply() }
        return snapshots.capture(name, deviceId, parts.profile, parts.style, parts.memoryDigest, parts.preferences,
            moments.size, memories.size, sources).also { AppLog.i("Snapshot v${it.version} captured ($now)") }
    }

    fun disclosure(): String = snapshots.representation()?.disclosure()
        ?: "I am a digital representation of ${ownerName.ifBlank { "the owner" }}, built from their own data. I am not ${ownerName.ifBlank { "them" }}, and I am not a living person."

    // ------------------------------------------------------------ guardians and activation
    var plan: LegacyPlan?
        get() = prefs().getString("legacy_plan", null)?.let { runCatching { LegacyPlan.fromMap(MiniJson.obj(it)) }.getOrNull() }
        set(v) { prefs().edit().putString("legacy_plan", v?.let { toJson(it.toMap()) }).apply(); _gate = null }

    private var _gate: ActivationGate? = null
    val gate: ActivationGate
        get() = _gate ?: ActivationGate(plan, onChange = { _, _ -> saveGate() }, notifyOwner = { notify(it) }).also { g ->
            prefs().getString("legacy_gate", null)?.let { runCatching { g.restore(MiniJson.obj(it)) } }
            _gate = g
        }

    private fun saveGate() { _gate?.let { prefs().edit().putString("legacy_gate", toJson(it.toMap())).apply() } }

    /** The owner's explicit sign of life cancels any activation in progress. */
    fun signOfLife() {
        if (plan == null) return
        val g = gate
        if (g.state == ActivationState.DEATH_PENDING || g.state == ActivationState.VERIFYING || g.state == ActivationState.AUTHORIZED) {
            g.ownerAlive(); saveGate()
        }
    }

    private fun notify(text: String) = runCatching {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("legacy", "Huzro Legacy", NotificationManager.IMPORTANCE_HIGH))
        val open = android.app.PendingIntent.getActivity(ctx, 0, android.content.Intent(ctx, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(7, android.app.Notification.Builder(ctx, "legacy").setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Huzro Legacy").setContentText("$text Open Huzro Legacy and tap \"I am alive\".")
            .setContentIntent(open).setAutoCancel(true).build())
    }

    // ------------------------------------------------------------ talk with the digital self
    /**
     * Asks the owner's AI brain to answer as the owner's digital representation, from the owner's own records only.
     * The reply always goes through the representation's transparency rules.
     */
    suspend fun ask(question: String, history: List<Pair<String, String>>): String {
        val name = ownerName.ifBlank { "the owner" }
        val recs = vault.context(ownerGrant, question, 12)
        val words = ownWords()
        val style = if (words.size >= 20) StyleProfile.of(words.takeLast(2000)).describe() else "Not enough messages yet to know the writing style."
        val system = buildString {
            appendLine("You are the digital representation of $name, built only from $name's own records below.")
            appendLine("You are not $name and not a living person; never claim to be. Speak in the first person as a representation would,")
            appendLine("in $name's way of writing: $style")
            appendLine("Use only the records. If they do not cover the question, say plainly that you don't know. Never invent memories,")
            appendLine("never give out passwords, codes, account numbers or other people's private matters.")
            appendLine("Each record shows how it is known; treat 'inferred' and 'uncertain' records as less sure.")
            appendLine()
            appendLine("Records:")
            if (recs.isEmpty()) appendLine("(none match this question)")
            recs.forEach { appendLine("- [${it.evidence.label}; ${it.kind.name.lowercase()}] ${PrivacyFilter.clean(it.text)}") }
        }
        val convo = buildString {
            history.takeLast(6).forEach { (q, a) -> appendLine("Person: $q"); appendLine("Representation: $a") }
            append("Person: $question")
        }
        val out = ProviderCatalog.router(ctx).complete(ModelRequest(system, convo, preferQuality = true))
        val rep = snapshots.representation()
        return rep?.speak(out.trim(), history.isEmpty()) ?: (if (history.isEmpty()) disclosure() + "\n\n" else "") + out.trim()
    }

    // ------------------------------------------------------------ password-protected backup
    private const val ITER = 210_000

    /** The identity vault (not the phone-bound keys) encrypted with a password the owner chooses. */
    fun backup(password: CharArray): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val key = passKey(password, salt)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key)
        val body = toJson(mapOf("owner" to ownerName, "names" to chatNames.toList(), "vault" to vault.export()))
        return toJson(mapOf(
            "format" to "huzro-legacy-backup-1", "kdf" to "PBKDF2WithHmacSHA256", "iter" to ITER,
            "salt" to Base64.encodeToString(salt, Base64.NO_WRAP),
            "data" to Base64.encodeToString(c.iv + c.doFinal(body.toByteArray()), Base64.NO_WRAP),
        ))
    }

    /** Restores a backup; the current vault is replaced only if the password and the vault fingerprint are right. */
    fun restore(text: String, password: CharArray): Int {
        val m = MiniJson.obj(text)
        require(m["format"] == "huzro-legacy-backup-1") { "This is not a Huzro Legacy backup." }
        val salt = Base64.decode(m["salt"].toString(), Base64.NO_WRAP)
        val data = Base64.decode(m["data"].toString(), Base64.NO_WRAP)
        val iter = (m["iter"] as? Number)?.toInt() ?: ITER
        val plain = runCatching {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, passKey(password, salt, iter), GCMParameterSpec(128, data, 0, 12))
            String(c.doFinal(data, 12, data.size - 12))
        }.getOrElse { throw IllegalArgumentException("Wrong password, or the file is damaged.") }
        val b = MiniJson.obj(plain)
        val v = IdentityVault.import(b["vault"].toString())
        synchronized(this) { _vault = v }
        b["owner"]?.toString()?.takeIf { it.isNotBlank() }?.let { ownerName = it }
        (b["names"] as? List<*>)?.map { it.toString() }?.let { chatNames = it.toSet() }
        prefs().edit().remove("owner_grant").apply()
        saveVault()
        return v.all().size
    }

    private fun passKey(password: CharArray, salt: ByteArray, iter: Int = ITER): SecretKeySpec {
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password, salt, iter, 256)).encoded
        return SecretKeySpec(raw, "AES")
    }

    /** Removes the memories (the snapshots and their signing keys stay, so guardians can still verify old snapshots). */
    @Synchronized fun eraseMemories() {
        _vault = IdentityVault(ownerName.ifBlank { "Owner" })
        prefs().edit().remove("owner_grant").apply()
        saveVault()
    }
}
