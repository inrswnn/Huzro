package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OrchestratorTest {

    /** Dunia palsu: pesan "terkirim" hanya bila world.sent == true. */
    private class World { var sent = 0; var snapshotCounter = 0 }

    private fun build(world: World, executor: Executor, approve: Boolean = true, observeStatic: Boolean = false) = Orchestrator(
        policy = PolicyEngine(),
        registry = CapabilityRegistry(listOf(Capability("ui", Method.UI, ActionKind.values().toSet()))),
        ledger = EvidenceLedger(),
        executor = executor,
        observer = object : Observer {
            override suspend fun observe(step: Step) =
                Observation(if (observeStatic) "static" else "sent=${world.sent};n=${world.snapshotCounter++}")
        },
        verifier = object : Verifier {
            override fun verify(step: Step, observation: Observation) =
                Verdict(world.sent > 0, observation.snapshot)
        },
        approver = object : Approver { override suspend fun approve(step: Step, reason: String) = approve },
    )

    private fun task(autonomy: Autonomy = Autonomy.AUTO) = TaskContract(
        id = "t1",
        intent = IntentContract("kirim pesan", "pesan terkirim", autonomy = autonomy),
        steps = listOf(Step("send", "Kirim pesan", ActionKind.SEND, "mail", consequential = true)),
    )

    @Test fun doesNotResendWhenFirstAttemptCrashedAfterSending() = runTest {
        val world = World()
        var calls = 0
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method): ExecResult {
                calls++
                world.sent++            // efek nyata terjadi...
                error("app crash")      // ...tetapi eksekutor melaporkan kegagalan
            }
        })
        val r = o.run(task())
        assertEquals(TaskStatus.COMPLETED, r.status)
        assertEquals(1, calls, "Tidak boleh mengirim ganda")
        assertEquals(1, world.sent)
    }

    @Test fun userDenialStopsBeforeAnyExecution() = runTest {
        val world = World()
        var calls = 0
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method): ExecResult { calls++; return ExecResult(true) }
        }, approve = false)
        val r = o.run(task(Autonomy.PERMISSION))
        assertEquals(TaskStatus.DENIED_BY_USER, r.status)
        assertEquals(0, calls)
    }

    @Test fun attemptedActionWithoutEvidenceIsNotSuccess() = runTest {
        val world = World()
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method) = ExecResult(true) // "klik" tapi tak ada efek
        })
        val r = o.run(task())
        assertTrue(r.status == TaskStatus.FAILED || r.status == TaskStatus.DEADLOCK)
        assertTrue(r.verifiedSteps.isEmpty())
    }

    @Test fun unchangedEnvironmentIsDeadlock() = runTest {
        val world = World()
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method) = ExecResult(true)
        }, observeStatic = true)
        val t = task().copy(maxAttemptsPerStep = 5)
        assertEquals(TaskStatus.DEADLOCK, o.run(t).status)
    }

    @Test fun stopRequestedHaltsTask() = runTest {
        val world = World()
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method) = ExecResult(true)
        })
        o.control.stop()
        assertEquals(TaskStatus.STOPPED, o.run(task()).status)
    }

    @Test fun stepOutsideContractIsBlocked() = runTest {
        val world = World()
        val o = build(world, object : Executor {
            override suspend fun execute(step: Step, method: Method) = ExecResult(true)
        })
        val t = task().copy(intent = task().intent.copy(restrictedActions = setOf(ActionKind.SEND)))
        assertEquals(TaskStatus.BLOCKED, o.run(t).status)
    }

    @Test fun inconclusiveEvidenceOnConsequentialActionIsNeverRetried() = runTest {
        var calls = 0
        val o = Orchestrator(PolicyEngine(), CapabilityRegistry(listOf(Capability("n", Method.NATIVE, ActionKind.values().toSet()))), EvidenceLedger(),
            object : Executor { override suspend fun execute(step: Step, method: Method): ExecResult { calls++; return ExecResult(true) } },
            object : Observer { override suspend fun observe(step: Step) = Observation("sms:MENUNGGU") },
            object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(false, "status belum diketahui", conclusive = false) },
            object : Approver { override suspend fun approve(step: Step, reason: String) = true })
        val r = o.run(task())
        assertEquals(TaskStatus.NEEDS_USER, r.status); assertEquals(1, calls, "SMS tidak boleh terkirim ganda")
    }
}
