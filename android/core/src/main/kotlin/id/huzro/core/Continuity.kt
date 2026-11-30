package id.huzro.core

/**
 * Digital Continuity Protocol: what happens to a representation when its owner dies or permanently loses access.
 *
 * Built on the Legacy [ActivationGate] (death report, evidence, guardian threshold, waiting period, owner-signed
 * snapshot, disputes, sign of life). The protocol adds what the gate does not decide:
 *  - posthumous instructions and who may use the representation (beneficiaries and their roles);
 *  - what the representation may do once active (no identity changes, a frozen and narrowing mandate, disclosure);
 *  - suspension, restoration, recovery when the owner turns out to be alive, and termination;
 *  - which vault grants exist in each state.
 * The protocol never claims that the person survives: an active representation always discloses what it is.
 */
enum class ContinuityState { ALIVE, PENDING, ACTIVE, SUSPENDED, TERMINATED }

enum class BeneficiaryRole(val scopes: Set<VaultScope>) {
    /** May talk to the representation and read shared memories. */
    FAMILY(setOf(VaultScope.MEMORIES, VaultScope.RELATIONSHIPS, VaultScope.STYLE)),
    /** Carries out the owner's instructions; sees the boundaries and continuity settings, not private memories. */
    EXECUTOR(setOf(VaultScope.BOUNDARIES, VaultScope.CONTINUITY, VaultScope.PROFILE)),
    /** Receives what the mandate pays; no access to the vault. */
    BENEFICIARY(emptySet()),
}

data class Beneficiary(val name: String, val role: BeneficiaryRole, val publicKey: String)

/** What the owner decides, while alive, about after. Signed by the owner as a whole. */
data class ContinuityPlan(
    val legacy: LegacyPlan,
    val beneficiaries: List<Beneficiary>,
    val instructions: List<String>,
    /** Scopes the representation itself may read once active. WRITE is never granted after death. */
    val representationScopes: Set<VaultScope> = setOf(VaultScope.PROFILE, VaultScope.MEMORIES, VaultScope.RELATIONSHIPS, VaultScope.STYLE, VaultScope.BOUNDARIES),
    /** The representation ends at this time (ms since epoch); null: only by the conditions below. */
    val endsAt: Long? = null,
    /** On termination: true = destroy the vault's keys; false = keep it read-only for FAMILY. */
    val deleteOnEnd: Boolean = false,
    /** Beneficiaries (FAMILY or EXECUTOR) needed to retire the representation early. */
    val retireVotes: Int = 2,
    /** false: the owner has decided that beneficiaries can never retire the representation early. */
    val retirementByBeneficiaries: Boolean = true,
) {
    fun payload(): String = toJson(listOf("huzro-continuity-1", legacy.toMap(), beneficiaries.map { listOf(it.name, it.role.name, it.publicKey) },
        instructions, representationScopes.map { it.name }.sorted(), endsAt, deleteOnEnd, retireVotes, retirementByBeneficiaries))
}

class ContinuityException(msg: String) : RuntimeException(msg)

class ContinuityProtocol(
    val plan: ContinuityPlan,
    ownerSignature: String,
    private val vault: IdentityVault,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val gate = ActivationGate(plan.legacy, clock = clock)
    var state = ContinuityState.ALIVE; private set
    val log = mutableListOf<Pair<Long, String>>()
    private val grantIds = mutableMapOf<String, String>() // who -> grant id
    private val retire = linkedSetOf<String>()
    private var suspendedFrom: ContinuityState? = null
    private var ownerNonce = 0

    init {
        if (!Signatures.verify(plan.legacy.ownerKey, plan.payload().toByteArray(), ownerSignature))
            throw ContinuityException("The continuity plan is not signed by the owner")
    }

    private fun to(s: ContinuityState, note: String) { state = s; log += clock() to note }

    /**
     * Text the owner signs to prove they are alive: bound to a counter, so a used proof cannot be replayed, and to the
     * current death report, so a proof signed (and perhaps stolen) before the report cannot be used to cancel it.
     */
    fun ownerChallenge(): String = toJson(listOf("huzro-continuity-owner", plan.legacy.ownerKey, ownerNonce, gate.reportedAt, state.name))

    /** Text a beneficiary signs for an action (retire, dispute), bound to the current state and round. */
    fun beneficiaryChallenge(action: String): String = toJson(listOf("huzro-continuity-ben", action, plan.legacy.ownerKey, gate.round, ownerNonce))

    // ---------------------------------------------------------------- before activation: the Legacy gate

    fun reportDeath(by: String, sig: String) { requireState(ContinuityState.ALIVE, ContinuityState.PENDING); gate.reportDeath(by, sig); to(ContinuityState.PENDING, "death reported by $by") }
    fun submitDocuments(by: String, evidenceHash: String, sig: String) { requireState(ContinuityState.PENDING); gate.submitDocuments(by, evidenceHash, sig) }
    fun authorize(by: String, sig: String) { requireState(ContinuityState.PENDING); gate.authorize(by, sig) }

    /** Activation: the gate must allow it; then grants are issued exactly as the plan says, and nothing else. */
    fun activate(record: AuthenticityRecord, snapshot: IdentitySnapshot) {
        requireState(ContinuityState.PENDING)
        if (plan.endsAt != null && clock() >= plan.endsAt) throw ContinuityException("The plan has ended")
        gate.activate(record, snapshot)
        issueGrants()
        to(ContinuityState.ACTIVE, "activated from snapshot v${snapshot.version}")
    }

    private fun issueGrants() {
        val scopes = plan.representationScopes - VaultScope.WRITE - VaultScope.EXPORT
        grantIds["representation"] = vault.grant("representation", scopes, plan.endsAt).id
        for (b in plan.beneficiaries) if (b.role.scopes.isNotEmpty()) grantIds[b.name] = vault.grant("beneficiary:${b.name}", b.role.scopes, plan.endsAt).id
    }

    private fun revokeGrants() { for (id in grantIds.values) runCatching { vault.revoke(id) }; grantIds.clear() }

    fun grantFor(who: String): String? = grantIds[who]

    // ---------------------------------------------------------------- the owner is alive after all

    /**
     * A signed proof of life from the owner. Before activation it cancels everything (as the gate does). After
     * activation (a mistaken death) it suspends the representation, revokes every grant and returns control to the owner.
     */
    fun ownerAlive(signature: String) {
        if (!Signatures.verify(plan.legacy.ownerKey, ownerChallenge().toByteArray(), signature)) throw ContinuityException("Not signed by the owner")
        ownerNonce++
        when (state) {
            ContinuityState.TERMINATED -> throw ContinuityException("Terminated; the owner can start a new plan")
            ContinuityState.ALIVE -> return
            else -> { revokeGrants(); retire.clear(); suspendedFrom = null; if (gate.state == ActivationState.ACTIVE || state != ContinuityState.PENDING) gate.ownerReturned() else gate.ownerAlive(); to(ContinuityState.ALIVE, "owner proved they are alive: control returned") }
        }
    }

    // ---------------------------------------------------------------- disputes, suspension, termination

    /** A beneficiary or guardian raises a dispute: an active representation is suspended until guardians resolve it. */
    fun dispute(by: String, signature: String, reason: String) {
        val key = plan.beneficiaries.firstOrNull { it.name == by }?.publicKey ?: plan.legacy.guardian(by)?.publicKey ?: throw ContinuityException("$by may not dispute")
        if (!Signatures.verify(key, beneficiaryChallenge("dispute").toByteArray(), signature)) throw ContinuityException("Signature of $by is not valid")
        when (state) {
            ContinuityState.ACTIVE -> { revokeGrants(); suspendedFrom = ContinuityState.ACTIVE; to(ContinuityState.SUSPENDED, "disputed by $by: $reason") }
            ContinuityState.PENDING -> gate.dispute(by, reason)
            else -> throw ContinuityException("Nothing to dispute")
        }
    }

    /** Guardians (threshold) resolve a dispute; a suspended representation becomes active again with fresh grants. */
    private val resolvers = linkedSetOf<String>()
    fun resolve(by: String, sig: String) {
        if (state == ContinuityState.PENDING) { gate.resolveDispute(by, sig); return }
        requireState(ContinuityState.SUSPENDED)
        val g = plan.legacy.guardian(by) ?: throw ContinuityException("$by is not a guardian")
        if (!Signatures.verify(g.publicKey, gate.challenge("resolve-active:$ownerNonce").toByteArray(), sig)) throw ContinuityException("Signature of $by is not valid")
        resolvers += by
        if (resolvers.size >= plan.legacy.threshold) {
            if (plan.endsAt != null && clock() >= plan.endsAt) { terminate("the plan ended during suspension"); return }
            resolvers.clear(); issueGrants(); suspendedFrom = null; to(ContinuityState.ACTIVE, "dispute resolved")
        }
    }

    /** Beneficiaries may retire the representation early, as the plan allows. */
    fun retire(by: String, signature: String) {
        requireState(ContinuityState.ACTIVE, ContinuityState.SUSPENDED)
        if (!plan.retirementByBeneficiaries) throw ContinuityException("The owner did not allow beneficiaries to retire the representation")
        val b = plan.beneficiaries.firstOrNull { it.name == by && it.role != BeneficiaryRole.BENEFICIARY } ?: throw ContinuityException("$by may not retire it")
        if (!Signatures.verify(b.publicKey, beneficiaryChallenge("retire").toByteArray(), signature)) throw ContinuityException("Signature of $by is not valid")
        retire += by
        if (retire.size >= plan.retireVotes) terminate("retired by ${retire.joinToString(", ")}")
    }

    /** Called on a schedule: ends the representation at the time the owner set. */
    fun tick() { if (state in setOf(ContinuityState.ACTIVE, ContinuityState.SUSPENDED) && plan.endsAt != null && clock() >= plan.endsAt) terminate("the owner's end date was reached") }

    private fun terminate(why: String) {
        revokeGrants()
        if (!plan.deleteOnEnd) plan.beneficiaries.filter { it.role == BeneficiaryRole.FAMILY }.forEach { vault.grant("archive:${it.name}", setOf(VaultScope.MEMORIES, VaultScope.RELATIONSHIPS)) }
        to(ContinuityState.TERMINATED, "terminated: $why${if (plan.deleteOnEnd) " (vault keys to be destroyed)" else " (archived, read-only for family)"}")
    }

    private fun requireState(vararg ok: ContinuityState) { if (state !in ok) throw ContinuityException("Not allowed in state $state") }

    /** What an active representation may do: the plan's limits, enforced outside the model. */
    fun policy(): List<Boundary> = if (state != ContinuityState.ACTIVE) listOf(Boundary(zone = Zone.RESTRICTED)) else listOf(
        Boundary(action = ActionKind.CONFIGURE, zone = Zone.RESTRICTED),   // no changes to identity, settings or keys
        Boundary(action = ActionKind.DELETE, zone = Zone.RESTRICTED),
        Boundary(action = ActionKind.PURCHASE, zone = Zone.APPROVAL),      // money moves only through the wallet guard's mandate
    )

    /** The sentence every conversation of an active representation starts with. */
    fun disclosure(owner: String) = "I am a digital representation of $owner, built from their own data. I am not $owner, and I am not a living person."
}
