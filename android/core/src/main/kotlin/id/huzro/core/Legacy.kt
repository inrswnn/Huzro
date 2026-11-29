package id.huzro.core

import java.security.MessageDigest

/** SHA-256 hex of a string. */
private fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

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
    /** Content hash: the unique fingerprint of this snapshot. */
    fun contentHash(): String = sha256(listOf(version, ownerName, deviceId, profile, writingStyle, memoryDigest, preferences,
        momentCount, memoryCount, sources.joinToString("|")).joinToString("\u0001"))

    fun toMap() = mapOf("v" to version, "at" to createdAt, "owner" to ownerName, "dev" to deviceId, "src" to sources,
        "profile" to profile, "style" to writingStyle, "mem" to memoryDigest, "pref" to preferences, "mc" to momentCount, "kc" to memoryCount)

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): IdentitySnapshot? = runCatching {
            IdentitySnapshot((m["v"] as Number).toInt(), (m["at"] as Number).toLong(), m["owner"].toString(), m["dev"].toString(),
                (m["src"] as? List<*>)?.map { it.toString() } ?: emptyList(), m["profile"].toString(), m["style"].toString(),
                m["mem"].toString(), m["pref"].toString(), (m["mc"] as? Number)?.toInt() ?: 0, (m["kc"] as? Number)?.toInt() ?: 0)
        }.getOrNull()
    }
}

/**
 * Authenticity record (provenance). Binds the snapshot to the owner and a time, with a content hash.
 * Family members use it to verify that the representation was built from the owner's genuine data,
 * and to detect fakes/impersonators (hash mismatch = not a legitimate representation).
 */
data class AuthenticityRecord(
    val snapshotHash: String,
    val ownerName: String,
    val deviceId: String,
    val builtAt: Long,
    val sources: List<String>,
    /** Authenticity chain: hash of the previous record (sequential snapshots cannot have a fake inserted). */
    val previousHash: String = "",
) {
    fun recordHash(): String = sha256("$snapshotHash|$ownerName|$deviceId|$builtAt|$previousHash")

    fun describe(): String = "Digital representation of $ownerName — built from their own data " +
        "(${sources.joinToString(", ")}); authenticity ${snapshotHash.take(12)}…"

    /** true if this snapshot is valid according to the record (hash matches). */
    fun verify(snapshot: IdentitySnapshot): Boolean =
        snapshot.contentHash() == snapshotHash && snapshot.ownerName == ownerName && snapshot.deviceId == deviceId

    fun toMap() = mapOf("h" to snapshotHash, "owner" to ownerName, "dev" to deviceId, "at" to builtAt, "src" to sources, "prev" to previousHash)

    companion object {
        fun of(s: IdentitySnapshot, previousHash: String = ""): AuthenticityRecord =
            AuthenticityRecord(s.contentHash(), s.ownerName, s.deviceId, s.createdAt, s.sources, previousHash)

        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): AuthenticityRecord? = runCatching {
            AuthenticityRecord(m["h"].toString(), m["owner"].toString(), m["dev"].toString(), (m["at"] as Number).toLong(),
                (m["src"] as? List<*>)?.map { it.toString() } ?: emptyList(), m["prev"]?.toString().orEmpty())
        }.getOrNull()
    }
}

/**
 * Legacy activation state. The representation is NEVER activated merely because the owner is inactive/offline.
 * It must pass death verification + authorisation.
 */
enum class ActivationState(val label: String) {
    ALIVE("Owner alive — preserving"),
    DEATH_PENDING("Death reported — awaiting documents"),
    VERIFYING("Verifying death & authorization"),
    AUTHORIZED("Authorized — successor can be built"),
    ACTIVE("Representation active"),
    DISPUTED("Disputed — on hold"),
    SUSPENDED("Suspended"),
}

class LegacyException(msg: String) : Exception(msg)

/**
 * Activation gate: a state machine with conditions that cannot be skipped.
 * - Requires a death certificate + a legitimate representative + approval.
 * - Inactivity alone never triggers activation.
 * - Every step is recorded (audit).
 */
class ActivationGate(
    initial: ActivationState = ActivationState.ALIVE,
    private val onChange: (ActivationState, String) -> Unit = { _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var state = initial; private set
    val log = mutableListOf<Pair<Long, String>>()
    var deathDoc = false; private set
    var representative = ""; private set
    var authorizedBy = ""; private set

    private fun to(next: ActivationState, note: String) { state = next; log += clock() to note; onChange(next, note) }

    /** Death report: only moves the process forward, does not activate. */
    fun reportDeath(by: String) {
        if (state != ActivationState.ALIVE && state != ActivationState.SUSPENDED) throw LegacyException("Not in a state to report death: ${state.label}")
        to(ActivationState.DEATH_PENDING, "Death reported by $by")
    }

    fun submitDocuments(representative: String, hasDeathCertificate: Boolean) {
        if (state != ActivationState.DEATH_PENDING) throw LegacyException("No pending death report")
        if (!hasDeathCertificate || representative.isBlank()) throw LegacyException("Death certificate and authorized representative required")
        this.representative = representative; this.deathDoc = true
        to(ActivationState.VERIFYING, "Documents submitted by $representative")
    }

    /** Authorisation by the authorised party/creator after verification. */
    fun authorize(by: String) {
        if (state != ActivationState.VERIFYING) throw LegacyException("Nothing to authorize")
        if (!deathDoc) throw LegacyException("Death not verified")
        authorizedBy = by
        to(ActivationState.AUTHORIZED, "Authorized by $by")
    }

    /** Activate the successor: only after authorisation, and only from a genuine snapshot. */
    fun activate(record: AuthenticityRecord, snapshot: IdentitySnapshot) {
        if (state != ActivationState.AUTHORIZED) throw LegacyException("Activation requires prior authorization")
        if (!record.verify(snapshot)) throw LegacyException("Authenticity check failed — snapshot does not match its record")
        to(ActivationState.ACTIVE, "Activated from authentic snapshot ${snapshot.contentHash().take(12)}…")
    }

    fun dispute(by: String, reason: String) { to(ActivationState.DISPUTED, "Disputed by $by: $reason") }
    fun suspend(reason: String) { to(ActivationState.SUSPENDED, "Suspended: $reason") }

    fun toMap() = mapOf("state" to state.name, "doc" to deathDoc, "rep" to representative, "auth" to authorizedBy,
        "log" to log.map { mapOf("at" to it.first, "note" to it.second) })
}

/**
 * The successor's public identity. ALWAYS states that it is a digital representation (transparent),
 * carries the authenticity record. This is the anti-impersonation guarantee: anyone can see it is a representation,
 * and the family can verify its authenticity.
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
}

/**
 * Identity vault: stores the snapshot history + chained authenticity records.
 * The only source for the successor. Transfer to Legacy uses this snapshot.
 */
class LegacyVault(private val read: () -> String?, private val write: (String) -> Unit, private val clock: () -> Long = System::currentTimeMillis) {
    private val snapshots = ArrayList<IdentitySnapshot>()
    private val records = ArrayList<AuthenticityRecord>()

    init { load() }

    @Suppress("UNCHECKED_CAST")
    private fun load() {
        val root = runCatching { MiniJson.obj(read() ?: "{}") }.getOrNull() ?: return
        (root["snapshots"] as? List<Map<String, Any?>>)?.mapNotNull { IdentitySnapshot.fromMap(it) }?.let { snapshots += it }
        (root["records"] as? List<Map<String, Any?>>)?.mapNotNull { AuthenticityRecord.fromMap(it) }?.let { records += it }
    }

    private fun save() = write(toJson(mapOf("snapshots" to snapshots.map { it.toMap() }, "records" to records.map { it.toMap() })))

    @Synchronized fun snapshots(): List<IdentitySnapshot> = snapshots.toList()
    @Synchronized fun records(): List<AuthenticityRecord> = records.toList()
    @Synchronized fun latest(): IdentitySnapshot? = snapshots.lastOrNull()
    @Synchronized fun latestRecord(): AuthenticityRecord? = records.lastOrNull()

    /** Create a new snapshot + chained authenticity record. */
    @Synchronized
    fun capture(ownerName: String, deviceId: String, profile: String, writingStyle: String, memoryDigest: String,
                preferences: String, momentCount: Int, memoryCount: Int, sources: List<String>): IdentitySnapshot {
        val snap = IdentitySnapshot(snapshots.size + 1, clock(), ownerName, deviceId, sources, profile, writingStyle, memoryDigest, preferences, momentCount, memoryCount)
        val rec = AuthenticityRecord.of(snap, records.lastOrNull()?.recordHash().orEmpty())
        snapshots += snap; records += rec
        if (snapshots.size > 50) { snapshots.subList(0, snapshots.size - 50).clear() }
        if (records.size > 50) { records.subList(0, records.size - 50).clear() }
        save(); return snap
    }

    /** Verify the whole chain: every snapshot matches its record, and the chain is unbroken. */
    @Synchronized
    fun verifyChain(): Boolean {
        if (snapshots.size != records.size) return false
        var prev = ""
        for (i in snapshots.indices) {
            val r = records[i]
            if (!r.verify(snapshots[i])) return false
            if (r.previousHash != prev) return false
            prev = r.recordHash()
        }
        return true
    }

    /** Representation from the latest snapshot (for the successor). */
    @Synchronized
    fun representation(): RepresentationIdentity? {
        val r = records.lastOrNull() ?: return null
        return RepresentationIdentity(r.ownerName, r)
    }
}
