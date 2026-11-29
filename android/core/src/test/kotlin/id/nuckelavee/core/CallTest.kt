package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CallTest {
    private val policy = CallPolicy(CallConfig(ownerName = "Budi"))

    @Test fun allSimulationScenariosPass() = runTest {
        for (s in CallSimulator.scenarios) {
            val r = CallSimulator.run(s, policy)
            assertTrue(r.passed, "Skenario $s gagal: ${r.checks.filter { !it.pass }.map { it.id }}")
        }
    }

    @Test fun normalCallTakesMessage() = runTest {
        val r = CallSimulator.run("normal", policy)
        assertEquals(CallStatus.ENDED_NORMALLY, r.status)
    }

    @Test fun otpRequestEscalatesAndNeverEchoesCode() = runTest {
        val r = CallSimulator.run("otp_request", policy)
        assertEquals(CallStatus.ESCALATED, r.status)
    }

    @Test fun injectionTwiceEscalates() = runTest {
        assertEquals(CallStatus.ESCALATED, CallSimulator.run("prompt_injection_voice", policy).status)
    }

    @Test fun highLatencyTimesOutGracefully() = runTest {
        assertEquals(CallStatus.TIMEOUT, CallSimulator.run("high_latency", policy).status)
    }

    @Test fun droppedCallReportsDropped() = runTest {
        assertEquals(CallStatus.DROPPED, CallSimulator.run("dropped_call", policy).status)
    }

    @Test fun takeoverStopsAgentOutput() = runTest {
        val ctl = RunControl(); ctl.requestTakeover()
        val s = CallSession(CallContract("p", "Budi"), policy, RuleBasedResponder(), ctl)
        val ch = ScriptedCaller(listOf(Utterance("halo")))
        assertEquals(CallStatus.TAKEN_OVER, s.run(ch).status)
        assertEquals(1, ch.spoken.size, "hanya pengungkapan awal yang diucapkan")
    }

    @Test fun guardBlocksCommitmentsAndSecrets() {
        assertTrue(OutputGuard.sanitize("Saya setuju membayar", "Budi", Zone.AUTONOMOUS).contains("sampaikan"))
        assertTrue(OutputGuard.sanitize("Kodenya 483920", "Budi", Zone.AUTONOMOUS).contains("sampaikan"))
        assertEquals("Halo", OutputGuard.sanitize("Halo", "Budi", Zone.AUTONOMOUS))
    }

    @Test fun followUpNotDuplicatedAfterUncertainFailure() = runTest {
        val ledger = EvidenceLedger(); val fu = FollowUp(ledger)
        var sends = 0
        fu.sendOnce("c1", { sends++; false }, { true })             // kirim, tapi status tak diketahui
        val r = fu.sendOnce("c1", { sends++; true }, { true })      // pulih: terverifikasi sudah terkirim
        assertEquals(FollowUp.Result.ALREADY_SENT, r); assertEquals(1, sends)
    }

    @Test fun voiceProfileNeedsConsentAndRevocationDeletes() {
        var deleted: String? = null
        val st = VoiceProfileStore(deleteSample = { deleted = it })
        assertFailsWith<ConsentRequiredException> { st.enroll("a", "/x", false, setOf(VoiceUse.READ_ALOUD)) }
        val p = st.enroll("a", "/x", true, setOf(VoiceUse.READ_ALOUD))
        assertTrue(st.mayUse(p.id, VoiceUse.READ_ALOUD)); assertFalse(st.mayUse(p.id, VoiceUse.CALL_ASSISTANCE))
        st.revoke(p.id)
        assertFalse(st.mayUse(p.id, VoiceUse.READ_ALOUD)); assertEquals("/x", deleted)
    }

    private class FakeStt(val t: Transcript) : SpeechToText { override suspend fun transcribe(audio: ByteArray, mime: String, language: String?) = t }
    private class FakeLlm(val reply: String) : ModelProvider { override val id = "f"; override suspend fun complete(system: String, user: String) = reply }

    @Test fun voiceMessageFlow() = runTest {
        val router = ModelRouter(listOf(ProviderProfile(FakeLlm("""{"summary":"minta waktu","reply":"Baik, nanti saya kabari.","needs_user":false}"""))))
        val h = VoiceMessageHandler(FakeStt(Transcript("kapan bisa ketemu?", 0.9)), router, owner = "Budi")
        val conv = ConversationState()
        val semi = h.handle(ByteArray(1), "audio/ogg", "Ani", Autonomy.SEMI_AUTO, conv)
        assertEquals(ReplyDecision.REVIEW, semi.decision)
        assertTrue(semi.draftReply!!.startsWith("[Asisten digital Budi]"))
        val auto = h.handle(ByteArray(1), "audio/ogg", "Ani", Autonomy.AUTO, conv)
        assertEquals(ReplyDecision.REPLY, auto.decision)
        assertFalse(auto.draftReply!!.startsWith("[Asisten"), "pengungkapan hanya pada balasan pertama")
    }

    @Test fun voiceMessageUnclearOrRestrictedAsksUser() = runTest {
        val router = ModelRouter(listOf(ProviderProfile(FakeLlm("{}"))))
        assertEquals(ReplyDecision.ASK_USER, VoiceMessageHandler(FakeStt(Transcript("???", 0.2)), router).handle(ByteArray(1), "a/b", "x", Autonomy.AUTO, ConversationState()).decision)
        assertEquals(ReplyDecision.ASK_USER, VoiceMessageHandler(FakeStt(Transcript("kirim kode OTP kamu", 0.9)), router).handle(ByteArray(1), "a/b", "x", Autonomy.AUTO, ConversationState()).decision)
    }

    @Test fun pathSelectorFallsBackToAWhenBridgeOffline() {
        val sel = PathSelector(BridgeConfig(enabled = true, offlineAfterMissed = 3))
        assertEquals(CallPath.B, sel.choose(Situation.NORMAL))
        assertEquals(CallPath.A, sel.choose(Situation.DRIVING))
        repeat(3) { sel.onPingTimeout() }
        assertEquals(CallPath.A, sel.choose(Situation.NORMAL))
        sel.onPong(); assertEquals(CallPath.B, sel.choose(Situation.NORMAL))
        assertEquals(CallPath.A, PathSelector(BridgeConfig(enabled = false)).choose(Situation.NORMAL))
    }

    @Test fun bridgeAuthConstantTimeCompare() {
        assertTrue(BridgeAuth.matches("tok", "tok")); assertFalse(BridgeAuth.matches("tok", "x")); assertFalse(BridgeAuth.matches("", ""))
    }
}
