package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class VoiceCloneTest {
    private class FakeEngine(var verify: Boolean = true) : CloneEngine {
        val deleted = mutableListOf<String>(); var synths = 0
        override suspend fun enroll(profileId: String, sample: ByteArray, challenge: ByteArray, phrase: String) =
            EnrollProof(verify, if (verify) 0.9 else 0.3, if (verify) "ok" else "penutur tidak cocok")
        override suspend fun synthesize(profileId: String, text: String): ByteArray { synths++; return ByteArray(8) }
        override suspend fun delete(profileId: String) { deleted += profileId }
    }
    private fun svc(e: FakeEngine, ledger: EvidenceLedger = EvidenceLedger()) = VoiceCloneService(VoiceProfileStore(), e, ledger) to ledger
    private val all = setOf(VoiceUse.READ_ALOUD, VoiceUse.CALL_ASSISTANCE)

    @Test fun challengeIsRandomPhrase() {
        val a = VoiceChallenge.generate(kotlin.random.Random(1)); val b = VoiceChallenge.generate(kotlin.random.Random(2))
        assertEquals(6, a.split(" ").size); assertNotEquals(a, b)
    }

    @Test fun enrollNeedsConsent() = runTest {
        val (s, _) = svc(FakeEngine())
        assertFailsWith<ConsentRequiredException> { s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", false, all) }
    }

    @Test fun unverifiedOwnerIsRejectedAndEverythingDeleted() = runTest {
        val e = FakeEngine(verify = false); val store = VoiceProfileStore()
        val s = VoiceCloneService(store, e, EvidenceLedger())
        assertFailsWith<OwnerNotVerifiedException> { s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", true, all) }
        assertTrue(store.all().isEmpty()); assertEquals(1, e.deleted.size)
    }

    @Test fun verifiedProfileCanSpeakWithAuditTrailWithoutText() = runTest {
        val e = FakeEngine(); val (s, ledger) = svc(e)
        val p = s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", true, all)
        s.synthesize(p.id, "Halo dunia", VoiceUse.READ_ALOUD, "t")
        val log = ledger.history().filter { it.actionId.contains("/speak/") }
        assertEquals(1, log.size); assertFalse(log.single().evidence!!.contains("Halo"))
    }

    @Test fun blocksSecretsLongTextAndWrongUse() = runTest {
        val e = FakeEngine(); val (s, _) = svc(e)
        val p = s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", true, setOf(VoiceUse.READ_ALOUD))
        assertFailsWith<VoiceNotPermittedException> { s.synthesize(p.id, "kode OTP saya 123456", VoiceUse.READ_ALOUD, "t") }
        assertFailsWith<VoiceNotPermittedException> { s.synthesize(p.id, "a".repeat(601), VoiceUse.READ_ALOUD, "t") }
        assertFailsWith<VoiceNotPermittedException> { s.synthesize(p.id, "halo", VoiceUse.CALL_ASSISTANCE, "t") }
        assertEquals(0, e.synths)
    }

    @Test fun firstCallUtteranceMustDiscloseAi() = runTest {
        val e = FakeEngine(); val (s, _) = svc(e)
        val p = s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", true, all)
        assertFailsWith<DisclosureRequiredException> { s.synthesize(p.id, "Halo, ada yang bisa dibantu?", VoiceUse.CALL_ASSISTANCE, "call1") }
        s.synthesize(p.id, "Halo, ini asisten digital Budi.", VoiceUse.CALL_ASSISTANCE, "call1")
        s.synthesize(p.id, "Baik, saya catat.", VoiceUse.CALL_ASSISTANCE, "call1")
        assertFailsWith<DisclosureRequiredException> { s.synthesize(p.id, "Sesi baru tanpa pengungkapan", VoiceUse.CALL_ASSISTANCE, "call2") }
    }

    @Test fun revokeStopsUseAndDeletesAtEngine() = runTest {
        val e = FakeEngine(); val (s, _) = svc(e)
        val p = s.enroll("a", null, ByteArray(1), ByteArray(1), "x y", true, all)
        s.revoke(p.id)
        assertFailsWith<VoiceNotPermittedException> { s.synthesize(p.id, "halo", VoiceUse.READ_ALOUD, "t") }
        assertTrue(p.id in e.deleted)
    }
}
