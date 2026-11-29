package id.nuckelavee.core

import java.security.MessageDigest

/** SHA-256 hex of a string. */
private fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * Snapshot identitas untuk preservasi (Identity Vault). Dibangun HANYA dari data pemilik sendiri
 * (profil, gaya bahasa, ringkasan memori, preferensi). Punya hash isi agar keasliannya bisa diverifikasi.
 */
data class IdentitySnapshot(
    val version: Int,
    val createdAt: Long,
    val ownerName: String,
    val deviceId: String,
    /** Dari mana data ini disusun — untuk provenance. */
    val sources: List<String>,
    val profile: String,
    val writingStyle: String,
    val memoryDigest: String,
    val preferences: String,
    val momentCount: Int,
    val memoryCount: Int,
) {
    /** Hash isi — sidik jari unik snapshot ini. */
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
 * Catatan keaslian (provenance). Mengikat snapshot ke pemilik & waktu, dengan hash isi.
 * Keluarga memakai ini untuk memverifikasi bahwa representasi dibangun dari data asli pemilik —
 * dan untuk mendeteksi palsu/impersonator (hash tidak cocok = bukan representasi sah).
 */
data class AuthenticityRecord(
    val snapshotHash: String,
    val ownerName: String,
    val deviceId: String,
    val builtAt: Long,
    val sources: List<String>,
    /** Rantai keaslian: hash catatan sebelumnya (snapshot berurutan tidak bisa diselipi palsu). */
    val previousHash: String = "",
) {
    fun recordHash(): String = sha256("$snapshotHash|$ownerName|$deviceId|$builtAt|$previousHash")

    fun describe(): String = "Digital representation of $ownerName — built from their own data " +
        "(${sources.joinToString(", ")}); authenticity ${snapshotHash.take(12)}…"

    /** true jika snapshot ini sah menurut catatan (hash cocok). */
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
 * Status aktivasi Legacy. Representasi TIDAK PERNAH aktif hanya karena pemilik tidak aktif/online.
 * Harus lewat verifikasi kematian + otorisasi.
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
 * Gerbang aktivasi: state machine dengan syarat yang tidak bisa dilewati.
 * - Butuh dokumen kematian + perwakilan sah + persetujuan.
 * - Ketidakaktifan saja tidak pernah memicu aktivasi.
 * - Setiap langkah tercatat (audit).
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

    /** Laporan kematian — hanya memindahkan ke proses, bukan mengaktifkan. */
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

    /** Otorisasi oleh pihak berwenang/kreator setelah verifikasi. */
    fun authorize(by: String) {
        if (state != ActivationState.VERIFYING) throw LegacyException("Nothing to authorize")
        if (!deathDoc) throw LegacyException("Death not verified")
        authorizedBy = by
        to(ActivationState.AUTHORIZED, "Authorized by $by")
    }

    /** Aktifkan successor — hanya setelah otorisasi, dan hanya dari snapshot yang asli. */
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
 * Identitas publik successor. SELALU menyatakan dirinya representasi digital (transparan),
 * membawa catatan keaslian. Inilah jaminan anti-penyamaran: siapa pun bisa melihat ini representasi,
 * dan keluarga bisa memverifikasi keasliannya.
 */
data class RepresentationIdentity(
    val ownerName: String,
    val record: AuthenticityRecord,
) {
    val isRepresentation = true
    val displayName = "$ownerName (digital representation)"
    /** Kalimat perkenalan wajib di awal interaksi. */
    fun disclosure(): String = "I am a digital representation of $ownerName, built from their own data. I am not $ownerName, and I am not a living person."
    fun authenticityLine(): String = record.describe()
}

/**
 * Vault identitas: menyimpan riwayat snapshot + catatan keaslian berantai.
 * Satu-satunya sumber successor. Transfer ke Legacy memakai snapshot ini.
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

    /** Buat snapshot baru + catatan keaslian berantai. */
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

    /** Verifikasi seluruh rantai: tiap snapshot cocok dengan catatannya, dan rantai tak terputus. */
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

    /** Representasi dari snapshot terbaru (untuk successor). */
    @Synchronized
    fun representation(): RepresentationIdentity? {
        val r = records.lastOrNull() ?: return null
        return RepresentationIdentity(r.ownerName, r)
    }
}
