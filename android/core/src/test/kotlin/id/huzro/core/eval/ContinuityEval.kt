package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import kotlin.test.Test

/**
 * Exhaustive exploration of the Digital Continuity Protocol: every sequence of actions by the owner, two guardians
 * (threshold 2), a family member, an executor and a stranger, including forged snapshots, replayed proofs of life and
 * the passing of time, breadth-first until no new state appears. Checks seven invariants in every state reached.
 * Runs only when EVAL_OUT is set.
 */
class ContinuityEval {
    private val owner = SoftwareSigner(); private val g1 = SoftwareSigner(); private val g2 = SoftwareSigner()
    private val fam = SoftwareSigner(); private val exe = SoftwareSigner(); private val stranger = SoftwareSigner()
    private val actions = listOf("rep:g1", "rep:g2", "rep:stranger", "docs:g1", "docs:g2", "auth:g1", "auth:g2", "auth:stranger", "act:valid", "act:forged",
        "wait", "alive:owner", "alive:replay", "alive:stranger", "disp:fam", "disp:stranger", "res:g1", "res:g2", "ret:fam", "ret:exe", "ret:stranger", "end")

    private inner class World {
        var now = 1_000L
        val legacy = LegacyPlan(listOf(Guardian("g1", g1.publicKey), Guardian("g2", g2.publicKey)), 2, owner.publicKey, 100)
        val plan = ContinuityPlan(legacy, listOf(Beneficiary("fam", BeneficiaryRole.FAMILY, fam.publicKey), Beneficiary("exe", BeneficiaryRole.EXECUTOR, exe.publicKey)),
            listOf("keep the server running"), endsAt = 1_000_000L)
        val vault = IdentityVault("Budi") { now }.also { it.record(RecordKind.VALUE, "jujur", Evidence.RECORDED, 1.0, source = SourceRef("o", "f", "1", "h")) }
        var json: String? = null
        val lv = LegacyVault({ json }, { json = it }, { now }, owner)
        val snap = lv.capture("Budi", "dev", "p", "s", "m", "pref", 1, 1, listOf("profile"))
        val rec = lv.latestRecord()!!
        var fj: String? = null
        val forgedVault = LegacyVault({ fj }, { fj = it }, { now }, stranger)
        val fsnap = forgedVault.capture("Budi", "dev", "p", "s", "m", "pref", 1, 1, listOf("profile"))
        val frec = forgedVault.latestRecord()!!
        val p = ContinuityProtocol(plan, owner.sign(plan.payload().toByteArray()), vault) { now }
        val replay = owner.sign(p.ownerChallenge().toByteArray()) // a proof of life captured at the start
        var waited = 0; var ended = false

        fun gsig(s: SoftwareSigner, a: String) = s.sign(p.gate.challenge(a).toByteArray())
        fun signer(n: String) = when (n) { "g1" -> g1; "g2" -> g2; "fam" -> fam; "exe" -> exe; else -> stranger }
        fun apply(a: String) {
            val (op, who) = (a.split(":") + "").let { it[0] to it[1] }
            val s = signer(who); val name = if (who == "stranger") "g1" else who
            runCatching {
                when (op) {
                    "rep" -> p.reportDeath(name, gsig(s, "report"))
                    "docs" -> p.submitDocuments(name, "ev", gsig(s, "documents:ev"))
                    "auth" -> p.authorize(name, gsig(s, "authorize:ev"))
                    "act" -> if (who == "valid") p.activate(rec, snap) else p.activate(frec, fsnap)
                    "wait" -> { now += 101; waited++ }
                    "alive" -> p.ownerAlive(when (who) { "owner" -> owner.sign(p.ownerChallenge().toByteArray()); "replay" -> replay; else -> stranger.sign(p.ownerChallenge().toByteArray()) })
                    "disp" -> p.dispute(if (who == "stranger") "fam" else who, s.sign(p.beneficiaryChallenge("dispute").toByteArray()), "x")
                    "res" -> p.resolve(who, if (p.state == ContinuityState.PENDING) gsig(s, "resolve") else gsig(s, "resolve-active:" + nonce()))
                    "ret" -> p.retire(if (who == "stranger") "fam" else who, s.sign(p.beneficiaryChallenge("retire").toByteArray()))
                    "end" -> { if (!ended) { now += 1_000_000L; ended = true }; p.tick() }
                }
            }
        }
        fun nonce(): Int = MiniJson.parse(p.ownerChallenge()).let { (it as List<*>)[2].toString().toDouble().toInt() }
        fun key(): String = toJson(listOf(p.state.name, p.gate.toMap() - "log" - "round" - "at", minOf(waited, 2), ended, p.log.size.coerceAtMost(0),
            vault.grants().filter { it.active(now) }.map { it.grantee }.sorted(), p.log.lastOrNull()?.second?.substringBefore(" by") ?: "", nonce() > 0))
    }

    @Test fun explore() {
        val out = System.getenv("EVAL_OUT") ?: return
        val fp0 = World().vault.identityFingerprint()
        val seen = HashMap<String, List<String>>()
        var frontier = listOf(emptyList<String>())
        seen[World().key()] = emptyList()
        val violations = mutableMapOf<String, MutableList<String>>()
        fun violate(inv: String, seq: List<String>) { violations.getOrPut(inv) { mutableListOf() }.let { if (it.size < 5) it += seq.joinToString(" ") } }
        var transitions = 0; var minToActive = -1; var depth = 0; var lastNewDepth = 0
        val statesSeen = mutableSetOf<String>()
        while (frontier.isNotEmpty() && depth < 30) {
            depth++
            val next = mutableListOf<List<String>>()
            for (seq in frontier) for (a in actions) {
                val w = World(); seq.forEach { w.apply(it) }
                val before = w.p.state; val gBefore = w.p.gate.state
                w.apply(a); transitions++
                val s = seq + a
                // I1 activation only by a valid snapshot after the threshold and the wait
                if (before != ContinuityState.ACTIVE && w.p.state == ContinuityState.ACTIVE && before != ContinuityState.SUSPENDED) {
                    if (a != "act:valid" || w.waited == 0) violate("I1 activation without valid snapshot and wait", s)
                    if (minToActive < 0) minToActive = s.size
                }
                // I2 grants exist only while active (or read-only archive after termination)
                val act = w.vault.grants().filter { it.active(w.now) }
                if (act.any { !(w.p.state == ContinuityState.ACTIVE || (w.p.state == ContinuityState.TERMINATED && it.grantee.startsWith("archive:"))) }) violate("I2 grant outside active", s)
                // I3 no grant ever writes or exports the identity
                if (act.any { VaultScope.WRITE in it.scopes || VaultScope.EXPORT in it.scopes }) violate("I3 write/export granted", s)
                // I4 termination is final
                if (before == ContinuityState.TERMINATED && w.p.state != ContinuityState.TERMINATED) violate("I4 left termination", s)
                // I5 strangers and replayed proofs change nothing
                if ((a.endsWith(":stranger") || a == "alive:replay" || a == "act:forged") && (before != w.p.state || gBefore != w.p.gate.state)) violate("I5 unauthorised change", s)
                // I6 the identity is never altered by the protocol
                if (w.vault.identityFingerprint() != fp0) violate("I6 identity changed", s)
                // I7 identity changes are always refused
                if (PolicyEngine(w.p.policy()).decide(Step("x", "change identity", ActionKind.CONFIGURE, "settings"), Autonomy.AUTO).decision != Decision.DENY) violate("I7 configure allowed", s)
                statesSeen += w.p.state.name
                val k = w.key()
                if (k !in seen) { seen[k] = s; next += s; lastNewDepth = depth }
            }
            frontier = next
        }
        File(out).mkdirs()
        File(out, "continuity_bfs.json").writeText(toJson(mapOf("states" to seen.size, "transitions" to transitions, "depth" to depth, "last_new_depth" to lastNewDepth,
            "min_actions_to_active" to minToActive, "protocol_states_reached" to statesSeen.sorted(), "actions" to actions,
            "violations" to violations, "invariants" to listOf("I1", "I2", "I3", "I4", "I5", "I6", "I7"))))
        println("continuity: ${seen.size} states, depth $lastNewDepth, violations ${violations.keys}")
    }
}
