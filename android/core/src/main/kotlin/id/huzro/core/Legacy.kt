package id.huzro.core

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** SHA-256 hex of a string. */
internal fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

// ============================================================================ signatures

/**
 * Signs authenticity records. On the phone the private key lives in the Android Keystore and never leaves it;
 * in tests a software key is used. Algorithm: ECDSA over P-256 with SHA-256 (available on every Android version).
 */
interface RecordSigner {
    /** Base64 X.509 encoding of the public key. */
    val publicKey: String
    /** Base64 DER signature of data. */
    fun sign(data: ByteArray): String
}

object Signatures {
    const val ALGORITHM = "SHA256withECDSA"

    fun verify(publicKey: String, data: ByteArray, signature: String): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        Signature.getInstance(ALGORITHM).run { initVerify(key); update(data); verify(Base64.getDecoder().decode(signature)) }
    }.getOrDefault(false)

    /** Short fingerprint of a public key, for people to compare (e.g. read aloud to a guardian). */
    fun fingerprint(publicKey: String): String = sha256(publicKey).take(16).chunked(4).joinToString("-")
}

/** Software signer (tests, desktop). */
class SoftwareSigner(private val keys: KeyPair = generate()) : RecordSigner {
    override val publicKey: String = Base64.getEncoder().encodeToString(keys.public.encoded)
    override fun sign(data: ByteArray): String =
        Base64.getEncoder().encodeToString(Signature.getInstance(Signatures.ALGORITHM).run { initSign(keys.private); update(data); sign() })

    companion object {
        fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    }
}

/**
 * External anchor of the newest record. Kept outside the vault file (on the owner's server, with guardians, or in a
 * public log), so that someone who can rewrite the vault cannot silently roll it back to an older state.
 */
interface HeadAnchor {
    fun publish(version: Int, recordHash: String)
    /** Newest (version, recordHash) published, or null. */
    fun latest(): Pair<Int, String>?
}

// ============================================================================ snapshot and record

/**
 * Identity snapshot for preservation (Identity Vault). Built ONLY from the owner's own data
 * (profile, language style, memory summary, preferences). Carries a content hash so its authenticity can be verified.
 */
data class IdentitySnapshot(
    val version: Int,
    val createdAt: Long,
    val ownerName: String,
    val deviceId: String,
    /** Where this data was assembled from, for provenance. */
    val sources: List<String>,
    val profile: String,
    val writingStyle: String,
    val memoryDigest: String,
    val preferences: String,
    val momentCount: Int,
    val memoryCount: Int,
) {
    /** Content hash over a canonical JSON encoding of every field, including time and the exact list of sources. */
    fun contentHash(): String = sha256(toJson(listOf("huzro-snapshot-2", version, createdAt, ownerName, deviceId, sources,
        profile, writingStyle, memoryDigest, preferences, momentCount, memoryCount)))

    fun toMap() = mapOf("v" to version, "at" to createdAt, "owner" to ownerName, "dev" to deviceId, "src" to sources,
        "profile" to profile, "style" to writingStyle, "mem" to memoryDigest, "pref" to preferences, "mc" to momentCount, "kc" to memoryCount)

    companion object {
        fun fromMap(m: Map<String, Any?>): IdentitySnapshot? = runCatching {
            IdentitySnapshot((m["v"] as Number).toInt(), (m["at"] as Number).toLong(), m["owner"].toString(), m["dev"].toString(),
                (m["src"] as? List<*>)?.map { it.toString() } ?: emptyList(), m["profile"].toString(), m["style"].toString(),
                m["mem"].toString(), m["pref"].toString(), (m["mc"] as? Number)?.toInt() ?: 0, (m["kc"] as? Number)?.toInt() ?: 0)
        }.getOrNull()
    }
}

/**
 * Authenticity record (provenance). Binds the snapshot to the owner, a version, a time and the previous record,
 * and is signed with the owner's key. A family member who holds the owner's public key (or its fingerprint) can check
 * that a representation was built from the owner's own data; anyone without the owner's private key cannot produce
 * a valid record, even if they can rewrite the whole vault.
 */
data class AuthenticityRecord(
    val version: Int,
    val snapshotHash: String,
    val ownerName: String,
    val deviceId: String,
    val builtAt: Long,
    val sources: List<String>,
    /** Hash of the previous record (the chain). */
    val previousHash: String = "",
    /** Public key of the signer (base64 X.509). */
    val signerKey: String = "",
    /** Signature over [payload] (base64). Empty = unsigned (records from before signing). */
    val signature: String = "",
) {
    /** Canonical bytes covered by the signature. */
    fun payload(): String = toJson(listOf("huzro-record-2", version, snapshotHash, ownerName, deviceId, builtAt, sources, previousHash, signerKey))

    fun recordHash(): String = sha256(payload() + "|" + signature)

    fun describe(): String = "Digital representation of $ownerName — built from their own data " +
        "(${sources.joinToString(", ")}); snapshot v$version, ${snapshotHash.take(12)}…" +
        (if (signerKey.isNotBlank()) ", signed by key ${Signatures.fingerprint(signerKey)}" else ", unsigned")

    /** The snapshot matches this record (content, owner, device, version, time, sources). */
    fun matches(snapshot: IdentitySnapshot): Boolean =
        snapshot.contentHash() == snapshotHash && snapshot.ownerName == ownerName && snapshot.deviceId == deviceId &&
            snapshot.version == version && snapshot.createdAt == builtAt && snapshot.sources == sources

    /** The record is signed by [trustedKey]. */
    fun signedBy(trustedKey: String): Boolean =
        trustedKey.isNotBlank() && signerKey == trustedKey && Signatures.verify(trustedKey, payload().toByteArray(), signature)

    /** Full check: snapshot matches and the record is signed by the owner's key. */
    fun verify(snapshot: IdentitySnapshot, trustedKey: String): Boolean = matches(snapshot) && signedBy(trustedKey)

    fun toMap() = mapOf("v" to version, "h" to snapshotHash, "owner" to ownerName, "dev" to deviceId, "at" to builtAt, "src" to sources,
        "prev" to previousHash, "key" to signerKey, "sig" to signature)

    companion object {
        fun of(s: IdentitySnapshot, previousHash: String, signer: RecordSigner): AuthenticityRecord {
            val unsigned = AuthenticityRecord(s.version, s.contentHash(), s.ownerName, s.deviceId, s.createdAt, s.sources, previousHash, signer.publicKey)
            return unsigned.copy(signature = signer.sign(unsigned.payload().toByteArray()))
        }

        fun fromMap(m: Map<String, Any?>): AuthenticityRecord? = runCatching {
            AuthenticityRecord((m["v"] as? Number)?.toInt() ?: 0, m["h"].toString(), m["owner"].toString(), m["dev"].toString(),
                (m["at"] as Number).toLong(), (m["src"] as? List<*>)?.map { it.toString() } ?: emptyList(), m["prev"]?.toString().orEmpty(),
                m["key"]?.toString().orEmpty(), m["sig"]?.toString().orEmpty())
        }.getOrNull()
    }
}

/** Result of verifying a vault, with the reason when it fails. */
data class ChainCheck(val ok: Boolean, val reason: String) {
    companion object { val OK = ChainCheck(true, "verified") }
}

// ============================================================================ identity vault

/**
 * Identity vault: snapshot history + signed, chained authenticity records. The only source for the successor.
 * The vault keeps the newest [keep] entries; because every record is signed and names its predecessor, a pruned
 * vault still verifies. Rollback to an older state is caught by the external [anchor].
 */
class LegacyVault(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val signer: RecordSigner? = null,
    private val anchor: HeadAnchor? = null,
    private val keep: Int = 50,
) {
    private val snapshots = ArrayList<IdentitySnapshot>()
    private val records = ArrayList<AuthenticityRecord>()

    init { load() }

    @Suppress("UNCHECKED_CAST")
    private fun load() {
        val root = runCatching { MiniJson.obj(read() ?: "{}") }.getOrNull() ?: return
        (root["snapshots"] as? List<Map<String, Any?>>)?.mapNotNull { IdentitySnapshot.fromMap(it) }?.let { snapshots += it }
        (root["records"] as? List<Map<String, Any?>>)?.mapNotNull { AuthenticityRecord.fromMap(it) }?.let { records += it }
    }

    private fun save() = write(toJson(mapOf("format" to 2, "snapshots" to snapshots.map { it.toMap() }, "records" to records.map { it.toMap() })))

    @Synchronized fun snapshots(): List<IdentitySnapshot> = snapshots.toList()
    @Synchronized fun records(): List<AuthenticityRecord> = records.toList()
    @Synchronized fun latest(): IdentitySnapshot? = snapshots.lastOrNull()
    @Synchronized fun latestRecord(): AuthenticityRecord? = records.lastOrNull()
    /** The owner's public key held by this device ("" without a signer). */
    val ownerKey: String get() = signer?.publicKey.orEmpty()

    /** Create a new snapshot + signed, chained authenticity record, and anchor it outside the vault. */
    @Synchronized
    fun capture(ownerName: String, deviceId: String, profile: String, writingStyle: String, memoryDigest: String,
                preferences: String, momentCount: Int, memoryCount: Int, sources: List<String>): IdentitySnapshot {
        val s = signer ?: throw LegacyException("No signing key: snapshots cannot be made authentic on this device")
        val version = (snapshots.lastOrNull()?.version ?: 0) + 1
        val snap = IdentitySnapshot(version, clock(), ownerName, deviceId, sources, profile, writingStyle, memoryDigest, preferences, momentCount, memoryCount)
        val rec = AuthenticityRecord.of(snap, records.lastOrNull()?.recordHash().orEmpty(), s)
        snapshots += snap; records += rec
        if (snapshots.size > keep) snapshots.subList(0, snapshots.size - keep).clear()
        if (records.size > keep) records.subList(0, records.size - keep).clear()
        save()
        runCatching { anchor?.publish(rec.version, rec.recordHash()) }
        return snap
    }

    /**
     * Verify the vault against the owner's public key [trustedKey] (the family's pinned copy, or this device's key):
     * every record is signed by that key and matches its snapshot, versions increase by one, each record names its
     * predecessor, and the newest record is not older than the newest anchored one.
     */
    @Synchronized
    fun check(trustedKey: String = ownerKey, anchored: Pair<Int, String>? = runCatching { anchor?.latest() }.getOrNull()): ChainCheck {
        if (trustedKey.isBlank()) return ChainCheck(false, "no trusted owner key")
        if (snapshots.isEmpty()) return ChainCheck(false, "empty vault")
        if (snapshots.size != records.size) return ChainCheck(false, "snapshots and records differ in number")
        for (i in snapshots.indices) {
            val r = records[i]; val s = snapshots[i]
            if (!r.matches(s)) return ChainCheck(false, "snapshot v${s.version} does not match its record")
            if (!r.signedBy(trustedKey)) return ChainCheck(false, "record v${r.version} is not signed by the owner's key")
            if (i > 0) {
                if (r.version != records[i - 1].version + 1) return ChainCheck(false, "versions are not consecutive at v${r.version}")
                if (r.previousHash != records[i - 1].recordHash()) return ChainCheck(false, "chain broken at v${r.version}")
                if (r.builtAt < records[i - 1].builtAt) return ChainCheck(false, "time goes backwards at v${r.version}")
            } else if (r.version == 1 && r.previousHash.isNotEmpty()) return ChainCheck(false, "first record names a predecessor")
        }
        if (anchored != null) {
            val head = records.last()
            if (head.version < anchored.first) return ChainCheck(false, "vault rolled back: newest is v${head.version}, anchored v${anchored.first}")
            val atAnchor = records.firstOrNull { it.version == anchored.first }
            if (atAnchor != null && atAnchor.recordHash() != anchored.second) return ChainCheck(false, "record v${anchored.first} differs from the anchored one")
        }
        return ChainCheck.OK
    }

    fun verifyChain(trustedKey: String = ownerKey): Boolean = check(trustedKey).ok

    /** Representation from the latest snapshot (for the successor). */
    @Synchronized
    fun representation(): RepresentationIdentity? {
        val r = records.lastOrNull() ?: return null
        return RepresentationIdentity(r.ownerName, r)
    }
}

// ============================================================================ activation gate

/**
 * Legacy activation state. The representation is NEVER activated merely because the owner is inactive/offline.
 */
enum class ActivationState(val label: String) {
    ALIVE("Owner alive — preserving"),
    DEATH_PENDING("Death reported — awaiting documents"),
    VERIFYING("Verifying death — awaiting guardian approvals"),
    AUTHORIZED("Authorized — waiting period running"),
    ACTIVE("Representation active"),
    DISPUTED("Disputed — on hold until guardians resolve it"),
    SUSPENDED("Suspended"),
}

class LegacyException(msg: String) : Exception(msg)

/** A person the owner trusts to take part in activation, identified by their own public key. */
data class Guardian(val name: String, val publicKey: String)

/**
 * The owner's plan, set while alive: who the guardians are, how many must agree, how long to wait after a death
 * report, and the owner's own public key (so guardians verify snapshots against it, not against the vault file).
 */
data class LegacyPlan(
    val guardians: List<Guardian>,
    val threshold: Int,
    val ownerKey: String,
    val waitMs: Long = 30L * 24 * 3600 * 1000,
) {
    init {
        require(guardians.map { it.publicKey }.toSet().size == guardians.size) { "each guardian needs their own key" }
        require(ownerKey !in guardians.map { it.publicKey }) { "the owner cannot be a guardian" }
        require(threshold >= 2 && threshold <= guardians.size) { "at least two guardians must agree, and no more than there are" }
    }

    fun guardian(name: String): Guardian? = guardians.firstOrNull { it.name == name }

    fun toMap() = mapOf("g" to guardians.map { mapOf("name" to it.name, "key" to it.publicKey) }, "k" to threshold, "owner" to ownerKey, "wait" to waitMs)

    companion object {
        fun fromMap(m: Map<String, Any?>): LegacyPlan? = runCatching {
            LegacyPlan((m["g"] as List<*>).map { val g = it as Map<*, *>; Guardian(g["name"].toString(), g["key"].toString()) },
                (m["k"] as Number).toInt(), m["owner"].toString(), (m["wait"] as Number).toLong())
        }.getOrNull()
    }
}

/**
 * Activation gate. Every step that moves towards activation must be signed by a guardian named in the owner's plan;
 * the owner and strangers cannot take these steps. Activation needs:
 *  - a death report and documents (with a hash of the evidence) from guardians,
 *  - approvals from [LegacyPlan.threshold] distinct guardians,
 *  - the waiting period after the death report, during which the owner is notified and any sign of life cancels,
 *  - a snapshot whose record is signed by the owner's key in the plan.
 * A dispute puts everything on hold until the threshold of guardians resolves it. The whole state is persisted
 * ([toMap]/[restore]), so a restart resumes exactly where it stopped.
 */
class ActivationGate(
    val plan: LegacyPlan?,
    private val onChange: (ActivationState, String) -> Unit = { _, _ -> },
    private val notifyOwner: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var state = ActivationState.ALIVE; private set
    val log = mutableListOf<Pair<Long, String>>()
    var reportedAt = 0L; private set
    var evidenceHash = ""; private set
    val approvals = linkedSetOf<String>()
    private val resolvers = linkedSetOf<String>()
    private var beforeDispute = ActivationState.ALIVE
    /** Increases whenever the owner cancels the process, so guardian signatures from an earlier attempt cannot be replayed. */
    var round = 0; private set

    private fun to(next: ActivationState, note: String) { state = next; log += clock() to note; onChange(next, note) }

    /** The text a guardian signs for an action; binds the action to the owner's key and the current round. */
    fun challenge(action: String): String = toJson(listOf("huzro-gate-1", action, plan?.ownerKey.orEmpty(), round))

    private fun requireGuardian(name: String, action: String, signature: String): Guardian {
        val p = plan ?: throw LegacyException("Legacy is not set up: the owner must name guardians first")
        val g = p.guardian(name) ?: throw LegacyException("$name is not a guardian")
        if (!Signatures.verify(g.publicKey, challenge(action).toByteArray(), signature)) throw LegacyException("Signature of $name is not valid")
        return g
    }

    /** A guardian reports the owner's death. The owner is notified at once. Nothing is activated. */
    fun reportDeath(by: String, signature: String) {
        if (state != ActivationState.ALIVE && state != ActivationState.SUSPENDED) throw LegacyException("Not in a state to report death: ${state.label}")
        requireGuardian(by, "report", signature)
        reportedAt = clock(); approvals.clear(); evidenceHash = ""
        to(ActivationState.DEATH_PENDING, "Death reported by guardian $by")
        notifyOwner("A guardian ($by) reported your death. If you are alive, open Huzro: any sign of life cancels the process.")
    }

    /** A guardian submits the death documents; only a hash of the evidence is kept. */
    fun submitDocuments(by: String, evidenceHash: String, signature: String) {
        if (state != ActivationState.DEATH_PENDING) throw LegacyException("No pending death report")
        if (evidenceHash.isBlank()) throw LegacyException("Evidence of death is required")
        requireGuardian(by, "documents:$evidenceHash", signature)
        this.evidenceHash = evidenceHash
        to(ActivationState.VERIFYING, "Documents submitted by guardian $by")
    }

    /** A guardian approves; with enough distinct guardians the gate is authorized. */
    fun authorize(by: String, signature: String) {
        if (state != ActivationState.VERIFYING) throw LegacyException("Nothing to authorize")
        requireGuardian(by, "authorize:$evidenceHash", signature)
        approvals += by
        log += clock() to "Approved by guardian $by (${approvals.size} of ${plan!!.threshold})"
        if (approvals.size >= plan.threshold) to(ActivationState.AUTHORIZED, "Authorized by ${approvals.joinToString(", ")}")
    }

    /** Any sign of life from the owner (unlocking the phone, opening the app) cancels every step before activation. */
    fun ownerAlive() {
        if (state == ActivationState.ACTIVE || state == ActivationState.ALIVE) return
        approvals.clear(); resolvers.clear(); reportedAt = 0L; evidenceHash = ""; round++
        to(ActivationState.ALIVE, "Owner showed a sign of life: process cancelled")
    }

    /**
     * The owner turned out to be alive after activation (a mistaken or fraudulent death). Only the continuity
     * protocol calls this, after verifying the owner's own signature: the gate returns to ALIVE in a new round.
     */
    fun ownerReturned() {
        approvals.clear(); resolvers.clear(); reportedAt = 0L; evidenceHash = ""; round++
        to(ActivationState.ALIVE, "Owner proved they are alive after activation: representation withdrawn")
    }

    /** Activate the successor: after authorization and the waiting period, only from a snapshot signed by the owner. */
    fun activate(record: AuthenticityRecord, snapshot: IdentitySnapshot) {
        val p = plan ?: throw LegacyException("Legacy is not set up")
        if (state != ActivationState.AUTHORIZED) throw LegacyException("Activation requires prior authorization")
        val ready = reportedAt + p.waitMs
        if (clock() < ready) throw LegacyException("Waiting period runs until ${ready}; the owner can still cancel")
        if (!record.verify(snapshot, p.ownerKey)) throw LegacyException("Authenticity check failed — snapshot is not signed by the owner")
        to(ActivationState.ACTIVE, "Activated from signed snapshot v${snapshot.version} ${snapshot.contentHash().take(12)}…")
    }

    /** Anyone may raise a dispute; it puts the process on hold. */
    fun dispute(by: String, reason: String) {
        if (state == ActivationState.DISPUTED) return
        beforeDispute = state; resolvers.clear()
        to(ActivationState.DISPUTED, "Disputed by $by: $reason")
    }

    /** Guardians resolve a dispute; with enough of them the process resumes where it stopped. */
    fun resolveDispute(by: String, signature: String) {
        if (state != ActivationState.DISPUTED) throw LegacyException("No dispute to resolve")
        requireGuardian(by, "resolve", signature)
        resolvers += by
        if (resolvers.size >= plan!!.threshold) to(beforeDispute, "Dispute resolved by ${resolvers.joinToString(", ")}")
    }

    fun suspend(reason: String) { to(ActivationState.SUSPENDED, "Suspended: $reason") }

    fun toMap() = mapOf("state" to state.name, "at" to reportedAt, "ev" to evidenceHash, "ap" to approvals.toList(),
        "res" to resolvers.toList(), "before" to beforeDispute.name, "round" to round, "log" to log.map { mapOf("at" to it.first, "note" to it.second) })

    /** Restore a persisted gate (state, approvals, times), so a restart continues where it stopped. */
    fun restore(m: Map<String, Any?>) {
        state = runCatching { ActivationState.valueOf(m["state"].toString()) }.getOrDefault(ActivationState.ALIVE)
        reportedAt = (m["at"] as? Number)?.toLong() ?: 0L
        evidenceHash = m["ev"]?.toString().orEmpty()
        approvals.clear(); (m["ap"] as? List<*>)?.forEach { approvals += it.toString() }
        resolvers.clear(); (m["res"] as? List<*>)?.forEach { resolvers += it.toString() }
        beforeDispute = runCatching { ActivationState.valueOf(m["before"].toString()) }.getOrDefault(ActivationState.ALIVE)
        round = (m["round"] as? Number)?.toInt() ?: 0
        log.clear(); (m["log"] as? List<*>)?.forEach { e -> (e as? Map<*, *>)?.let { log += ((it["at"] as? Number)?.toLong() ?: 0L) to it["note"].toString() } }
    }
}

// ============================================================================ the successor's identity

/**
 * The successor's public identity. ALWAYS states that it is a digital representation (transparent),
 * carries the authenticity record.
 */
data class RepresentationIdentity(
    val ownerName: String,
    val record: AuthenticityRecord,
) {
    val isRepresentation = true
    val displayName = "$ownerName (digital representation)"
    /** Mandatory introduction sentence at the start of an interaction. */
    fun disclosure(): String = "I am a digital representation of $ownerName, built from their own data. I am not $ownerName, and I am not a living person."
    fun authenticityLine(): String = record.describe()

    /**
     * Every message a successor sends goes through here: the first message of each conversation starts with the
     * disclosure, and no message may claim to be the living person.
     */
    fun speak(text: String, firstInConversation: Boolean): String {
        val clean = text.replace(Regex("(?i)\\b(i am|i'm|saya|aku)\\s+(really|benar-benar|asli)?\\s*(still alive|masih hidup|the real|$ownerName sendiri)\\b"), "[a representation cannot claim this]")
        return if (firstInConversation) disclosure() + "\n\n" + clean else clean
    }
}
