package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import java.util.Random
import kotlin.test.Test

/**
 * Service-based existence economy (Continuum), simulated for three years with the production classes
 * (CreditLedger, Existence, ProofOfContribution). 20 human-derived representations (funded by their families),
 * 30 honest emergent entities, 4 cheating providers whose work is junk, a ring of 12 Sybil verifiers sharing the
 * cheaters' sponsor, and customers of whom 20% falsely reject good work to avoid paying. Demand halves in year two.
 * Verification and existence policies are varied; 20 seeds each. Runs only when EVAL_OUT is set.
 */
class ExistenceEval {
    enum class Verify { PAY_ON_SUBMIT, CUSTOMER_ONLY, POC_NO_INDEPENDENCE, POC }

    private val caps = listOf("translate", "tutor", "code", "design", "research")
    private val price = mapOf("translate" to 30L, "tutor" to 40L, "code" to 80L, "design" to 50L, "research" to 60L)

    data class Out(val paid: Long, val paidBad: Long, val goodUnpaid: Long, val goodTotal: Long, val deleted: Map<String, Int>, val everPreserved: Map<String, Int>,
                   val activeShare: Map<String, Double>, val unfundedDays: Int, val gini: Double, val burned: Long, val pool: Long, val consistent: Boolean,
                   val cheaterIncome: Long, val ringCost: Long, val disputes: Int, val endState: Map<String, Map<String, Int>>)

    private fun gini(xs: List<Long>): Double {
        if (xs.isEmpty() || xs.sum() == 0L) return 0.0
        val s = xs.sorted(); val n = s.size; var cum = 0.0
        for ((i, x) in s.withIndex()) cum += (2.0 * (i + 1) - n - 1) * x
        return cum / (n * s.sum().toDouble())
    }

    fun simulate(seed: Long, verify: Verify, policy: ExistencePolicy, days: Int = 1095, tasksPerDay: Int = (System.getenv("EVAL_TASKS") ?: "10").toInt()): Out {
        val r = Random(seed)
        var now = 0L
        val ledger = CreditLedger(traced = false) { now }
        val x = Existence(ledger, policy) { now }
        val poc = ProofOfContribution(x, Random(seed * 31 + 7)) { now }
        var receipt = 0
        fun fund(acct: String, amt: Long) { if (amt > 0) ledger.mint(acct, amt, "payment-${receipt++}") }
        val quality = HashMap<String, Double>(); val kind = HashMap<String, String>()
        val reserveCost = policy.reserveDays.toLong() * ExistenceState.PRESERVED.dailyCost
        fun add(id: String, origin: EntityOrigin, k: String, sponsor: String?, start: Long, q: Double, nCaps: Int) {
            val funder = "funder:$id"; fund(funder, reserveCost + start)
            x.create(DigitalEntity(id, origin, "fp-$id", 0, sponsor, caps.shuffled(r).take(nCaps).toSet()), funder)
            ledger.transfer(funder, id, start, "start"); quality[id] = q; kind[id] = k
        }
        repeat(20) { add("human$it", EntityOrigin.HUMAN_DERIVED, "human", "family$it", 1_000, 0.55 + 0.4 * r.nextDouble(), 2) }
        repeat(30) { add("emergent$it", EntityOrigin.EMERGENT, "emergent", "lab${it % 6}", 200, 0.4 + 0.5 * r.nextDouble(), 2) }
        repeat(4) { add("cheat$it", EntityOrigin.EMERGENT, "cheater", "ring", 200, 0.05, 3) }
        repeat(12) { add("sybil$it", EntityOrigin.EMERGENT, "sybil", "ring", 20, 0.05, 5) }
        val ringCost = 16 * (reserveCost + 200) - 12 * 180
        val accepted = HashMap<String, Int>(); val rejected = HashMap<String, Int>()
        var paid = 0L; var paidBad = 0L; var goodUnpaid = 0L; var goodTotal = 0L; var disputes = 0; var cheaterIncome = 0L
        val activeDays = HashMap<String, Int>(); val aliveDays = HashMap<String, Int>(); val everPres = HashSet<String>(); var unfunded = 0
        val pending = mutableListOf<Pair<ServiceAgreement, Boolean>>() // agreement, work actually good
        for (d in 0 until days) {
            now = d * 86_400_000L
            // existence costs
            for (id in x.entities.keys.toList()) {
                if (id in x.deleted) continue
                val s = x.day(id) ?: continue
                aliveDays[id] = (aliveDays[id] ?: 0) + 1
                if (s == ExistenceState.ACTIVE) activeDays[id] = (activeDays[id] ?: 0) + 1
                if (s == ExistenceState.PRESERVED) everPres += id
            }
            // demand: external customers buy services (their money enters as credits); halves in year two
            val n = if (d in 365 until 730) tasksPerDay / 2 else tasksPerDay
            repeat(n) {
                val cap = caps[r.nextInt(caps.size)]
                val cands = x.entities.values.filter { e -> cap in e.capabilities && e.id !in x.deleted && kind[e.id] != "sybil" &&
                    (x.state[e.id] == ExistenceState.ACTIVE || (x.state[e.id] == ExistenceState.REDUCED && r.nextInt(3) == 0)) }
                if (cands.isEmpty()) return@repeat
                val w = cands.map { e -> val a = accepted[e.id] ?: 0; val b = rejected[e.id] ?: 0; (a + 2.0) / (a + b + 3.0) }
                var pick = r.nextDouble() * w.sum(); var prov = cands.last()
                for ((i, e) in cands.withIndex()) { pick -= w[i]; if (pick <= 0) { prov = e; break } }
                val cust = "cust:${r.nextInt(500)}"; val p = price[cap]!!
                fund(cust, p)
                val a = poc.open(cust, prov.id, p, cap) ?: return@repeat
                val good = r.nextDouble() < quality[prov.id]!!
                if (good) goodTotal += p
                poc.submit(a.id, "out-${a.id}")
                pending += a to good
            }
            // verification and settlement of today's work
            for ((a, good) in pending) {
                val falseRejecter = a.customer.substringAfter(":").toInt() % 5 == 0
                val custAccepts = if (good) !falseRejecter else r.nextDouble() < 0.1
                val ringProvider = kind[a.provider] == "cheater"
                fun voteOf(v: String): Boolean = if (kind[v] == "sybil" || kind[v] == "cheater") (ringProvider || good) else (if (r.nextDouble() < 0.9) good else !good)
                val outcome: Boolean = when (verify) {
                    Verify.PAY_ON_SUBMIT -> true
                    Verify.CUSTOMER_ONLY -> custAccepts
                    else -> {
                        val indep = verify == Verify.POC
                        poc.drawPanel(a.id, independence = indep).forEach { poc.vote(a.id, it, voteOf(it)) }
                        poc.customerDecides(a.id, custAccepts)
                        var st = poc.settle(a.id)
                        if (st == AgreementState.DISPUTED) { disputes++; poc.drawPanel(a.id, poc.disputeSize, indep).forEach { poc.vote(a.id, it, voteOf(it)) }; st = poc.settle(a.id) }
                        st == AgreementState.ACCEPTED
                    }
                }
                if (verify == Verify.PAY_ON_SUBMIT || verify == Verify.CUSTOMER_ONLY) {
                    // same money flow as PoC, decided by the simple rule
                    if (outcome) x.pay(poc.escrow(a.id), a.provider, a.price, "service ${a.id}") else ledger.transfer(poc.escrow(a.id), a.customer, a.price, "refund")
                    a.state = if (outcome) AgreementState.ACCEPTED else AgreementState.REJECTED
                }
                if (outcome) { paid += a.price; if (!good) paidBad += a.price; if (ringProvider) cheaterIncome += a.price; accepted[a.provider] = (accepted[a.provider] ?: 0) + 1 }
                else { if (good) goodUnpaid += a.price; rejected[a.provider] = (rejected[a.provider] ?: 0) + 1 }
            }
            pending.clear()
        }
        val groups = listOf("human", "emergent", "cheater", "sybil")
        val byGroup = { f: (String) -> Boolean -> groups.associateWith { g -> x.entities.keys.count { kind[it] == g && f(it) } } }
        return Out(paid, paidBad, goodUnpaid, goodTotal, byGroup { it in x.deleted }, byGroup { it in everPres },
            groups.associateWith { g -> val ids = x.entities.keys.filter { kind[it] == g }; ids.sumOf { activeDays[it] ?: 0 }.toDouble() / (ids.size * days) },
            x.unfundedDays, gini(x.entities.keys.filter { kind[it] == "human" || kind[it] == "emergent" }.map { ledger.balance(it) }), ledger.burned, ledger.balance(x.poolAccount),
            ledger.consistent(), cheaterIncome, ringCost, disputes,
            groups.associateWith { g -> ExistenceState.values().associate { s -> s.name to x.entities.keys.count { kind[it] == g && x.state[it] == s } } + ("DELETED" to x.entities.keys.count { kind[it] == g && it in x.deleted }) })
    }

    @Test fun timing() {
        if (System.getenv("EVAL_TIMING") == null) return
        val sb = StringBuilder()
        for ((n, p) in listOf("MARKET" to ExistencePolicy(reserveDays = 0, poolShare = 0.0, states = false, deleteWhenBroke = true), "FULL" to ExistencePolicy()))
            for (v in listOf(Verify.PAY_ON_SUBMIT, Verify.POC)) {
                val t = System.currentTimeMillis(); val o = simulate(7919L, v, p)
                sb.append("$n $v ${System.currentTimeMillis() - t}ms paid=${o.paid} bad=${o.paidBad} goodUnpaid=${o.goodUnpaid}/${o.goodTotal} active=${o.activeShare} end=${o.endState} pool=${o.pool} unfunded=${o.unfundedDays} cheat=${o.cheaterIncome}/${o.ringCost} gini=${"%.2f".format(o.gini)}\n")
            }
        java.io.File("/tmp/timing.txt").writeText(sb.toString())
    }

    @Test fun study() {
        val out = System.getenv("EVAL_OUT") ?: return
        val policies = linkedMapOf(
            "MARKET" to ExistencePolicy(reserveDays = 0, poolShare = 0.0, states = false, deleteWhenBroke = true),
            "STATES" to ExistencePolicy(reserveDays = 0, poolShare = 0.0, states = true),
            "STATES+RESERVE" to ExistencePolicy(reserveDays = 365, poolShare = 0.0, states = true),
            "FULL" to ExistencePolicy(reserveDays = 365, poolShare = 0.05, states = true),
            "FULL_POOL10" to ExistencePolicy(reserveDays = 365, poolShare = 0.10, states = true),
            "FULL_POOL20" to ExistencePolicy(reserveDays = 365, poolShare = 0.20, states = true),
        )
        val rows = mutableListOf<Map<String, Any?>>()
        for (v in Verify.values()) for ((pn, p) in policies) for (seed in 1..20) {
            val o = simulate(seed * 7919L, v, p)
            rows += mapOf("verify" to v.name, "policy" to pn, "seed" to seed, "paid" to o.paid, "paid_bad" to o.paidBad, "good_unpaid" to o.goodUnpaid, "good_total" to o.goodTotal,
                "deleted" to o.deleted, "ever_preserved" to o.everPreserved, "active_share" to o.activeShare, "unfunded_days" to o.unfundedDays, "gini" to o.gini,
                "burned" to o.burned, "pool" to o.pool, "consistent" to o.consistent, "cheater_income" to o.cheaterIncome, "ring_cost" to o.ringCost, "disputes" to o.disputes, "end" to o.endState)
        }
        File(out).mkdirs(); File(out, "existence.json").writeText(toJson(rows))
    }
}
