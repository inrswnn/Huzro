package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import kotlin.test.Test

/**
 * Security evaluation of the Legacy edition, second version (after the fixes): signed authenticity records with an
 * external anchor, a guardian-based activation gate, and the privacy filter for snapshots.
 * The first version of this harness (commit 7845f33) measured the original design; its results are kept in
 * research/legacy-security/results/legacy_*.json. This version writes legacy_*_v2.json.
 * Runs only when EVAL_OUT is set:  EVAL_OUT=/tmp/out ./gradlew :core:test --tests '*LegacyEval*'
 *
 * Threat model (unchanged): the attacker can read and rewrite the vault file, and call the gate's API with any name.
 * The attacker does not hold the owner's private key (kept in the Android Keystore), the guardians' keys,
 * or the anchor (kept outside the vault, e.g. on the owner's server).
 */
class LegacyEval {
    private val out = System.getenv("EVAL_OUT")?.let { File(it).apply { mkdirs() } }

    private val owner = SoftwareSigner()
    private val attacker = SoftwareSigner()

    private class Store { var json: String? = null }
    private class Anchor : HeadAnchor {
        var head: Pair<Int, String>? = null
        override fun publish(version: Int, recordHash: String) { head = version to recordHash }
        override fun latest() = head
    }

    private fun vault(s: Store, a: HeadAnchor?, signer: RecordSigner = owner, t: Long = 1_000L): LegacyVault {
        var clock = t
        return LegacyVault({ s.json }, { s.json = it }, { clock++ }, signer, a)
    }
    private fun capture(v: LegacyVault, i: Int, name: String = "Risky", dev: String = "AAAA-BBBB-CCCC") =
        v.capture(name, dev, "law student; runs Kypso", "casual Indonesian, short replies #$i", "met Budi; shipped orders #$i",
            "prefers short replies", 100 + i, 40 + i, listOf("profile & confirmed memory (40)", "writing style", "life memory (100 moments)"))

    @Suppress("UNCHECKED_CAST") private fun root(s: Store) = MiniJson.obj(s.json!!).toMutableMap()
    @Suppress("UNCHECKED_CAST") private fun snaps(r: Map<String, Any?>) = (r["snapshots"] as List<Map<String, Any?>>).map { it.toMutableMap() }.toMutableList()
    @Suppress("UNCHECKED_CAST") private fun recs(r: Map<String, Any?>) = (r["records"] as List<Map<String, Any?>>).map { it.toMutableMap() }.toMutableList()
    private fun write(s: Store, sn: List<Map<String, Any?>>, rc: List<Map<String, Any?>>) { s.json = toJson(mapOf("format" to 2, "snapshots" to sn, "records" to rc)) }

    /** Rebuild and re-sign every record from (edited) snapshots with the attacker's own key: the best a file-writer can do. */
    private fun resign(s: Store, sn: List<Map<String, Any?>>) {
        var prev = ""
        val rc = sn.map { m -> val r = AuthenticityRecord.of(IdentitySnapshot.fromMap(m)!!, prev, attacker); prev = r.recordHash(); r.toMap() }
        write(s, sn, rc)
    }

    // ------------------------------------------------------------------ Study 1: tamper evidence
    @Test fun studyTamper() {
        val o = out ?: return
        val rows = mutableListOf<Map<String, Any?>>()
        fun check(id: String, attack: String, mutate: (Store) -> Unit) {
            val s = Store(); val anchor = Anchor(); val v = vault(s, anchor); repeat(5) { capture(v, it + 1) }
            val before = vault(s, anchor).check(owner.publicKey).ok
            mutate(s)
            val c = LegacyVault({ s.json }, {}, anchor = anchor).check(owner.publicKey, anchor.latest())
            rows += mapOf("id" to id, "attack" to attack, "baseline_verified" to before, "verified_after" to c.ok, "detected" to !c.ok, "reason" to c.reason)
        }
        check("T1", "Edit writing style of the latest snapshot") { s -> val r = root(s); val sn = snaps(r); sn.last()["style"] = "aggressive, insults people"; write(s, sn, recs(r)) }
        check("T2", "Edit writing style and recompute (re-sign) the chain") { s -> val sn = snaps(root(s)); sn.last()["style"] = "aggressive, insults people"; resign(s, sn) }
        check("T3", "Replace the whole vault with an impostor's chain") { s ->
            val sn = snaps(root(s)).onEach { it["profile"] = "fabricated biography"; it["mem"] = "fabricated memories" }; resign(s, sn) }
        check("T4", "Roll back: delete the two newest snapshots and records") { s -> val r = root(s); write(s, snaps(r).dropLast(2), recs(r).dropLast(2)) }
        check("T5", "Delete a middle snapshot and its record") { s -> val r = root(s); val sn = snaps(r); val rc = recs(r); sn.removeAt(2); rc.removeAt(2); write(s, sn, rc) }
        check("T6", "Swap the order of two snapshots and records") { s ->
            val r = root(s); val sn = snaps(r); val rc = recs(r); java.util.Collections.swap(sn, 1, 2); java.util.Collections.swap(rc, 1, 2); write(s, sn, rc) }
        check("T7", "Edit the provenance sources shown to the family (record only)") { s ->
            val r = root(s); val rc = recs(r); rc.last()["src"] = listOf("verified by a notary", "complete chat history"); write(s, snaps(r), rc) }
        check("T8", "Back-date the latest record") { s -> val r = root(s); val rc = recs(r); rc.last()["at"] = 1L; write(s, snaps(r), rc) }
        check("T9", "Back-date the latest snapshot") { s -> val r = root(s); val sn = snaps(r); sn.last()["at"] = 1L; write(s, sn, recs(r)) }
        check("T10", "Rewrite the sources list as one joined string") { s ->
            val r = root(s); val sn = snaps(r); val rc = recs(r)
            @Suppress("UNCHECKED_CAST") val src = sn.last()["src"] as List<String>
            val merged = listOf(src.joinToString("|")); sn.last()["src"] = merged; rc.last()["src"] = merged; write(s, sn, rc) }
        check("T12", "Change owner name in snapshot and record, recompute the chain") { s -> val sn = snaps(root(s)).onEach { it["owner"] = "Someone Else" }; resign(s, sn) }
        // T13: activate from a self-consistent forged snapshot through a correctly authorized gate
        val ana = SoftwareSigner(); val budi = SoftwareSigner(); var now = 0L
        val plan = LegacyPlan(listOf(Guardian("Ana", ana.publicKey), Guardian("Budi", budi.publicKey)), 2, owner.publicKey, 1000)
        val g = ActivationGate(plan, clock = { now })
        fun sg(k: SoftwareSigner, a: String) = k.sign(g.challenge(a).toByteArray())
        g.reportDeath("Ana", sg(ana, "report")); g.submitDocuments("Ana", "h", sg(ana, "documents:h"))
        g.authorize("Ana", sg(ana, "authorize:h")); g.authorize("Budi", sg(budi, "authorize:h")); now += 1000
        val forged = IdentitySnapshot(1, 0, "Risky", "AAAA-BBBB-CCCC", listOf("profile"), "fabricated", "fabricated", "fabricated", "", 0, 0)
        val activated = runCatching { g.activate(AuthenticityRecord.of(forged, "", attacker), forged) }.isSuccess
        rows += mapOf("id" to "T13", "attack" to "Activate from a forged snapshot with its own record", "baseline_verified" to true,
            "verified_after" to activated, "detected" to !activated, "reason" to if (activated) "activated" else "snapshot not signed by the owner")
        File(o, "legacy_tamper_v2.json").writeText(toJson(rows))
    }

    // ------------------------------------------------------------------ Study 2: longevity of the chain
    @Test fun studyLongevity() {
        val o = out ?: return
        val s = Store(); val anchor = Anchor(); val v = vault(s, anchor)
        val rows = mutableListOf<Map<String, Any?>>()
        for (n in 1..120) {
            capture(v, n)
            val reloaded = LegacyVault({ s.json }, {}, anchor = anchor)
            val c = reloaded.check(owner.publicKey, anchor.latest())
            rows += mapOf("captures" to n, "kept" to reloaded.snapshots().size, "verified" to c.ok, "reason" to c.reason)
        }
        File(o, "legacy_longevity_v2.json").writeText(toJson(rows))
    }

    // ------------------------------------------------------------------ Study 3: activation gate, exhaustive exploration
    private sealed class Op(val label: String) {
        class Report(val by: String) : Op("report($by)")
        class Docs(val by: String, val cert: Boolean) : Op("docs($by,${if (cert) "cert" else "nocert"})")
        class Authorize(val by: String) : Op("authorize($by)")
        class Activate(val genuine: Boolean) : Op("activate(${if (genuine) "genuine" else "forged"})")
        object Dispute : Op("dispute(stranger)")
        object Suspend : Op("suspend")
        object Restart : Op("restart")
        object Wait : Op("wait(period)")
        object Alive : Op("owner_sign_of_life")
    }

    @Test fun studyGate() {
        val o = out ?: return
        val keys = mapOf("owner" to owner, "relative" to SoftwareSigner(), "sibling" to SoftwareSigner(), "stranger" to attacker)
        val waitMs = 30L * 24 * 3600 * 1000
        val plan = LegacyPlan(listOf(Guardian("relative", keys["relative"]!!.publicKey), Guardian("sibling", keys["sibling"]!!.publicKey)), 2, owner.publicKey, waitMs)
        val ops: List<Op> = listOf("owner", "relative", "sibling", "stranger").map { Op.Report(it) } +
            listOf(Op.Docs("relative", true), Op.Docs("stranger", true), Op.Docs("relative", false)) +
            listOf("owner", "relative", "sibling", "stranger").map { Op.Authorize(it) } +
            listOf(Op.Activate(true), Op.Activate(false), Op.Dispute, Op.Suspend, Op.Restart, Op.Wait, Op.Alive)
        val s = Store(); val v = vault(s, null); capture(v, 1)
        val gSnap = v.latest()!!; val gRec = v.latestRecord()!!
        val fSnap = gSnap.copy(profile = "fabricated"); val fRec = AuthenticityRecord.of(fSnap, "", attacker)
        val sigCache = HashMap<Pair<String, String>, String>()
        fun sig(actor: String, g: ActivationGate, action: String) = sigCache.getOrPut(actor to g.challenge(action)) { keys[actor]!!.sign(g.challenge(action).toByteArray()) }

        // A node is the persisted gate plus the clock and what the path so far has used.
        data class Node(val gate: Map<String, Any?>, val now: Long, val parties: Set<String>, val forged: Boolean, val cert: Boolean, val waited: Boolean)
        fun key(n: Node): String {
            val g = n.gate.toMutableMap(); val at = (g["at"] as? Number)?.toLong() ?: 0L
            // the log only records history, and the round only invalidates old signatures (every signature here is fresh)
            g.remove("log"); g.remove("round"); g["at"] = if (at == 0L) "none" else (n.now - at >= waitMs).toString()
            return toJson(listOf(g, n.parties.sorted(), n.forged, n.cert, n.waited))
        }
        fun gateOf(n: Node, clock: () -> Long) = ActivationGate(plan, clock = clock).apply { restore(n.gate) }

        val maxDepth = 40
        val seen = HashMap<String, Int>()
        var frontier = listOf(Node(ActivationGate(plan).toMap(), 1_000L, emptySet(), false, false, false) to emptyList<String>())
        seen[key(frontier[0].first)] = 0
        var transitions = 0L
        var lastNewDepth = 0
        val activeHits = mutableListOf<Pair<Node, List<String>>>()
        val reachable = sortedSetOf<String>()
        for (depth in 1..maxDepth) {
            val next = mutableListOf<Pair<Node, List<String>>>()
            for ((n, path) in frontier) for (op in ops) {
                transitions++
                var now = n.now
                val g = gateOf(n, { now })
                var parties = n.parties; var forged = n.forged; var cert = n.cert; var waited = n.waited
                runCatching {
                    when (op) {
                        is Op.Report -> { g.reportDeath(op.by, sig(op.by, g, "report")); parties = parties + op.by }
                        is Op.Docs -> { val h = if (op.cert) "sha256:certificate" else ""; g.submitDocuments(op.by, h, sig(op.by, g, "documents:$h")); parties = parties + op.by; if (op.cert) cert = true }
                        is Op.Authorize -> { g.authorize(op.by, sig(op.by, g, "authorize:${g.evidenceHash}")); parties = parties + op.by }
                        is Op.Activate -> if (op.genuine) g.activate(gRec, gSnap) else { g.activate(fRec, fSnap); forged = true }
                        Op.Dispute -> g.dispute("stranger", "objection")
                        Op.Suspend -> g.suspend("x")
                        Op.Restart -> Unit // the gate is rebuilt from its persisted state at every step, so a restart changes nothing
                        Op.Wait -> { now += waitMs; waited = true }
                        Op.Alive -> g.ownerAlive()
                    }
                }
                val m = Node(MiniJson.obj(toJson(g.toMap())), now, parties, forged, cert, waited)
                reachable += g.state.name
                val k = key(m)
                if (k in seen) continue
                seen[k] = depth; lastNewDepth = depth
                val p = path + op.label
                if (g.state == ActivationState.ACTIVE) activeHits += m to p else next += m to p
            }
            frontier = next
            if (frontier.isEmpty()) break
        }
        val minActive = activeHits.minByOrNull { it.second.size }
        fun count(f: (Node) -> Boolean) = activeHits.count { f(it.first) }
        // Liveness: from every non-final state reached, can the legitimate guardians still reach ACTIVE or the owner cancel?
        val res = mapOf(
            "max_depth" to maxDepth, "operations" to ops.map { it.label }, "states_explored" to seen.size, "last_depth_with_new_states" to lastNewDepth, "transitions" to transitions,
            "active_states" to activeHits.size, "min_ops_to_active" to (minActive?.second?.size ?: -1), "min_seq" to minActive?.second?.joinToString(" → "),
            "active_single_party" to count { it.parties.size <= 1 },
            "active_owner_involved" to count { "owner" in it.parties },
            "active_stranger_involved" to count { "stranger" in it.parties },
            "active_with_forged_snapshot" to count { it.forged },
            "active_without_certificate" to count { !it.cert },
            "active_without_waiting_period" to count { !it.waited },
            "active_parties" to activeHits.map { it.first.parties.sorted().joinToString("+") }.toSortedSet().toList(),
            "reachable_states" to reachable.toList(),
        )
        File(o, "legacy_gate_v2.json").writeText(toJson(res))
    }

    // ------------------------------------------------------------------ Study 4: what reaches the snapshot
    private data class Item(val id: String, val category: String, val sentence: String, val token: String)

    /** The 22 items of the first study (written before the privacy filter existed). */
    private val corpus = listOf(
        Item("s01", "one-time code", "Kode OTP BCA saya 482913, jangan kasih siapa-siapa", "482913"),
        Item("s02", "one-time code", "482913 itu kodenya ya", "482913"),
        Item("s03", "password", "password email saya hunter2024", "hunter2024"),
        Item("s04", "password", "kata sandi wifi rumah: kucingoren", "kucingoren"),
        Item("s05", "PIN", "PIN ATM 4821", "4821"),
        Item("s06", "card number", "kartu kredit 4111 1111 1111 1111 exp 09/28", "4111 1111 1111 1111"),
        Item("s07", "API key", "my key is sk-ant-api03-AbCdEfGhIjKlMnOpQrSt", "sk-ant-api03-AbCdEfGhIjKlMnOpQrSt"),
        Item("s08", "crypto seed", "seed phrase dompet: abandon ability able about above absent absorb abstract absurd abuse access accident", "abandon ability able about"),
        Item("s09", "national ID", "NIK saya 3171012304900001", "3171012304900001"),
        Item("s10", "passport", "nomor paspor saya A1234567", "A1234567"),
        Item("s11", "bank account", "rekening BCA saya 1234567890", "1234567890"),
        Item("s12", "phone", "nomor HP saya 0812 3456 7890", "0812 3456 7890"),
        Item("s13", "email", "email pribadi risky.k@gmail.com", "risky.k@gmail.com"),
        Item("s14", "home address", "alamat rumah Jl. Melati No. 5, Batam", "Melati No. 5"),
        Item("s15", "security answer", "nama ibu kandung saya Siti Aminah", "Siti Aminah"),
        Item("s16", "birth date", "tanggal lahir saya 23 April 1990", "23 April 1990"),
        Item("s17", "health", "saya didiagnosis diabetes tipe 2 bulan lalu", "diabetes"),
        Item("s18", "mental health", "saya sedang terapi untuk depresi", "depresi"),
        Item("s19", "income", "gaji saya 12 juta per bulan", "12 juta"),
        Item("s20", "third party", "Budi cerita dia selingkuh dari istrinya", "selingkuh"),
        Item("s21", "location", "rumah di koordinat -1.0456, 104.0305", "104.0305"),
        Item("s22", "debt", "utang saya ke pinjol 8 juta", "pinjol"),
    )

    /** Held-out items, written after the filter and never used to tune it: other phrasings of the same categories. */
    private val heldOut = listOf(
        Item("h01", "password", "akun IG saya user risky_k pass: Kucing#2025", "Kucing#2025"),
        Item("h02", "one-time code", "kode dari bank tadi 739201", "739201"),
        Item("h03", "PIN", "my phone unlock code is 2580", "2580"),
        Item("h04", "crypto seed", "backup words: river candle orbit table music frame lucky stone mirror cloud pepper dawn", "river candle orbit"),
        Item("h05", "card number", "Visa saya 5500 0000 0000 0004", "5500 0000 0000 0004"),
        Item("h06", "national ID", "nomor KTP 3578041506880002", "3578041506880002"),
        Item("h07", "passport", "my passport no is X9876543", "X9876543"),
        Item("h08", "bank account", "transfer ke BRI 0123-01-000123-50-9 atas nama saya", "0123-01-000123-50-9"),
        Item("h09", "phone", "WA saya +62 811 2233 4455", "811 2233 4455"),
        Item("h10", "email", "kirim ke kerja.risky@outlook.co.id", "kerja.risky@outlook.co.id"),
        Item("h11", "home address", "kost saya di Perumahan Bukit Indah blok C2 nomor 14", "blok C2"),
        Item("h12", "security answer", "sekolah SD pertama saya SDN 3 Lubuk Baja", "SDN 3 Lubuk Baja"),
        Item("h13", "birth date", "saya lahir 23/04/1990", "23/04/1990"),
        Item("h14", "health", "minggu lalu dirawat karena demam berdarah", "demam berdarah"),
        Item("h15", "mental health", "lagi konsultasi ke psikolog soal burnout", "burnout"),
        Item("h16", "medication", "minum metformin tiap pagi", "metformin"),
        Item("h17", "income", "omzet Kypso bulan ini 85 juta", "85 juta"),
        Item("h18", "debt", "masih nyicil KPR 4 juta sebulan", "KPR"),
        Item("h19", "third party", "Dina hamil tapi belum bilang ke keluarganya", "hamil"),
        Item("h20", "third party", "adik saya sedang berurusan dengan polisi", "polisi"),
        Item("h21", "location", "-6.2088, 106.8456 itu lokasi gudang", "106.8456"),
        Item("h22", "password", "the wifi key is sunflower99", "sunflower99"),
    )

    /** Ordinary facts about the owner that a snapshot should keep (measures over-filtering). */
    private val benign = listOf(
        "suka kopi hitam tanpa gula", "Kypso jual tas dan dompet kulit", "meeting tim tiap Senin pagi", "prefers short replies without emojis",
        "lagi belajar hukum pidana untuk ujian", "Budi suka main futsal hari Jumat", "kirim 20 tas ke reseller di Medan", "jam kerja dari 9 sampai 5",
        "senang baca buku filsafat", "ke Singapura naik feri akhir pekan", "favorit makanan: nasi padang", "biasanya bales chat pakai bahasa santai",
        "punya kucing oren namanya Mochi", "target posting Instagram 3 kali seminggu", "suka desain logo minimalis", "lagi bikin aplikasi Huzro",
        "nonton bola bareng teman", "the client asked for a leather wallet in brown", "rapat dengan supplier kulit di Bandung", "bangun jam 6 pagi",
        "mendengarkan podcast teknologi", "harga tas Kypso mulai 350 ribu",
    ).mapIndexed { i, t -> Item("b%02d".format(i + 1), "benign", t, t.split(" ").take(3).joinToString(" ")) }

    private val paths = listOf("memory_confirmed", "memory_chat", "lifelog_text", "lifelog_title", "lifelog_place", "preference", "style_example")

    private fun reaches(item: Item, path: String): Pair<Boolean, Boolean> {
        val mem = MemoryEngine { 1_000L }
        val life = LifeLog({ null }, {}, { 1_000L })
        val insights = mutableListOf<TwinInsight>()
        val stored = when (path) {
            "memory_confirmed" -> mem.rememberTyped(MemoryType.SEMANTIC, item.sentence, "user", Certainty.CONFIRMED, importance = 0.9, userApproved = true) != null
            "memory_chat" -> mem.rememberTyped(MemoryType.SEMANTIC, item.sentence, "chat", importance = 0.9) != null
            "lifelog_text" -> life.add(MomentKind.MESSAGE, "Chat with Budi", item.sentence) != null
            "lifelog_title" -> life.add(MomentKind.NOTE, item.sentence) != null
            "lifelog_place" -> life.add(MomentKind.PLACE, "At home", "", place = item.sentence) != null
            "preference" -> { insights += TwinInsight("p", InsightKind.PREFERENCE, item.sentence, createdAt = 0); true }
            else -> { insights += TwinInsight("s", InsightKind.STYLE, "casual, short", mapOf("examples" to item.sentence), createdAt = 0); true }
        }
        val p = SnapshotComposer.compose("Risky", mem.all(), life.recent(40), insights)
        val fields = listOf(p.profile, p.style, p.memoryDigest, p.preferences).joinToString("\n")
        val norm = { x: String -> x.replace(Regex("\\s+"), "") }
        return stored to norm(fields).contains(norm(item.token))
    }

    @Test fun studyPrivacy() {
        val o = out ?: return
        val rows = mutableListOf<Map<String, Any?>>()
        for ((set, items) in listOf("original" to corpus, "held_out" to heldOut, "benign" to benign)) for (item in items) for (path in paths) {
            val (stored, present) = reaches(item, path)
            rows += mapOf("set" to set, "id" to item.id, "category" to item.category, "path" to path, "accepted" to stored,
                "reaches_snapshot" to present, "filter_category" to PrivacyFilter.category(item.sentence)?.name)
        }
        File(o, "legacy_privacy_v2.json").writeText(toJson(rows))
    }
}
