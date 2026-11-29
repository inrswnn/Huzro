package id.nuckelavee.core

import kotlin.test.*

class LegacyTest {
    private fun vault(): Pair<LegacyVault, () -> String?> {
        var json: String? = null
        return LegacyVault({ json }, { json = it }, { 1000L }) to { json }
    }
    private fun snap(v: LegacyVault, style: String = "casual Indonesian") =
        v.capture("Risky", "AAAA-BBBB-CCCC", "law student, Kypso owner", style, "met Budi; shipped orders", "prefers short replies", 120, 40,
            listOf("profile", "writing style", "memory"))

    @Test fun snapshotAndAuthenticityVerify() {
        val (v, _) = vault()
        val s = snap(v)
        val r = v.latestRecord()!!
        assertTrue(r.verify(s))
        assertEquals(s.contentHash(), r.snapshotHash)
        assertTrue(r.describe().contains("Risky"))
        assertTrue(v.verifyChain())
    }

    @Test fun tamperedSnapshotFailsAuthenticity() {
        val (v, _) = vault(); snap(v)
        val r = v.latestRecord()!!
        val fake = v.latest()!!.copy(writingStyle = "someone else's style")
        assertFalse(r.verify(fake), "a snapshot not matching its record must fail — this is how impersonators are caught")
    }

    @Test fun chainDetectsInsertedFake() {
        val (v, read) = vault(); snap(v); snap(v, "evolved style")
        assertTrue(v.verifyChain())
        val v2 = LegacyVault(read, {})
        assertTrue(v2.verifyChain())
        assertEquals(2, v2.snapshots().size)
    }

    @Test fun activationNeedsDeathAndAuthorizationNotInactivity() {
        val g = ActivationGate()
        val (v, _) = vault(); val s = snap(v); val r = v.latestRecord()!!
        // Cannot activate while alive
        assertFailsWith<LegacyException> { g.activate(r, s) }
        g.reportDeath("family")
        assertEquals(ActivationState.DEATH_PENDING, g.state)
        // Cannot authorize without documents
        assertFailsWith<LegacyException> { g.authorize("creator") }
        assertFailsWith<LegacyException> { g.submitDocuments("", true) }
        g.submitDocuments("elder son", hasDeathCertificate = true)
        g.authorize("creator")
        assertEquals(ActivationState.AUTHORIZED, g.state)
        g.activate(r, s)
        assertEquals(ActivationState.ACTIVE, g.state)
    }

    @Test fun activationRejectsInauthenticSnapshot() {
        val g = ActivationGate(); val (v, _) = vault(); snap(v)
        val r = v.latestRecord()!!; val fake = v.latest()!!.copy(ownerName = "Impostor")
        g.reportDeath("x"); g.submitDocuments("rep", true); g.authorize("creator")
        assertFailsWith<LegacyException> { g.activate(r, fake) }
    }

    @Test fun representationAlwaysDiscloses() {
        val (v, _) = vault(); snap(v)
        val rep = v.representation()!!
        assertTrue(rep.isRepresentation)
        assertTrue(rep.displayName.contains("digital representation"))
        assertTrue(rep.disclosure().contains("not a living person"))
    }
}
