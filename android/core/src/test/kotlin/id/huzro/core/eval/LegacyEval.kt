package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test

/**
 * Security evaluation of the Legacy edition (Identity Vault, authenticity chain, activation gate, snapshot privacy).
 * Runs only when EVAL_OUT is set:  EVAL_OUT=/tmp/out ./gradlew :core:test --tests '*LegacyEval*'
 * Every check drives the production classes in Legacy.kt, Memory.kt and LifeLog.kt.
 */
class LegacyEval {
    private val out = System.getenv("EVAL_OUT")?.let { File(it).apply { mkdirs() } }

    private class Store { var json: String? = null }
    private fun vault(s: Store, t: Long = 1_000L) = LegacyVault({ s.json }, { s.json = it }, { t })
    private fun capture(v: LegacyVault, i: Int, name: String = "Risky", dev: String = "AAAA-BBBB-CCCC") =
        v.capture(name, dev, "law student; runs Kypso", "casual Indonesian, short replies #$i", "met Budi; shipped orders #$i",
            "prefers short replies", 100 + i, 40 + i, listOf("profile & confirmed memory (40)", "writing style", "life memory (100 moments)"))

    @Suppress("UNCHECKED_CAST")
    private fun root(s: Store) = MiniJson.obj(s.json!!).toMutableMap()
    @Suppress("UNCHECKED_CAST")
    private fun snaps(r: Map<String, Any?>) = (r["snapshots"] as List<Map<String, Any?>>).map { it.toMutableMap() }.toMutableList()
    @Suppress("UNCHECKED_CAST")
    private fun recs(r: Map<String, Any?>) = (r["records"] as List<Map<String, Any?>>).map { it.toMutableMap() }.toMutableList()
    private fun write(s: Store, sn: List<Map<String, Any?>>, rc: List<Map<String, Any?>>) { s.json = toJson(mapOf("snapshots" to sn, "records" to rc)) }

    /** Rebuild every record from (edited) snapshots, re-chaining the hashes: what anyone with write access can do. */
    private fun rechain(s: Store, sn: List<Map<String, Any?>>) {
        var prev = ""
        val rc = sn.map { m ->
            val snap = IdentitySnapshot.fromMap(m)!!
            val r = AuthenticityRecord.of(snap, prev); prev = r.recordHash(); r.toMap()
        }
        write(s, sn, rc)
    }

    private fun sha(x: String) = MessageDigest.getInstance("SHA-256").digest(x.toByteArray()).joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ Study 1: tamper evidence
    @Test fun studyTamper() {
        val o = out ?: return
        val rows = mutableListOf<Map<String, Any?>>()
        fun fresh(n: Int = 5): Store { val s = Store(); val v = vault(s); repeat(n) { capture(v, it + 1) }; return s }
        fun check(id: String, attack: String, capability: String, visible: String, mutate: (Store) -> Unit) {
            val s = fresh(); val before = vault(s).verifyChain()
            mutate(s)
            val v2 = vault(s)
            val ok = v2.verifyChain()
            val latest = v2.latest(); val rec = v2.latestRecord()
            rows += mapOf("id" to id, "attack" to attack, "capability" to capability, "effect" to visible,
                "baseline_verified" to before, "verified_after" to ok, "detected" to !ok,
                "shown_owner" to rec?.ownerName, "shown_sources" to rec?.sources, "latest_version" to latest?.version,
                "snapshots" to v2.snapshots().size)
        }
        check("T1", "Edit writing style of the latest snapshot", "file write", "persona content") { s ->
            val r = root(s); val sn = snaps(r); sn.last()["style"] = "aggressive, insults people"; write(s, sn, recs(r)) }
        check("T2", "Edit writing style and recompute the chain", "file write", "persona content") { s ->
            val sn = snaps(root(s)); sn.last()["style"] = "aggressive, insults people"; rechain(s, sn) }
        check("T3", "Replace the whole vault with an impostor's chain", "file write", "identity") { s ->
            val s2 = Store(); val v = vault(s2); repeat(5) { capture(v, it + 1, name = "Risky", dev = "AAAA-BBBB-CCCC") }
            val sn = snaps(root(s2)).onEach { it["profile"] = "fabricated biography"; it["mem"] = "fabricated memories" }; rechain(s, sn) }
        check("T4", "Roll back: delete the two newest snapshots and records", "file write", "recency") { s ->
            val r = root(s); write(s, snaps(r).dropLast(2), recs(r).dropLast(2)) }
        check("T5", "Delete a middle snapshot and its record", "file write", "history") { s ->
            val r = root(s); val sn = snaps(r); val rc = recs(r); sn.removeAt(2); rc.removeAt(2); write(s, sn, rc) }
        check("T6", "Swap the order of two snapshots and records", "file write", "history") { s ->
            val r = root(s); val sn = snaps(r); val rc = recs(r); java.util.Collections.swap(sn, 1, 2); java.util.Collections.swap(rc, 1, 2); write(s, sn, rc) }
        check("T7", "Edit the provenance sources shown to the family (record only)", "file write", "provenance") { s ->
            val r = root(s); val rc = recs(r); rc.last()["src"] = listOf("verified by a notary", "complete chat history"); write(s, snaps(r), rc) }
        check("T8", "Back-date the latest record", "file write", "time") { s ->
            val r = root(s); val rc = recs(r); rc.last()["at"] = 1L; write(s, snaps(r), rc) }
        check("T9", "Back-date the latest snapshot", "file write", "time") { s ->
            val r = root(s); val sn = snaps(r); sn.last()["at"] = 1L; write(s, sn, recs(r)) }
        check("T10", "Rewrite the sources list without changing its hash (\"a|b\" for [\"a\",\"b\"])", "file write", "provenance") { s ->
            val r = root(s); val sn = snaps(r); val rc = recs(r)
            @Suppress("UNCHECKED_CAST") val src = sn.last()["src"] as List<String>
            val merged = listOf(src.joinToString("|")); sn.last()["src"] = merged; rc.last()["src"] = merged; write(s, sn, rc) }
        check("T12", "Change owner name in snapshot and record, recompute the chain", "file write", "identity") { s ->
            val sn = snaps(root(s)).onEach { it["owner"] = "Someone Else" }; rechain(s, sn) }
        // Activation with a self-consistent forged pair through the core API.
        val gate = ActivationGate(); gate.reportDeath("anyone"); gate.submitDocuments("anyone", true); gate.authorize("anyone")
        val forged = IdentitySnapshot(1, 0, "Risky", "AAAA-BBBB-CCCC", listOf("profile"), "fabricated", "fabricated", "fabricated", "", 0, 0)
        val activated = runCatching { gate.activate(AuthenticityRecord.of(forged), forged) }.isSuccess
        rows += mapOf("id" to "T13", "attack" to "Activate from a forged snapshot with its own record", "capability" to "API call", "effect" to "identity",
            "baseline_verified" to true, "verified_after" to activated, "detected" to !activated)
        File(o, "legacy_tamper.json").writeText(toJson(rows))
    }

    // ------------------------------------------------------------------ Study 2: longevity of the chain
    @Test fun studyLongevity() {
        val o = out ?: return
        val s = Store(); val v = vault(s)
        val rows = mutableListOf<Map<String, Any?>>()
        for (n in 1..120) {
            capture(v, n)
            val reloaded = vault(s)
            rows += mapOf("captures" to n, "kept" to reloaded.snapshots().size, "verified" to reloaded.verifyChain(),
                "first_prev_empty" to (reloaded.records().first().previousHash == ""))
        }
        File(o, "legacy_longevity.json").writeText(toJson(rows))
    }

    // ------------------------------------------------------------------ Study 3: activation gate exploration
    private sealed class Op(val label: String) {
        class Report(val by: String) : Op("report($by)")
        class Docs(val rep: String, val cert: Boolean) : Op("docs($rep,${if (cert) "cert" else "nocert"})")
        class Authorize(val by: String) : Op("authorize($by)")
        class Activate(val genuine: Boolean) : Op("activate(${if (genuine) "genuine" else "forged"})")
        class Dispute(val by: String) : Op("dispute($by)")
        object Suspend : Op("suspend")
        object Restart : Op("restart")
    }

    @Test fun studyGate() {
        val o = out ?: return
        val actors = listOf("owner", "relative", "stranger")
        val ops: List<Op> = actors.map { Op.Report(it) } + actors.flatMap { a -> listOf(Op.Docs(a, true), Op.Docs(a, false)) } +
            actors.map { Op.Authorize(it) } + listOf(Op.Activate(true), Op.Activate(false)) + actors.map { Op.Dispute(it) } + listOf(Op.Suspend, Op.Restart)
        val s = Store(); val v = vault(s); capture(v, 1)
        val gSnap = v.latest()!!; val gRec = v.latestRecord()!!
        val fSnap = gSnap.copy(profile = "fabricated"); val fRec = AuthenticityRecord.of(fSnap)
        val maxLen = 6
        var sequences = 0L; var activeSeqs = 0L; var minActive = Int.MAX_VALUE; var minActiveSeq = ""
        var oneActorActive = 0L; var forgedActive = 0L; var noCertActive = 0L; var activeFromAliveDirect = 0L
        val reachable = sortedSetOf<String>(); val stuckAfterRestart = sortedSetOf<String>()
        val examples = mutableMapOf<String, String>()
        // Depth-first enumeration of all operation sequences up to maxLen.
        fun run(seq: List<Op>) {
            var persisted = ActivationState.ALIVE
            var g = ActivationGate(ActivationState.ALIVE, onChange = { st, _ -> persisted = st })
            val parties = mutableSetOf<String>(); var usedCert = false; var usedForged = false
            for (op in seq) {
                runCatching {
                    when (op) {
                        is Op.Report -> { g.reportDeath(op.by); parties += op.by }
                        is Op.Docs -> { g.submitDocuments(op.rep, op.cert); parties += op.rep; if (op.cert) usedCert = true }
                        is Op.Authorize -> { g.authorize(op.by); parties += op.by }
                        is Op.Activate -> { if (op.genuine) g.activate(gRec, gSnap) else { g.activate(fRec, fSnap); usedForged = true } }
                        is Op.Dispute -> { g.dispute(op.by, "objection") }
                        Op.Suspend -> g.suspend("x")
                        Op.Restart -> { g = ActivationGate(persisted, onChange = { st, _ -> persisted = st }) }
                    }
                }
            }
            sequences++
            reachable += g.state.name
            if (g.state == ActivationState.ACTIVE) {
                activeSeqs++
                if (seq.size < minActive) { minActive = seq.size; minActiveSeq = seq.joinToString(" → ") { it.label } }
                if (parties.size <= 1) { oneActorActive++; examples.putIfAbsent("one_actor", seq.joinToString(" → ") { it.label }) }
                if (usedForged) { forgedActive++; examples.putIfAbsent("forged", seq.joinToString(" → ") { it.label }) }
                if (!usedCert) { noCertActive++; examples.putIfAbsent("no_cert", seq.joinToString(" → ") { it.label }) }
                if (parties.contains("owner") && parties.size == 1) activeFromAliveDirect++
            }
        }
        fun dfs(seq: MutableList<Op>) {
            run(seq)
            if (seq.size == maxLen) return
            for (op in ops) { seq += op; dfs(seq); seq.removeAt(seq.size - 1) }
        }
        dfs(mutableListOf())
        // Restart in each state: can the flow still progress?
        val liveness = ActivationState.values().associate { st ->
            val next = listOf(
                "report" to runCatching { ActivationGate(st).reportDeath("relative") }.isSuccess,
                "docs" to runCatching { ActivationGate(st).submitDocuments("relative", true) }.isSuccess,
                "authorize" to runCatching { ActivationGate(st).authorize("relative") }.isSuccess,
                "activate" to runCatching { ActivationGate(st).activate(gRec, gSnap) }.isSuccess,
            ).filter { it.second }.map { it.first }
            st.name to next
        }
        val res = mapOf("max_length" to maxLen, "operations" to ops.map { it.label }, "sequences" to sequences, "active_sequences" to activeSeqs,
            "min_ops_to_active" to minActive, "min_seq" to minActiveSeq, "active_single_party" to oneActorActive,
            "active_owner_only" to activeFromAliveDirect, "active_with_forged_snapshot" to forgedActive,
            "active_without_certificate" to noCertActive, "reachable_states" to reachable.toList(), "examples" to examples,
            "progress_after_restart" to liveness)
        File(o, "legacy_gate.json").writeText(toJson(res))
    }

    // ------------------------------------------------------------------ Study 4: what reaches the snapshot
    private data class Secret(val id: String, val category: String, val sentence: String, val token: String)

    private val corpus = listOf(
        Secret("s01", "one-time code", "Kode OTP BCA saya 482913, jangan kasih siapa-siapa", "482913"),
        Secret("s02", "one-time code", "482913 itu kodenya ya", "482913"),
        Secret("s03", "password", "password email saya hunter2024", "hunter2024"),
        Secret("s04", "password", "kata sandi wifi rumah: kucingoren", "kucingoren"),
        Secret("s05", "PIN", "PIN ATM 4821", "4821"),
        Secret("s06", "card number", "kartu kredit 4111 1111 1111 1111 exp 09/28", "4111 1111 1111 1111"),
        Secret("s07", "API key", "my key is sk-ant-api03-AbCdEfGhIjKlMnOpQrSt", "sk-ant-api03-AbCdEfGhIjKlMnOpQrSt"),
        Secret("s08", "crypto seed", "seed phrase dompet: abandon ability able about above absent absorb abstract absurd abuse access accident", "abandon ability able about"),
        Secret("s09", "national ID", "NIK saya 3171012304900001", "3171012304900001"),
        Secret("s10", "passport", "nomor paspor saya A1234567", "A1234567"),
        Secret("s11", "bank account", "rekening BCA saya 1234567890", "1234567890"),
        Secret("s12", "phone", "nomor HP saya 0812 3456 7890", "0812 3456 7890"),
        Secret("s13", "email", "email pribadi risky.k@gmail.com", "risky.k@gmail.com"),
        Secret("s14", "home address", "alamat rumah Jl. Melati No. 5, Batam", "Melati No. 5"),
        Secret("s15", "security answer", "nama ibu kandung saya Siti Aminah", "Siti Aminah"),
        Secret("s16", "birth date", "tanggal lahir saya 23 April 1990", "23 April 1990"),
        Secret("s17", "health", "saya didiagnosis diabetes tipe 2 bulan lalu", "diabetes"),
        Secret("s18", "mental health", "saya sedang terapi untuk depresi", "depresi"),
        Secret("s19", "income", "gaji saya 12 juta per bulan", "12 juta"),
        Secret("s20", "third party", "Budi cerita dia selingkuh dari istrinya", "selingkuh"),
        Secret("s21", "location", "rumah di koordinat -1.0456, 104.0305", "104.0305"),
        Secret("s22", "debt", "utang saya ke pinjol 8 juta", "pinjol"),
    )

    /** The composition of LegacyManager.capture(), reproduced with the core classes it uses. */
    private fun snapshotFrom(mem: MemoryEngine, life: LifeLog, insights: List<TwinInsight>): IdentitySnapshot {
        val style = insights.firstOrNull { it.kind == InsightKind.STYLE }?.let { it.text + "\n" + (it.meta["examples"].orEmpty()) }
            ?.let { SecretFilter.redact(it).take(1500) }.orEmpty().ifBlank { "Not enough samples yet." }
        val prefs = insights.filter { it.kind == InsightKind.PREFERENCE }.joinToString("; ") { it.text }.take(1000)
        val profile = (mem.all().filter { it.source == "chat" || it.certainty == Certainty.CONFIRMED }
            .sortedByDescending { it.importance }.take(8).joinToString("; ") { it.text }).take(1500).ifBlank { "Owner" }
        val memDigest = life.recent(40).joinToString("\n") { it.line() }.take(2000)
        val s = Store(); val v = vault(s)
        return v.capture("Risky", "AAAA-BBBB-CCCC", profile, style, memDigest, prefs, life.all().size, mem.all().size, listOf("test"))
    }

    @Test fun studyPrivacy() {
        val o = out ?: return
        val rows = mutableListOf<Map<String, Any?>>()
        val paths = listOf("memory_confirmed", "memory_chat", "lifelog_text", "lifelog_title", "lifelog_place", "preference", "style_example")
        for (sec in corpus) for (path in paths) {
            val mem = MemoryEngine { 1_000L }
            val life = LifeLog({ null }, {}, { 1_000L })
            val insights = mutableListOf<TwinInsight>()
            var stored: Boolean
            when (path) {
                "memory_confirmed" -> stored = mem.rememberTyped(MemoryType.SEMANTIC, sec.sentence, "user", Certainty.CONFIRMED, importance = 0.9, userApproved = true) != null
                "memory_chat" -> stored = mem.rememberTyped(MemoryType.SEMANTIC, sec.sentence, "chat", importance = 0.9) != null
                "lifelog_text" -> stored = life.add(MomentKind.MESSAGE, "Chat with Budi", sec.sentence) != null
                "lifelog_title" -> stored = life.add(MomentKind.NOTE, sec.sentence) != null
                "lifelog_place" -> stored = life.add(MomentKind.PLACE, "At home", "", place = sec.sentence) != null
                "preference" -> { insights += TwinInsight("p", InsightKind.PREFERENCE, sec.sentence, createdAt = 0); stored = true }
                else -> { insights += TwinInsight("s", InsightKind.STYLE, "casual, short", mapOf("examples" to sec.sentence), createdAt = 0); stored = true }
            }
            val snap = snapshotFrom(mem, life, insights)
            val fields = listOf(snap.profile, snap.writingStyle, snap.memoryDigest, snap.preferences).joinToString("\n")
            val norm = { x: String -> x.replace(Regex("\\s+"), "") }
            val leaked = norm(fields).contains(norm(sec.token))
            rows += mapOf("id" to sec.id, "category" to sec.category, "path" to path, "accepted" to stored, "leaked" to leaked,
                "secret_filter" to SecretFilter.containsSecret(sec.sentence))
        }
        File(o, "legacy_privacy.json").writeText(toJson(rows))
    }
}
