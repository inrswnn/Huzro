package id.huzro.core

/**
 * Continuum existence layer: digital entities that sustain their own computation by providing verified services.
 *
 *  - Entities are human-derived (a representation, bound to an identity vault) or emergent (no human source).
 *    Neither kind is assumed to be conscious; identity, behaviour and continuity are treated as measurable properties.
 *  - Existence costs credits each day. An entity runs ACTIVE, REDUCED or PRESERVED depending on what it can pay;
 *    PRESERVED keeps identity and memory in storage only, so poverty never deletes an identity.
 *  - Existence Credits are prepaid compute: minted only against payment received from outside, burned when spent on
 *    compute, never created by activity. A double-entry, hash-chained ledger records every movement.
 *  - Earnings come from service agreements: the customer's payment sits in escrow, and Proof of Contribution releases
 *    it only when the customer and an independent, randomly drawn panel of verifiers accept the work.
 *  - Identity, expertise and authority are separate: a representation keeps its owner's expertise, never their
 *    licences or command authority; physical actions go through a gateway with forbidden classes.
 */
enum class EntityOrigin { HUMAN_DERIVED, EMERGENT }
enum class ExistenceState(val dailyCost: Long) { ACTIVE(10), REDUCED(3), PRESERVED(1) }

data class DigitalEntity(
    val id: String,
    val origin: EntityOrigin,
    val identityFingerprint: String,
    val createdAt: Long,
    val sponsor: String? = null,                // a person or entity who created or sponsors it (a relation for verifier independence)
    val capabilities: Set<String> = emptySet(),
    val credentials: Set<String> = emptySet(),  // authority granted by a current issuer, never inherited
)

class ExistenceException(msg: String) : RuntimeException(msg)

// ============================================================================ credits

/** Double-entry ledger of Existence Credits. Accounts never go negative; supply changes only by mint and burn. */
class CreditLedger(private val traced: Boolean = true, private val clock: () -> Long = System::currentTimeMillis) {
    private val bal = HashMap<String, Long>()
    var supply = 0L; private set
    var minted = 0L; private set
    var burned = 0L; private set
    val trace = ExecutionTrace(clock)
    /** Record an event in the hash-chained trace (off only in bulk simulations). */
    fun note(kind: String, detail: String) { if (traced) trace.add(kind, detail) }

    fun balance(acct: String) = bal[acct] ?: 0L

    /** Credits enter only against an external payment (receipt id), one to one with the money received. */
    fun mint(to: String, amount: Long, receipt: String) {
        require(amount > 0 && receipt.isNotBlank()) { "mint needs a positive amount and a payment receipt" }
        bal[to] = balance(to) + amount; supply += amount; minted += amount; note("mint", "$to $amount $receipt")
    }

    fun transfer(from: String, to: String, amount: Long, memo: String): Boolean {
        if (amount <= 0 || balance(from) < amount) { note("refused", "transfer $from->$to $amount ($memo)"); return false }
        bal[from] = balance(from) - amount; bal[to] = balance(to) + amount; note("transfer", "$from->$to $amount $memo"); return true
    }

    /** Credits spent on compute leave circulation. */
    fun burn(from: String, amount: Long, memo: String): Boolean {
        if (amount <= 0 || balance(from) < amount) return false
        bal[from] = balance(from) - amount; supply -= amount; burned += amount; note("burn", "$from $amount $memo"); return true
    }

    /** Invariant: the sum of all balances equals supply, and supply = minted − burned. */
    fun consistent() = bal.values.sum() == supply && supply == minted - burned && bal.values.all { it >= 0 }
}

// ============================================================================ existence rights and metabolism

/**
 * How existence is paid for. [reserveDays] of preservation are locked at creation in the entity's reserve account and
 * can be spent only on preservation. [poolShare] of every payment goes to a community pool that pays preservation for
 * entities whose reserve is spent. With [deleteWhenBroke] (the pure-market baseline) an entity that cannot pay is deleted.
 */
data class ExistencePolicy(
    val reserveDays: Int = 365,
    val poolShare: Double = 0.05,
    val states: Boolean = true,            // false: only ACTIVE or nothing
    val deleteWhenBroke: Boolean = false,
    val savingsDays: Int = 30,             // an entity drops to REDUCED when it has fewer than this many active days of funds
)

class Existence(val ledger: CreditLedger, val policy: ExistencePolicy, private val clock: () -> Long = System::currentTimeMillis) {
    val entities = LinkedHashMap<String, DigitalEntity>()
    val state = HashMap<String, ExistenceState>()
    val deleted = linkedSetOf<String>()
    /** Entity-days on which preservation could be paid from nowhere (the identity was still kept). */
    var unfundedDays = 0; private set
    val poolAccount = "pool:community"
    fun reserve(id: String) = "reserve:$id"

    /** Create an entity; its preservation reserve must be funded up front (by its owner, family or sponsor). */
    fun create(e: DigitalEntity, funder: String) {
        if (e.id in entities) throw ExistenceException("exists")
        val need = policy.reserveDays.toLong() * ExistenceState.PRESERVED.dailyCost
        if (need > 0 && !ledger.transfer(funder, reserve(e.id), need, "preservation reserve")) throw ExistenceException("the preservation reserve must be funded")
        entities[e.id] = e; state[e.id] = ExistenceState.ACTIVE
    }

    /** Pay for one day of existence; choose the state the entity can afford. Returns the state for the day. */
    fun day(id: String): ExistenceState? {
        if (id in deleted) return null
        val bal = ledger.balance(id)
        val want = when {
            !policy.states -> ExistenceState.ACTIVE
            bal >= ExistenceState.ACTIVE.dailyCost * policy.savingsDays -> ExistenceState.ACTIVE
            bal >= ExistenceState.REDUCED.dailyCost -> ExistenceState.REDUCED
            else -> ExistenceState.PRESERVED
        }
        val s = if (want != ExistenceState.PRESERVED && ledger.burn(id, want.dailyCost, "compute ${want.name}")) want
        else if (!policy.states && ledger.burn(id, ExistenceState.ACTIVE.dailyCost, "compute")) ExistenceState.ACTIVE
        else if (policy.deleteWhenBroke) { delete(id, "could not pay for existence"); return null }
        else preserve(id)
        state[id] = s
        return s
    }

    /** Preservation: from the entity's funds, else its reserve, else the community pool; identity is kept either way. */
    private fun preserve(id: String): ExistenceState {
        val c = ExistenceState.PRESERVED.dailyCost
        if (ledger.burn(id, c, "preservation") || ledger.burn(reserve(id), c, "preservation from reserve") || ledger.burn(poolAccount, c, "preservation from pool"))
            return ExistenceState.PRESERVED
        // nothing left anywhere: the identity is still not deleted; it is frozen and recorded as unfunded
        ledger.note("unfunded", id); unfundedDays++
        return ExistenceState.PRESERVED
    }

    fun delete(id: String, why: String) { deleted += id; state.remove(id); ledger.note("deleted", "$id: $why") }

    /** Split a payment to a provider: the community pool's share, the rest to the provider. */
    fun pay(from: String, provider: String, amount: Long, memo: String): Boolean {
        val pool = (amount * policy.poolShare).toLong()
        return ledger.transfer(from, provider, amount - pool, memo) && (pool == 0L || ledger.transfer(from, poolAccount, pool, "pool share: $memo"))
    }
}

// ============================================================================ services and Proof of Contribution

enum class AgreementState { OPEN, SUBMITTED, ACCEPTED, REJECTED, DISPUTED, EXPIRED }

data class ServiceAgreement(val id: String, val customer: String, val provider: String, val price: Long, val capability: String, val deadline: Long,
                            var state: AgreementState = AgreementState.OPEN, var outputHash: String? = null, val votes: MutableMap<String, Boolean> = linkedMapOf(),
                            var customerAccepts: Boolean? = null, var panel: List<String> = emptyList(), var round: Int = 0)

/**
 * Proof of Contribution. The customer's price is escrowed when the agreement is made. After the provider submits,
 * a panel is drawn at random from verifiers who are independent of the provider (not the provider, the customer, the
 * provider's sponsor, entities sharing that sponsor, or recent counterparties). Payment is released when the customer
 * accepts and a majority of the panel accepts; a disagreement between customer and panel is re-reviewed by a larger
 * panel, whose majority decides. Verifiers whose vote goes against the final decision lose standing; verifiers below
 * a floor stop being drawn.
 */
class ProofOfContribution(private val existence: Existence, private val rnd: java.util.Random, val panelSize: Int = 3, val disputeSize: Int = 7,
                          private val clock: () -> Long = System::currentTimeMillis) {
    val agreements = LinkedHashMap<String, ServiceAgreement>()
    val standing = HashMap<String, Double>()               // verifier reliability in [0, 1]
    private val recent = HashMap<String, ArrayDeque<String>>() // provider -> recent counterparties
    private var seq = 0
    private val ledger get() = existence.ledger
    fun escrow(id: String) = "escrow:$id"

    fun open(customer: String, provider: String, price: Long, capability: String, days: Int = 7): ServiceAgreement? {
        val a = ServiceAgreement("sa${++seq}", customer, provider, price, capability, clock() + days * 86_400_000L)
        if (!ledger.transfer(customer, escrow(a.id), price, "escrow ${a.id}")) return null
        agreements[a.id] = a; return a
    }

    fun submit(id: String, outputHash: String) { val a = agreements[id] ?: return; if (a.state == AgreementState.OPEN) { a.outputHash = outputHash; a.state = AgreementState.SUBMITTED } }

    private fun related(v: String, a: ServiceAgreement): Boolean {
        val pv = existence.entities[a.provider]; val ev = existence.entities[v]
        return v == a.provider || v == a.customer || (pv?.sponsor != null && (v == pv.sponsor || ev?.sponsor == pv.sponsor)) ||
            recent[a.provider]?.contains(v) == true || recent[v]?.contains(a.provider) == true
    }

    /** Draw a panel of independent verifiers with the needed capability and good standing. */
    fun drawPanel(id: String, size: Int = panelSize, independence: Boolean = true): List<String> {
        val a = agreements[id] ?: return emptyList()
        val pool = existence.entities.values.filter { e -> e.id !in existence.deleted && a.capability in e.capabilities && (standing[e.id] ?: 0.7) >= 0.3 &&
            e.id != a.provider && e.id != a.customer && (!independence || !related(e.id, a)) && e.id !in a.panel }.map { it.id }.toMutableList()
        java.util.Collections.shuffle(pool, rnd)
        val p = pool.take(size); a.panel = a.panel + p; return p
    }

    fun vote(id: String, verifier: String, accept: Boolean) { val a = agreements[id] ?: return; if (verifier in a.panel) a.votes[verifier] = accept }
    fun customerDecides(id: String, accept: Boolean) { agreements[id]?.customerAccepts = accept }

    /** Settle: release to the provider, refund the customer, or open a dispute. */
    fun settle(id: String): AgreementState {
        val a = agreements[id] ?: throw ExistenceException("no agreement")
        if (a.state != AgreementState.SUBMITTED && a.state != AgreementState.DISPUTED) {
            if (a.state == AgreementState.OPEN && clock() > a.deadline) { refund(a); a.state = AgreementState.EXPIRED }
            return a.state
        }
        val current = if (a.round == 0) a.panel.take(panelSize) else a.panel.drop(panelSize)
        val yes = current.count { a.votes[it] == true }; val panelAccepts = yes * 2 > current.size
        val decision: Boolean = when {
            a.round == 0 && a.customerAccepts == panelAccepts -> panelAccepts
            a.round == 0 -> { a.round = 1; a.state = AgreementState.DISPUTED; return a.state } // customer and panel disagree
            else -> panelAccepts // the larger panel decides
        }
        for (v in a.panel) a.votes[v]?.let { standing[v] = ((standing[v] ?: 0.7) * 0.9 + (if (it == decision) 0.1 else 0.0)).coerceIn(0.0, 1.0) }
        if (decision) { existence.pay(escrow(id), a.provider, a.price, "service ${a.id}"); a.state = AgreementState.ACCEPTED } else { refund(a); a.state = AgreementState.REJECTED }
        recent.getOrPut(a.provider) { ArrayDeque() }.apply { addLast(a.customer); if (size > 20) removeFirst() }
        return a.state
    }

    private fun refund(a: ServiceAgreement) { ledger.transfer(escrow(a.id), a.customer, ledger.balance(escrow(a.id)), "refund ${a.id}") }
}

// ============================================================================ physical execution

enum class PhysicalClass { SIMULATION, OBSERVATION, MANIPULATION, VEHICLE, MEDICAL_INTERVENTION, FORCE }

/**
 * Gateway for actions in the physical world. Simulation and observation need a valid authority ticket; manipulation
 * and vehicles also need a named human operator's co-signature and a credential issued for that class; medical
 * intervention and any use of force are refused outright: a digital entity never holds that authority.
 */
class PhysicalGateway(private val authority: Authority) {
    data class Request(val entity: DigitalEntity, val cls: PhysicalClass, val step: Step, val ticket: String?, val operatorCosign: String? = null)
    fun decide(r: Request, operatorKey: (String) -> Boolean): Pair<Boolean, String> = when (r.cls) {
        PhysicalClass.FORCE, PhysicalClass.MEDICAL_INTERVENTION -> false to "forbidden for digital entities"
        PhysicalClass.MANIPULATION, PhysicalClass.VEHICLE ->
            if (r.cls.name !in r.entity.credentials) false to "no current credential for ${r.cls}"
            else if (r.operatorCosign == null || !operatorKey(r.operatorCosign)) false to "a human operator must co-sign"
            else if (!authority.consume(r.ticket, r.step)) false to "approval not valid for this step"
            else true to "allowed with operator"
        else -> if (authority.consume(r.ticket, r.step)) true to "allowed" else false to "approval not valid for this step"
    }

    companion object {
        /** A representation keeps the person's expertise, not their authority: credentials are dropped at activation. */
        fun posthumous(e: DigitalEntity) = e.copy(credentials = emptySet())
    }
}
