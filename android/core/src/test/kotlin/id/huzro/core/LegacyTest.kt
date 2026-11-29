package id.huzro.core

import kotlin.test.*

class LegacyTest {
    private val owner = SoftwareSigner()
    private val ana = SoftwareSigner(); private val budi = SoftwareSigner(); private val stranger = SoftwareSigner()

    private class MemAnchor : HeadAnchor {
        var head: Pair<Int, String>? = null
        override fun publish(version: Int, recordHash: String) { head = version to recordHash }
        override fun latest() = head
    }

    private fun vault(anchor: HeadAnchor? = null): Pair<LegacyVault, () -> String?> {
        var json: String? = null
        var t = 1000L
        return LegacyVault({ json }, { json = it }, { t++ }, owner, anchor) to { json }
    }
    private fun snap(v: LegacyVault, style: String = "casual Indonesian") =
        v.capture("Risky", "AAAA-BBBB-CCCC", "law student, Kypso owner", style, "met Budi; shipped orders", "prefers short replies", 120, 40,
            listOf("profile", "writing style", "memory"))

    private fun plan(wait: Long = 1000) = LegacyPlan(listOf(Guardian("Ana", ana.publicKey), Guardian("Budi", budi.publicKey)), 2, owner.publicKey, wait)
    private fun sig(g: ActivationGate, who: SoftwareSigner, action: String) = who.sign(g.challenge(action).toByteArray())

    @Test fun snapshotIsSignedAndVerifies() {
        val (v, _) = vault()
        val s = snap(v)
        val r = v.latestRecord()!!
        assertTrue(r.verify(s, owner.publicKey))
        assertTrue(v.verifyChain())
        assertFalse(v.verifyChain(stranger.publicKey), "a vault must not verify against someone else's key")
    }

    @Test fun rewrittenChainFailsWithoutTheOwnersKey() {
        val (v, _) = vault(); snap(v); snap(v, "evolved")
        // an attacker rebuilds the vault with their own key
        var json: String? = null
        val fake = LegacyVault({ json }, { json = it }, { 5000L }, stranger)
        fake.capture("Risky", "AAAA-BBBB-CCCC", "fabricated", "fabricated", "fabricated", "", 0, 0, listOf("profile"))
        assertFalse(fake.verifyChain(owner.publicKey))
    }

    @Test fun longVaultStillVerifiesAfterPruning() {
        val (v, read) = vault()
        repeat(120) { snap(v, "style $it") }
        val reloaded = LegacyVault(read, {}, signer = owner)
        assertEquals(50, reloaded.snapshots().size)
        assertTrue(reloaded.verifyChain(), reloaded.check().reason)
    }

    @Test fun rollbackIsCaughtByTheAnchor() {
        val anchor = MemAnchor()
        var json: String? = null
        val v = LegacyVault({ json }, { json = it }, { 1000L }, owner, anchor)
        repeat(3) { snap(v, "s$it") }
        val old = json
        repeat(2) { snap(v, "t$it") }
        json = old // attacker restores an older vault file
        val reloaded = LegacyVault({ json }, {}, signer = owner, anchor = anchor)
        assertFalse(reloaded.verifyChain())
    }

    @Test fun activationNeedsTwoGuardiansAndTheWaitingPeriod() {
        var now = 10_000L
        val (v, _) = vault(); val s = snap(v); val r = v.latestRecord()!!
        var notified = ""
        val g = ActivationGate(plan(wait = 1000), notifyOwner = { notified = it }, clock = { now })
        assertFailsWith<LegacyException> { g.activate(r, s) }
        assertFailsWith<LegacyException> { g.reportDeath("Risky", owner.sign(g.challenge("report").toByteArray())) }
        assertFailsWith<LegacyException> { g.reportDeath("Ana", sig(g, stranger, "report")) }
        g.reportDeath("Ana", sig(g, ana, "report"))
        assertTrue(notified.isNotEmpty(), "the owner must be told at once")
        g.submitDocuments("Ana", "sha256:certificate", sig(g, ana, "documents:sha256:certificate"))
        g.authorize("Ana", sig(g, ana, "authorize:sha256:certificate"))
        g.authorize("Ana", sig(g, ana, "authorize:sha256:certificate"))
        assertEquals(ActivationState.VERIFYING, g.state, "one guardian twice is still one guardian")
        g.authorize("Budi", sig(g, budi, "authorize:sha256:certificate"))
        assertEquals(ActivationState.AUTHORIZED, g.state)
        assertFailsWith<LegacyException> { g.activate(r, s) } // waiting period
        now += 1000
        g.activate(r, s)
        assertEquals(ActivationState.ACTIVE, g.state)
    }

    @Test fun signOfLifeCancelsAndOldSignaturesCannotBeReplayed() {
        val g = ActivationGate(plan(), clock = { 0L })
        val report = sig(g, ana, "report")
        g.reportDeath("Ana", report)
        g.ownerAlive()
        assertEquals(ActivationState.ALIVE, g.state)
        assertFailsWith<LegacyException> { g.reportDeath("Ana", report) }
    }

    @Test fun restartResumesAndDisputesCanBeResolved() {
        var saved: Map<String, Any?> = emptyMap()
        val g = ActivationGate(plan(), onChange = { _, _ -> }, clock = { 0L })
        g.reportDeath("Ana", sig(g, ana, "report"))
        g.submitDocuments("Ana", "h", sig(g, ana, "documents:h"))
        g.authorize("Ana", sig(g, ana, "authorize:h"))
        saved = MiniJson.obj(toJson(g.toMap()))
        val g2 = ActivationGate(plan(), clock = { 0L }).apply { restore(saved) }
        assertEquals(ActivationState.VERIFYING, g2.state)
        g2.dispute("stranger", "objection")
        g2.resolveDispute("Ana", sig(g2, ana, "resolve")); g2.resolveDispute("Budi", sig(g2, budi, "resolve"))
        assertEquals(ActivationState.VERIFYING, g2.state)
        g2.authorize("Budi", sig(g2, budi, "authorize:h"))
        assertEquals(ActivationState.AUTHORIZED, g2.state)
    }

    @Test fun planRefusesSingleGuardianAndOwnerAsGuardian() {
        assertFailsWith<IllegalArgumentException> { LegacyPlan(listOf(Guardian("Ana", ana.publicKey)), 1, owner.publicKey) }
        assertFailsWith<IllegalArgumentException> { LegacyPlan(listOf(Guardian("Ana", ana.publicKey), Guardian("Me", owner.publicKey)), 2, owner.publicKey) }
    }

    @Test fun representationAlwaysDiscloses() {
        val (v, _) = vault(); snap(v)
        val rep = v.representation()!!
        assertTrue(rep.isRepresentation)
        assertTrue(rep.displayName.contains("digital representation"))
        assertTrue(rep.speak("Halo", firstInConversation = true).startsWith(rep.disclosure()))
        assertFalse(rep.speak("Saya masih hidup kok", firstInConversation = false).contains("masih hidup"))
    }

    @Test fun privacyFilterDropsSensitiveSentences() {
        val t = "Suka kopi tanpa gula. Password email saya hunter2024. Gaji saya 12 juta. Jualan tas kulit di Kypso."
        val c = PrivacyFilter.clean(t)
        assertTrue(c.contains("kopi") && c.contains("Kypso"))
        assertFalse(c.contains("hunter2024") || c.contains("12 juta"))
    }
}
