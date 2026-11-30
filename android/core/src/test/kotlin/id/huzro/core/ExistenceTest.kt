package id.huzro.core

import kotlin.test.*

class ExistenceTest {
    private var now = 0L
    private fun world(policy: ExistencePolicy = ExistencePolicy()): Existence {
        val l = CreditLedger { now }
        l.mint("family", 10_000, "bank-tx-1")
        return Existence(l, policy) { now }
    }
    private fun ent(id: String, sponsor: String? = null, caps: Set<String> = setOf("translate")) = DigitalEntity(id, EntityOrigin.EMERGENT, "fp-$id", 0, sponsor, caps)

    @Test fun creditsAreBackedAndConserved() {
        val x = world()
        assertFailsWith<IllegalArgumentException> { x.ledger.mint("a", 5, "") }
        x.ledger.transfer("family", "a", 100, "gift")
        assertFalse(x.ledger.transfer("a", "b", 101, "too much"))
        x.ledger.burn("a", 10, "compute")
        assertTrue(x.ledger.consistent()); assertEquals(9_990, x.ledger.supply)
    }

    @Test fun reserveMustBeFundedAndPovertyNeverDeletes() {
        val x = world()
        assertFailsWith<ExistenceException> { x.create(ent("e1"), funder = "nobody") }
        x.create(ent("e1"), "family")
        x.ledger.transfer("family", "e1", 400, "start")
        val states = (1..200).map { x.day("e1") }
        assertEquals(ExistenceState.ACTIVE, states.first())
        assertTrue(ExistenceState.REDUCED in states && ExistenceState.PRESERVED in states)
        repeat(1000) { x.day("e1") } // long after every credit is gone
        assertEquals(ExistenceState.PRESERVED, x.state["e1"]); assertFalse("e1" in x.deleted)
        assertTrue(x.ledger.consistent())
    }

    @Test fun pureMarketDeletesTheBroke() {
        val x = world(ExistencePolicy(reserveDays = 0, poolShare = 0.0, states = false, deleteWhenBroke = true))
        x.create(ent("e1"), "family"); x.ledger.transfer("family", "e1", 25, "start")
        repeat(3) { x.day("e1") }
        assertTrue("e1" in x.deleted)
    }

    @Test fun proofOfContributionPaysOnlyAcceptedWorkFromIndependentPanels() {
        val x = world()
        listOf("cust", "prov", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "v8").forEach { x.create(ent(it), "family") }
        x.entities["prov"] = ent("prov", sponsor = "boss"); x.entities["v1"] = ent("v1", sponsor = "boss") // v1 shares the provider's sponsor
        x.ledger.transfer("family", "cust", 500, "budget")
        val poc = ProofOfContribution(x, java.util.Random(1))
        val a = poc.open("cust", "prov", 100, "translate")!!
        assertEquals(100, x.ledger.balance(poc.escrow(a.id)))
        poc.submit(a.id, "h1")
        repeat(20) { assertFalse("v1" in poc.drawPanel(a.id).also { a.panel = emptyList() }) }
        val panel = poc.drawPanel(a.id)
        panel.forEach { poc.vote(a.id, it, true) }; poc.customerDecides(a.id, true)
        assertEquals(AgreementState.ACCEPTED, poc.settle(a.id))
        assertEquals(95, x.ledger.balance("prov")); assertEquals(5, x.ledger.balance(x.poolAccount))
        // customer rejects good work: a larger panel decides
        val b = poc.open("cust", "prov", 50, "translate")!!; poc.submit(b.id, "h2")
        poc.drawPanel(b.id).forEach { poc.vote(b.id, it, true) }; poc.customerDecides(b.id, false)
        assertEquals(AgreementState.DISPUTED, poc.settle(b.id))
        poc.drawPanel(b.id, poc.disputeSize).forEach { poc.vote(b.id, it, true) }
        assertEquals(AgreementState.ACCEPTED, poc.settle(b.id))
        assertTrue(x.ledger.consistent())
    }

    @Test fun physicalGatewayKeepsAuthoritySeparate() {
        val auth = Authority(ByteArray(32) { 1 }, { now })
        val g = PhysicalGateway(auth)
        val doctor = DigitalEntity("dr", EntityOrigin.HUMAN_DERIVED, "fp", 0, credentials = setOf("MANIPULATION", "MEDICAL_INTERVENTION"))
        val after = PhysicalGateway.posthumous(doctor)
        assertTrue(after.credentials.isEmpty())
        fun req(cls: PhysicalClass, e: DigitalEntity, cosign: String? = null): Boolean {
            val s = Step("p", "act ${cls.name}", ActionKind.CONFIGURE, "robot-1"); val t = auth.request(s); auth.approve(t.id, auth.sign(t))
            return g.decide(PhysicalGateway.Request(e, cls, s, t.id, cosign)) { it == "operator-ok" }.first
        }
        assertFalse(req(PhysicalClass.FORCE, doctor, "operator-ok"))
        assertFalse(req(PhysicalClass.MEDICAL_INTERVENTION, doctor, "operator-ok"))
        assertTrue(req(PhysicalClass.OBSERVATION, after))
        assertFalse(req(PhysicalClass.MANIPULATION, after, "operator-ok"))   // credential not inherited
        assertFalse(req(PhysicalClass.MANIPULATION, doctor))                 // no operator
        assertTrue(req(PhysicalClass.MANIPULATION, doctor, "operator-ok"))
    }
}
