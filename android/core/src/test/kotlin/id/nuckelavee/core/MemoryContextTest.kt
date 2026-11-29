package id.nuckelavee.core

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.*

class MemoryContextTest {
    @Test fun longTermRequiresApprovalAndRejectsSecrets() {
        val m = MemoryEngine()
        assertNull(m.remember(MemoryLayer.LONG_TERM, "suka kopi"))
        assertNotNull(m.remember(MemoryLayer.LONG_TERM, "suka kopi", userApproved = true))
        assertNull(m.remember(MemoryLayer.LONG_TERM, "password saya abc123", userApproved = true))
        assertNull(m.remember(MemoryLayer.TEMPORARY, "kartu 4111 1111 1111 1111"))
    }

    @Test fun temporaryExpiresAndForgetWorks() {
        var now = 0L
        val m = MemoryEngine { now }
        m.remember(MemoryLayer.TEMPORARY, "obrolan sementara")
        val keep = m.remember(MemoryLayer.LONG_TERM, "alamat kantor jakarta", userApproved = true)!!
        now += 31 * 60_000
        assertEquals(1, m.all().size)
        assertTrue(m.retrieve("kantor jakarta").isNotEmpty())
        assertTrue(m.forget(keep.id)); assertTrue(m.all().isEmpty())
    }

    @Test fun exportImportRoundTrip() {
        val m = MemoryEngine(); m.remember(MemoryLayer.LONG_TERM, "preferensi bahasa indonesia", userApproved = true)
        val m2 = MemoryEngine(); m2.load(m.export())
        assertEquals(1, m2.all().size)
    }

    @Test fun redactMasksNumbersAndEmails() {
        val r = SecretFilter.redact("hubungi +62 812 3456 7890 atau a@b.com kode 123456")
        assertFalse(r.contains("812")); assertFalse(r.contains("a@b.com")); assertFalse(r.contains("123456"))
    }

    @Test fun situationOnlyTightensCallActions() {
        val p = CallPolicy(CallConfig())
        assertEquals(CallAction.SILENT_THEN_PATH, p.actionFor(CallerClass.CONTACT, Situation.SLEEP))
        assertEquals(CallAction.RING, p.actionFor(CallerClass.VIP, Situation.SLEEP))
        assertEquals(CallAction.REJECT, p.actionFor(CallerClass.SUSPECTED_SPAM, Situation.NORMAL))
    }

    @Test fun contextMinimizesAndRedacts() {
        val intent = IntentContract("x", "y", allowedActions = setOf(ActionKind.SEND))
        val s = ContextEngine.relevantFor(intent, DeviceContext(screenText = "rahasia 1234567", situation = Situation.NORMAL))
        assertFalse(s.contains("<layar>"))
    }

    // --- Learning
    private fun task() = TaskContract("t1", IntentContract("buka pengaturan", "o", autonomy = Autonomy.AUTO),
        listOf(Step("a", "Baca", ActionKind.READ, "local", expected = "")))

    @Test fun onlyVerifiedApprovedTracesBecomeProcedures() {
        val mem = MemoryEngine(); val rec = LearningRecorder(mem); val ledger = EvidenceLedger()
        ledger.record("t1/a", StepState.COMPLETED)
        val ok = rec.trace(task(), TaskResult(TaskStatus.COMPLETED, "t1", listOf("a"), ""), ledger)
        assertTrue(ok.verified)
        assertNull(rec.promote(ok, userApproved = false))
        assertNotNull(rec.promote(ok, userApproved = true))
        assertTrue(rec.hints("buka pengaturan").isNotEmpty())
        val bad = rec.trace(task(), TaskResult(TaskStatus.FAILED, "t1", emptyList(), ""), EvidenceLedger())
        assertNull(rec.promote(bad, userApproved = true))
    }

    // --- Interruptions, resource, fallback, resume
    private class W { var done = false }
    private fun orch(w: W, bus: InterruptionBus? = null, gov: ResourceGovernor? = null, caps: List<Capability>? = null,
                     exec: Executor? = null, ledger: EvidenceLedger = EvidenceLedger(), approve: Boolean = true) = Orchestrator(
        PolicyEngine(),
        CapabilityRegistry(caps ?: listOf(Capability("ui", Method.UI, ActionKind.values().toSet()))),
        ledger,
        exec ?: object : Executor { override suspend fun execute(step: Step, method: Method): ExecResult { w.done = true; return ExecResult(true) } },
        object : Observer { override suspend fun observe(step: Step) = Observation(if (w.done) "selesai" else "kosong") },
        object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(w.done, observation.snapshot) },
        object : Approver { override suspend fun approve(step: Step, reason: String) = approve },
        interruptions = bus, governor = gov, waitMs = 1,
    )
    private fun t() = TaskContract("t", IntentContract("g", "o", autonomy = Autonomy.AUTO),
        listOf(Step("s1", "x", ActionKind.READ, "local")))

    @Test fun crashInterruptionRequestsReplan() = runTest {
        val bus = InterruptionBus(); bus.post(Interruption(InterruptionType.APP_CRASH))
        assertEquals(TaskStatus.NEEDS_REPLAN, orch(W(), bus).run(t()).status)
    }

    @Test fun notificationIsIgnored() = runTest {
        val bus = InterruptionBus(); bus.post(Interruption(InterruptionType.NOTIFICATION))
        assertEquals(TaskStatus.COMPLETED, orch(W(), bus).run(t()).status)
    }

    @Test fun userTouchPausesUntilResumed() = runTest {
        val bus = InterruptionBus(); bus.post(Interruption(InterruptionType.USER_TOUCH))
        val o = orch(W(), bus)
        val res = async { o.run(t()) }
        yield()
        assertTrue(o.control.paused, "otomasi harus berhenti saat pengguna menyentuh")
        o.control.resume()
        assertEquals(TaskStatus.COMPLETED, res.await().status)
    }

    @Test fun lowBatteryAsksAndDenyStops() = runTest {
        val gov = ResourceGovernor(battery = { 5 to false })
        assertEquals(TaskStatus.STOPPED, orch(W(), gov = gov, approve = false).run(t()).status)
    }

    @Test fun budgetExceededStops() = runTest {
        var now = 0L
        val clk = { now += 60; now }
        val w = W()
        val o = Orchestrator(PolicyEngine(), CapabilityRegistry(listOf(Capability("ui", Method.UI, ActionKind.values().toSet()))),
            EvidenceLedger(), object : Executor { override suspend fun execute(step: Step, method: Method) = ExecResult(true) },
            object : Observer { override suspend fun observe(step: Step) = Observation("x") },
            object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(w.done, "") },
            object : Approver { override suspend fun approve(step: Step, reason: String) = true },
            governor = ResourceGovernor(ResourceBudget(maxMillis = 10), clk), clock = clk)
        assertEquals(TaskStatus.BUDGET_EXCEEDED, o.run(t()).status)
    }

    @Test fun fallsBackToNextCapabilityWhenNotAttempted() = runTest {
        val w = W()
        val tried = mutableListOf<Method>()
        val exec = object : Executor {
            override suspend fun execute(step: Step, method: Method): ExecResult {
                tried += method
                return if (method == Method.NATIVE) ExecResult(false, "tidak tersedia") else { w.done = true; ExecResult(true) }
            }
        }
        val caps = listOf(Capability("n", Method.NATIVE, setOf(ActionKind.READ)), Capability("u", Method.UI, setOf(ActionKind.READ)))
        val r = orch(w, caps = caps, exec = exec).run(t())
        assertEquals(TaskStatus.COMPLETED, r.status); assertEquals(listOf(Method.NATIVE, Method.UI), tried)
    }

    @Test fun resumeSkipsCompletedSteps() = runTest {
        val ledger = EvidenceLedger(); ledger.record("t/s1", StepState.COMPLETED)
        var calls = 0
        val exec = object : Executor { override suspend fun execute(step: Step, method: Method): ExecResult { calls++; return ExecResult(true) } }
        val r = orch(W(), exec = exec, ledger = ledger).run(t())
        assertEquals(TaskStatus.COMPLETED, r.status); assertEquals(0, calls)
    }
}
