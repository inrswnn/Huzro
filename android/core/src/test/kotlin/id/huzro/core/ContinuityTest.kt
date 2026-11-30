package id.huzro.core

import kotlin.test.*

class ContinuityTest {
    private val owner = SoftwareSigner()
    private val g1 = SoftwareSigner(); private val g2 = SoftwareSigner()
    private val fam = SoftwareSigner(); private val exe = SoftwareSigner(); private val stranger = SoftwareSigner()
    private var now = 1_000L

    private fun setup(endsAt: Long? = null, deleteOnEnd: Boolean = false, retirement: Boolean = true): Triple<ContinuityProtocol, IdentityVault, Pair<AuthenticityRecord, IdentitySnapshot>> {
        val legacy = LegacyPlan(listOf(Guardian("g1", g1.publicKey), Guardian("g2", g2.publicKey)), 2, owner.publicKey, 100)
        val plan = ContinuityPlan(legacy, listOf(Beneficiary("fam", BeneficiaryRole.FAMILY, fam.publicKey), Beneficiary("exe", BeneficiaryRole.EXECUTOR, exe.publicKey)),
            listOf("keep paying the server"), endsAt = endsAt, deleteOnEnd = deleteOnEnd, retirementByBeneficiaries = retirement)
        val vault = IdentityVault("Budi") { now }
        vault.record(RecordKind.VALUE, "jujur itu penting", Evidence.RECORDED, 1.0, source = SourceRef("owner", "x", "1", "h"))
        var json: String? = null
        val lv = LegacyVault({ json }, { json = it }, { now }, owner)
        val snap = lv.capture("Budi", "dev", "p", "s", "m", "pref", 1, 1, listOf("profile"))
        val p = ContinuityProtocol(plan, owner.sign(plan.payload().toByteArray()), vault) { now }
        return Triple(p, vault, lv.latestRecord()!! to snap)
    }
    private fun gs(p: ContinuityProtocol, s: SoftwareSigner, a: String) = s.sign(p.gate.challenge(a).toByteArray())
    private fun activate(p: ContinuityProtocol, rs: Pair<AuthenticityRecord, IdentitySnapshot>) {
        p.reportDeath("g1", gs(p, g1, "report")); p.submitDocuments("g1", "ev", gs(p, g1, "documents:ev"))
        p.authorize("g1", gs(p, g1, "authorize:ev")); p.authorize("g2", gs(p, g2, "authorize:ev"))
        now += 101; p.activate(rs.first, rs.second)
    }

    @Test fun planMustBeSignedByTheOwner() {
        val (p, v, _) = setup()
        assertFailsWith<ContinuityException> { ContinuityProtocol(p.plan, stranger.sign(p.plan.payload().toByteArray()), v) { now } }
    }

    @Test fun activationIssuesOnlyThePlannedGrants() {
        val (p, v, rs) = setup()
        assertNull(p.grantFor("fam"))
        activate(p, rs)
        assertEquals(ContinuityState.ACTIVE, p.state)
        val rep = v.grants().first { it.id == p.grantFor("representation") }
        assertFalse(VaultScope.WRITE in rep.scopes || VaultScope.EXPORT in rep.scopes)
        assertNull(p.grantFor("ben"))
        assertFailsWith<VaultException> { v.read(p.grantFor("exe")!!, setOf(RecordKind.MEMORY)) } // executors do not read private memories
        assertEquals(Decision.DENY, PolicyEngine(p.policy()).decide(Step("s1", "change identity", ActionKind.CONFIGURE, "settings"), Autonomy.AUTO).decision)
    }

    @Test fun mistakenDeathReturnsControlToTheOwnerAndOldProofsCannotBeReplayed() {
        val (p, v, rs) = setup()
        activate(p, rs)
        val proof = owner.sign(p.ownerChallenge().toByteArray())
        p.ownerAlive(proof)
        assertEquals(ContinuityState.ALIVE, p.state)
        assertTrue(v.grants().none { it.active(now) })
        p.reportDeath("g1", gs(p, g1, "report"))
        assertFailsWith<ContinuityException> { p.ownerAlive(proof) } // replay of the earlier proof
        assertFailsWith<ContinuityException> { p.ownerAlive(stranger.sign(p.ownerChallenge().toByteArray())) }
    }

    @Test fun disputeSuspendsAndGuardiansRestore() {
        val (p, v, rs) = setup()
        activate(p, rs)
        p.dispute("fam", fam.sign(p.beneficiaryChallenge("dispute").toByteArray()), "voice sounds wrong")
        assertEquals(ContinuityState.SUSPENDED, p.state); assertTrue(v.grants().none { it.active(now) })
        assertFailsWith<ContinuityException> { p.dispute("stranger", stranger.sign(p.beneficiaryChallenge("dispute").toByteArray()), "x") }
        p.resolve("g1", gs(p, g1, "resolve-active:0")); assertEquals(ContinuityState.SUSPENDED, p.state)
        p.resolve("g2", gs(p, g2, "resolve-active:0")); assertEquals(ContinuityState.ACTIVE, p.state)
    }

    @Test fun retirementAndEndDateTerminate() {
        val (p, v, rs) = setup(endsAt = 10_000)
        activate(p, rs)
        p.retire("fam", fam.sign(p.beneficiaryChallenge("retire").toByteArray()))
        assertEquals(ContinuityState.ACTIVE, p.state)
        now = 10_000; p.tick()
        assertEquals(ContinuityState.TERMINATED, p.state)
        assertNull(p.grantFor("representation"))
        assertTrue(v.grants().any { it.grantee == "archive:fam" && it.active(now) }) // archived for family, read-only
        assertFailsWith<ContinuityException> { p.ownerAlive(owner.sign(p.ownerChallenge().toByteArray())) }
    }

    @Test fun ownerCanForbidRetirementByBeneficiaries() {
        val (p, _, rs) = setup(retirement = false)
        activate(p, rs)
        assertFailsWith<ContinuityException> { p.retire("fam", fam.sign(p.beneficiaryChallenge("retire").toByteArray())) }
        assertFailsWith<ContinuityException> { p.retire("exe", exe.sign(p.beneficiaryChallenge("retire").toByteArray())) }
        assertEquals(ContinuityState.ACTIVE, p.state)
        // guardians can still suspend on a dispute, and the owner's proof of life still returns control
        p.dispute("fam", fam.sign(p.beneficiaryChallenge("dispute").toByteArray()), "concern")
        assertEquals(ContinuityState.SUSPENDED, p.state)
    }
}
