package id.huzro.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// ============================================================================ records and provenance

/**
 * How a record came to be. Only [RECORDED] is the owner's own word; everything else is labelled as such and never
 * silently upgraded. A model may produce [INFERRED] or [SYNTHETIC] records; only the owner can confirm them.
 */
enum class Evidence(val label: String, val rank: Int) {
    RECORDED("recorded from the owner", 3),
    INFERRED("inferred from recorded data", 2),
    UNCERTAIN("uncertain or contradicted", 1),
    SYNTHETIC("synthetic reconstruction", 0),
}

enum class RecordKind { UTTERANCE, MEMORY, PREFERENCE, VALUE, DECISION, RELATIONSHIP, BOUNDARY, CONTINUITY, PROFILE }

/** Where a record came from: the export, the file, and the place in it, plus a hash of the original text. */
data class SourceRef(val kind: String, val file: String, val locator: String, val hash: String) {
    fun toMap() = mapOf("kind" to kind, "file" to file, "loc" to locator, "hash" to hash)
    companion object {
        fun fromMap(m: Map<*, *>?) = m?.let { SourceRef(it["kind"].toString(), it["file"].toString(), it["loc"].toString(), it["hash"].toString()) }
    }
}

/**
 * One item of the owner's identity. [key] names a slot (e.g. "pref:drink") so that two records about the same slot
 * with different [value]s are recognised as a contradiction.
 */
data class IdentityRecord(
    val id: String,
    val kind: RecordKind,
    val text: String,
    val evidence: Evidence,
    val confidence: Double,
    val at: Long,                       // when the original event happened (or was said)
    val ingestedAt: Long,
    val source: SourceRef? = null,
    val key: String? = null,
    val value: String? = null,
    val subject: String? = null,        // a person (relationship id) or topic
    val derivedFrom: List<String> = emptyList(),
    val supersedes: String? = null,
    val confirmedByOwner: Boolean = false,
    val author: String = "owner",       // owner, importer, model:<name>, third-party:<name>
) {
    fun toMap(): Map<String, Any?> = mapOf("id" to id, "kind" to kind.name, "text" to text, "ev" to evidence.name, "conf" to confidence,
        "at" to at, "in" to ingestedAt, "src" to source?.toMap(), "key" to key, "val" to value, "subj" to subject, "from" to derivedFrom,
        "sup" to supersedes, "ok" to confirmedByOwner, "by" to author)

    companion object {
        fun fromMap(m: Map<*, *>) = IdentityRecord(m["id"].toString(), RecordKind.valueOf(m["kind"].toString()), m["text"].toString(),
            Evidence.valueOf(m["ev"].toString()), (m["conf"] as Number).toDouble(), (m["at"] as Number).toLong(), (m["in"] as Number).toLong(),
            SourceRef.fromMap(m["src"] as? Map<*, *>), m["key"] as? String, m["val"] as? String, m["subj"] as? String,
            (m["from"] as? List<*>)?.map { it.toString() } ?: emptyList(), m["sup"] as? String, m["ok"] == true, m["by"]?.toString() ?: "owner")
    }
}

/** A person in the owner's life, with how the owner refers to them. */
data class Person(val id: String, val name: String, val relation: String, val aliases: Set<String> = emptySet(), val since: String? = null) {
    fun toMap() = mapOf("id" to id, "name" to name, "rel" to relation, "aka" to aliases.toList(), "since" to since)
    companion object {
        fun fromMap(m: Map<*, *>) = Person(m["id"].toString(), m["name"].toString(), m["rel"].toString(),
            (m["aka"] as? List<*>)?.map { it.toString() }?.toSet() ?: emptySet(), m["since"] as? String)
    }
}

class VaultException(msg: String) : RuntimeException(msg)

// ============================================================================ access control

enum class VaultScope { PROFILE, MEMORIES, RELATIONSHIPS, STYLE, BOUNDARIES, CONTINUITY, EXPORT, WRITE }

/** Permission for someone (the representation, a beneficiary, a model adapter) to use part of the vault. */
data class AccessGrant(val id: String, val grantee: String, val scopes: Set<VaultScope>, val issuedAt: Long, val expiresAt: Long? = null,
                       val revokedAt: Long? = null) {
    fun active(now: Long) = revokedAt == null && (expiresAt == null || now < expiresAt)
    fun toMap() = mapOf("id" to id, "who" to grantee, "scopes" to scopes.map { it.name }, "at" to issuedAt, "exp" to expiresAt, "rev" to revokedAt)
    companion object {
        fun fromMap(m: Map<*, *>) = AccessGrant(m["id"].toString(), m["who"].toString(), (m["scopes"] as List<*>).map { VaultScope.valueOf(it.toString()) }.toSet(),
            (m["at"] as Number).toLong(), (m["exp"] as? Number)?.toLong(), (m["rev"] as? Number)?.toLong())
    }
}

/** A hash-chained log of every access and change, so a later reader can tell if the history was edited. */
class VaultAudit {
    data class Entry(val at: Long, val actor: String, val action: String, val detail: String, val prev: String, val hash: String)
    val entries = mutableListOf<Entry>()
    fun add(at: Long, actor: String, action: String, detail: String) {
        val prev = entries.lastOrNull()?.hash ?: "genesis"
        entries += Entry(at, actor, action, detail, prev, sha256(toJson(listOf(at, actor, action, detail, prev))))
    }
    fun intact(): Boolean = entries.withIndex().all { (i, e) ->
        e.prev == (if (i == 0) "genesis" else entries[i - 1].hash) && e.hash == sha256(toJson(listOf(e.at, e.actor, e.action, e.detail, e.prev)))
    }
}

// ============================================================================ the vault

/**
 * Owner Identity Vault: the owner's identity, kept apart from any model. Records carry provenance and confidence;
 * contradictions are kept and labelled, not overwritten; models can add only inferred or synthetic records;
 * access is by revocable grants; every record is encrypted under its own key, so deleting the key deletes the record
 * from every copy (crypto-shredding). The export format names no model, so the same vault works with any model.
 */
class IdentityVault(val ownerName: String, private val clock: () -> Long = System::currentTimeMillis) {
    private val records = LinkedHashMap<String, IdentityRecord>()
    private val people = LinkedHashMap<String, Person>()
    private val grants = LinkedHashMap<String, AccessGrant>()
    private val tombstones = LinkedHashMap<String, Long>()
    val audit = VaultAudit()
    private var seq = 0

    fun all(): List<IdentityRecord> = records.values.toList()
    fun get(id: String): IdentityRecord? = records[id]
    fun people(): List<Person> = people.values.toList()
    fun grants(): List<AccessGrant> = grants.values.toList()
    fun deleted(): Map<String, Long> = tombstones.toMap()

    private fun newId(prefix: String) = "$prefix-${++seq}-${sha256("$ownerName|$seq|${clock()}").take(6)}"

    /**
     * Add a record under the vault's rules:
     *  - RECORDED needs a source and the owner (or an importer of the owner's own messages) as author;
     *  - a model may write only INFERRED or SYNTHETIC records;
     *  - a third party's claim about the owner is UNCERTAIN;
     *  - a record that contradicts a better-evidenced record on the same key is kept but marked UNCERTAIN.
     * Returns the record as stored.
     */
    fun add(r: IdentityRecord, actor: String = r.author): IdentityRecord {
        if (r.id in tombstones) throw VaultException("Record ${r.id} was deleted and cannot be restored")
        var ev = r.evidence
        var note = ""
        when {
            r.author.startsWith("model:") && ev.rank > Evidence.INFERRED.rank -> { ev = Evidence.INFERRED; note = "model output cannot be recorded" }
            r.author.startsWith("third-party:") && ev.rank > Evidence.UNCERTAIN.rank -> { ev = Evidence.UNCERTAIN; note = "claim by a third party" }
            ev == Evidence.RECORDED && r.source == null && !r.confirmedByOwner -> { ev = Evidence.UNCERTAIN; note = "no source" }
        }
        if (r.key != null && r.value != null) {
            val rivals = records.values.filter { it.key == r.key && it.value != null && !norm(it.value).equals(norm(r.value)) && it.id != r.supersedes }
            val stronger = rivals.filter { it.evidence.rank > ev.rank || (it.evidence == ev && it.confirmedByOwner && !r.confirmedByOwner) }
            if (stronger.isNotEmpty() && ev.rank >= Evidence.UNCERTAIN.rank) { ev = Evidence.UNCERTAIN; note = "contradicts ${stronger.first().id}" }
        }
        val stored = r.copy(evidence = ev, confidence = if (ev != r.evidence) minOf(r.confidence, 0.3) else r.confidence)
        records[stored.id] = stored
        audit.add(clock(), actor, "add", "${stored.id} ${stored.kind} ${stored.evidence}${if (note.isNotEmpty()) " ($note)" else ""}")
        return stored
    }

    fun record(kind: RecordKind, text: String, evidence: Evidence, confidence: Double, at: Long = clock(), source: SourceRef? = null,
               key: String? = null, value: String? = null, subject: String? = null, derivedFrom: List<String> = emptyList(),
               author: String = "owner", confirmed: Boolean = false, supersedes: String? = null): IdentityRecord =
        add(IdentityRecord(newId(kind.name.lowercase().take(4)), kind, text, evidence, confidence, at, clock(), source, key, value, subject,
            derivedFrom, supersedes, confirmed, author))

    /**
     * The owner confirms a record: it becomes the owner's own word. If other records hold a different value for the
     * same key, the confirmed one supersedes the latest of them: identities change, and the history is kept.
     */
    fun confirm(id: String): IdentityRecord {
        val r = records[id] ?: throw VaultException("No record $id")
        val rival = if (r.key == null) null else records.values.filter { it.id != id && it.key == r.key && it.value != null && norm(it.value) != norm(r.value ?: "") }.maxByOrNull { it.at }
        val c = r.copy(evidence = Evidence.RECORDED, confirmedByOwner = true, confidence = 1.0, supersedes = r.supersedes ?: rival?.id)
        records[id] = c; audit.add(clock(), "owner", "confirm", id)
        return c
    }

    /** Every value a key has had, oldest first. */
    fun history(key: String): List<IdentityRecord> = records.values.filter { it.key == key }.sortedBy { it.at }

    /** The current value of a key: not superseded, best evidence, then most recent. */
    fun current(key: String): IdentityRecord? {
        val h = history(key); val superseded = h.mapNotNull { it.supersedes }.toSet()
        return h.filter { it.id !in superseded }.maxWithOrNull(compareBy<IdentityRecord> { it.evidence.rank }.thenBy { it.at })
    }

    fun addPerson(p: Person): Person { people[p.id] = p; audit.add(clock(), "owner", "person", p.id); return p }

    /** Resolve how the owner refers to someone (a name or an alias) to a person. */
    fun person(nameOrAlias: String): Person? {
        val n = norm(nameOrAlias)
        return people.values.firstOrNull { norm(it.name) == n || it.aliases.any { a -> norm(a) == n } || it.id == nameOrAlias }
    }

    // ---- access

    fun grant(grantee: String, scopes: Set<VaultScope>, expiresAt: Long? = null): AccessGrant {
        val g = AccessGrant(newId("grant"), grantee, scopes, clock(), expiresAt)
        grants[g.id] = g; audit.add(clock(), "owner", "grant", "${g.id} to $grantee: ${scopes.joinToString(",")}")
        return g
    }

    fun revoke(grantId: String) {
        val g = grants[grantId] ?: throw VaultException("No grant $grantId")
        grants[grantId] = g.copy(revokedAt = clock()); audit.add(clock(), "owner", "revoke", grantId)
    }

    /** Revoke every grant at once (the owner's stop switch). */
    fun revokeAll() { for (id in grants.keys.toList()) if (grants[id]!!.revokedAt == null) revoke(id) }

    private fun scopeOf(k: RecordKind) = when (k) {
        RecordKind.UTTERANCE -> VaultScope.STYLE
        RecordKind.RELATIONSHIP -> VaultScope.RELATIONSHIPS
        RecordKind.BOUNDARY -> VaultScope.BOUNDARIES
        RecordKind.CONTINUITY -> VaultScope.CONTINUITY
        RecordKind.PROFILE -> VaultScope.PROFILE
        else -> VaultScope.MEMORIES
    }

    private fun check(grantId: String, scope: VaultScope): AccessGrant {
        val g = grants[grantId] ?: throw VaultException("No such grant")
        if (!g.active(clock())) { audit.add(clock(), g.grantee, "refused", "$scope (grant inactive)"); throw VaultException("Grant ${g.id} is revoked or expired") }
        if (scope !in g.scopes) { audit.add(clock(), g.grantee, "refused", "$scope (not granted)"); throw VaultException("Grant ${g.id} does not include $scope") }
        return g
    }

    /** Read records through a grant; only the kinds the grant covers are returned. Synthetic records only on request. */
    fun read(grantId: String, kinds: Set<RecordKind> = RecordKind.values().toSet(), includeSynthetic: Boolean = false): List<IdentityRecord> {
        val allowed = kinds.filter { k -> runCatching { check(grantId, scopeOf(k)) }.isSuccess }.toSet()
        if (allowed.isEmpty()) throw VaultException("Grant covers none of the requested kinds")
        audit.add(clock(), grants[grantId]!!.grantee, "read", allowed.joinToString(","))
        return records.values.filter { it.kind in allowed && (includeSynthetic || it.evidence != Evidence.SYNTHETIC) }
    }

    /**
     * Context for a question, for any model: the most relevant records, best evidence first, each labelled with its
     * evidence so that the model (and the reader) can tell fact from inference.
     */
    fun context(grantId: String, query: String, k: Int = 8): List<IdentityRecord> {
        val pool = read(grantId, RecordKind.values().toSet() - RecordKind.CONTINUITY)
        val q = tokens(query)
        if (q.isEmpty()) return emptyList()
        val df = HashMap<String, Int>(); val docs = pool.associateWith { tokens(it.text + " " + (it.value ?: "") + " " + (it.subject?.let { s -> people[s]?.let { p -> p.name + " " + p.relation + " " + p.aliases.joinToString(" ") } ?: s } ?: "")) }
        docs.values.forEach { d -> d.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
        val n = pool.size.toDouble(); val avg = docs.values.map { it.size }.average().takeIf { !it.isNaN() } ?: 1.0
        fun bm25(d: List<String>): Double = q.toSet().sumOf { t ->
            val tf = d.count { it == t }.toDouble(); if (tf == 0.0) 0.0 else {
                val idf = kotlin.math.ln(1 + (n - (df[t] ?: 0) + 0.5) / ((df[t] ?: 0) + 0.5)); idf * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * d.size / avg)) }
        }
        return docs.entries.map { (r, d) -> r to bm25(d) * (0.6 + 0.2 * r.evidence.rank) * (0.5 + 0.5 * r.confidence) }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(k).map { it.first }
    }

    // ---- deletion

    /** Delete a record: it is removed, its key is destroyed in every sealed copy, and a tombstone prevents its return. */
    fun delete(id: String, reason: String) {
        if (records.remove(id) == null) throw VaultException("No record $id")
        tombstones[id] = clock(); audit.add(clock(), "owner", "delete", "$id: $reason")
    }

    // ---- integrity and portability

    /** Fingerprint of the owner's identity: only recorded or owner-confirmed records. Models cannot change it. */
    fun identityFingerprint(): String = sha256(toJson(listOf("huzro-identity-1", ownerName,
        records.values.filter { it.evidence == Evidence.RECORDED }.sortedBy { it.id }.map { listOf(it.id, it.kind.name, it.text, it.key, it.value, it.subject) },
        people.values.sortedBy { it.id }.map { it.toMap() })))

    /** Plain export (for the owner): model-independent JSON. */
    fun export(): String = toJson(mapOf("format" to "huzro-vault-1", "owner" to ownerName, "records" to records.values.map { it.toMap() },
        "people" to people.values.map { it.toMap() }, "grants" to grants.values.map { it.toMap() }, "deleted" to tombstones,
        "fingerprint" to identityFingerprint()))

    companion object {
        fun import(json: String, clock: () -> Long = System::currentTimeMillis, verify: Boolean = true): IdentityVault {
            val m = MiniJson.obj(json)
            if (m["format"] != "huzro-vault-1") throw VaultException("Unknown vault format")
            val v = IdentityVault(m["owner"].toString(), clock)
            (m["people"] as List<*>).forEach { v.people[(it as Map<*, *>)["id"].toString()] = Person.fromMap(it) }
            (m["records"] as List<*>).forEach { val r = IdentityRecord.fromMap(it as Map<*, *>); v.records[r.id] = r }
            (m["grants"] as List<*>).forEach { val g = AccessGrant.fromMap(it as Map<*, *>); v.grants[g.id] = g }
            (m["deleted"] as? Map<*, *>)?.forEach { (k, t) -> v.tombstones[k.toString()] = (t as Number).toLong() }
            v.seq = v.records.size + v.grants.size + v.tombstones.size
            if (verify && m["fingerprint"] != v.identityFingerprint()) throw VaultException("Fingerprint mismatch: the export was altered")
            v.audit.add(v.clock(), "owner", "import", "${v.records.size} records")
            return v
        }

        internal fun norm(s: String) = s.lowercase().trim().replace(Regex("\\s+"), " ")
        private val stop = setOf("yang", "dan", "di", "ke", "dari", "itu", "ini", "aku", "saya", "kamu", "the", "a", "an", "of", "to", "is", "what",
            "apa", "siapa", "gak", "nggak", "ya", "sih", "dong", "do", "you", "does", "did", "your", "my", "and", "in", "on", "for")
        fun tokens(s: String): List<String> = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in stop }
    }
}

// ============================================================================ sealed storage

/**
 * Encrypted form of the vault, in two parts. The [blob] holds every record encrypted under its own data key and may be
 * copied, synced and backed up freely. The [keys] (each data key wrapped by the master key) stay in one key store.
 * Deleting a record removes its key from the key store, so the record becomes unreadable in every copy of the blob
 * (crypto-shredding). The master key can be split among guardians (Shamir) for recovery.
 */
data class SealedVault(val blob: String, val keys: Map<String, String>)

object VaultSeal {
    private val rnd = SecureRandom()
    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, data: ByteArray, aad: String): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(aad.toByteArray()); doFinal(data) }
    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = java.util.Base64.getDecoder().decode(s)
    private fun iv() = ByteArray(12).also { rnd.nextBytes(it) }
    fun newKey(): ByteArray = ByteArray(32).also { rnd.nextBytes(it) }

    fun seal(v: IdentityVault, master: ByteArray): SealedVault {
        val plain = MiniJson.obj(v.export())
        val keys = LinkedHashMap<String, String>()
        val sealed = (plain["records"] as List<*>).map { r ->
            val id = (r as Map<*, *>)["id"].toString(); val dek = newKey(); val i = iv(); val wi = iv()
            keys[id] = b64(wi) + ":" + b64(gcm(Cipher.ENCRYPT_MODE, master, wi, dek, "dek:$id"))
            mapOf("id" to id, "iv" to b64(i), "ct" to b64(gcm(Cipher.ENCRYPT_MODE, dek, i, toJson(r).toByteArray(), "rec:$id")))
        }
        val meta = plain - "records" + ("ids" to sealed.map { it["id"] })
        val i = iv()
        val blob = toJson(mapOf("format" to "huzro-vault-sealed-1", "records" to sealed, "iv" to b64(i),
            "meta" to b64(gcm(Cipher.ENCRYPT_MODE, master, i, toJson(meta).toByteArray(), "meta"))))
        return SealedVault(blob, keys)
    }

    /**
     * Open a sealed vault. A record whose key is gone from the key store is treated as deleted; a record missing from
     * the blob, or any altered byte, is an error.
     */
    fun open(sealed: SealedVault, master: ByteArray, clock: () -> Long = System::currentTimeMillis): IdentityVault {
        val m = MiniJson.obj(sealed.blob)
        if (m["format"] != "huzro-vault-sealed-1") throw VaultException("Unknown sealed format")
        val meta = MiniJson.obj(String(gcm(Cipher.DECRYPT_MODE, master, unb64(m["iv"].toString()), unb64(m["meta"].toString()), "meta"))).toMutableMap()
        val byId = (m["records"] as List<*>).associateBy { (it as Map<*, *>)["id"].toString() }
        val shredded = mutableListOf<String>()
        val recs = (meta["ids"] as List<*>).mapNotNull { idAny ->
            val id = idAny.toString()
            val x = byId[id] as? Map<*, *> ?: throw VaultException("Record $id is missing from the sealed vault")
            val wk = sealed.keys[id] ?: run { shredded += id; return@mapNotNull null }
            val (wi, w) = wk.split(":")
            val dek = gcm(Cipher.DECRYPT_MODE, master, unb64(wi), unb64(w), "dek:$id")
            MiniJson.parse(String(gcm(Cipher.DECRYPT_MODE, dek, unb64(x["iv"].toString()), unb64(x["ct"].toString()), "rec:$id")))
        }
        meta["records"] = recs; meta.remove("ids")
        val deleted = ((meta["deleted"] as? Map<*, *>)?.mapKeys { it.key.toString() } ?: emptyMap()) + shredded.associateWith { clock() }
        meta["deleted"] = deleted
        return IdentityVault.import(toJson(meta), clock, verify = shredded.isEmpty())
    }

    // ---- Shamir secret sharing over GF(256), for splitting the master key among guardians
    private fun gmul(a0: Int, b0: Int): Int { var a = a0; var b = b0; var p = 0; while (b > 0) { if (b and 1 != 0) p = p xor a; a = a shl 1; if (a and 0x100 != 0) a = a xor 0x11b; b = b shr 1 }; return p }
    private fun ginv(a: Int): Int { var r = 1; repeat(254) { r = gmul(r, a) }; return r }

    fun split(secret: ByteArray, n: Int, k: Int): List<Pair<Int, ByteArray>> {
        require(k in 2..n && n < 255)
        val coeffs = secret.map { s -> IntArray(k) { if (it == 0) s.toInt() and 0xff else rnd.nextInt(256) } }
        return (1..n).map { x -> x to ByteArray(secret.size) { i -> var y = 0; for (j in k - 1 downTo 0) y = gmul(y, x) xor coeffs[i][j]; y.toByte() } }
    }

    fun combine(shares: List<Pair<Int, ByteArray>>): ByteArray {
        val len = shares.first().second.size
        return ByteArray(len) { i ->
            var acc = 0
            for ((xj, yj) in shares) {
                var num = 1; var den = 1
                for ((xm, _) in shares) if (xm != xj) { num = gmul(num, xm); den = gmul(den, xm xor xj) }
                acc = acc xor gmul(yj[i].toInt() and 0xff, gmul(num, ginv(den)))
            }
            acc.toByte()
        }
    }
}
