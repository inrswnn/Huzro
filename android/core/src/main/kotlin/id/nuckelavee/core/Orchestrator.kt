package id.nuckelavee.core

import kotlinx.coroutines.delay

/**
 * NUCKELAVEE Core: Authorize -> Act -> Observe -> Verify -> Learn/Replan/Stop (bagian 43).
 * Tidak pernah menyatakan sukses hanya karena aksi dicoba.
 */
class Orchestrator(
    private val policy: PolicyEngine,
    private val registry: CapabilityRegistry,
    private val ledger: EvidenceLedger,
    private val executor: Executor,
    private val observer: Observer,
    private val verifier: Verifier,
    private val approver: Approver,
    val control: RunControl = RunControl(),
    private val interruptions: InterruptionBus? = null,
    private val governor: ResourceGovernor? = null,
    private val checkpoints: CheckpointStore? = null,
    private val waitMs: Long = 1000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onProgress: (index: Int, total: Int, title: String) -> Unit = { _, _, _ -> },
    /** Activity timeline / audit (bagian 17). */
    private val audit: AuditLog? = null,
    /** Kunci idempotensi lintas tugas & restart (bagian 18). */
    private val idempotency: IdempotencyGuard? = null,
    /** Goal yang sedang dijalankan (untuk audit). */
    private val goalId: () -> String = { "" },
    /** Dipanggil setelah aksi berefek nyata dicoba — goal menandai subtugas "mungkin sudah berefek". */
    private val onEffect: (Step) -> Unit = {},
) {
    private fun significant(s: Step) = s.action != ActionKind.READ && s.action != ActionKind.VERIFY
    private fun auditRec(task: TaskContract, step: Step, reason: String, result: String, ap: ApprovalStatus, ok: Boolean?) {
        if (audit != null && (significant(step) || ap != ApprovalStatus.NOT_NEEDED))
            audit.record(task.id, goalId(), step.title, reason, result, ap, step.risk, step.environment, ok)
    }
    /** Menangani interupsi; mengembalikan hasil akhir bila tugas harus berhenti/replan. */
    private suspend fun handleInterruptions(task: TaskContract, step: Step, index: Int): Pair<TaskStatus, String>? {
        val bus = interruptions ?: return null
        for (i in bus.drain()) {
            val r = InterruptionClassifier.classify(i, step)
            ledger.record("${task.id}/_events", StepState.OBSERVED, "${i.type}:${i.detail} -> $r")
            when (r) {
                InterruptionResponse.IGNORE -> Unit
                InterruptionResponse.WAIT -> delay(waitMs)
                InterruptionResponse.PAUSE -> {
                    control.pause()
                    checkpoints?.save(Checkpoint(task.id, index, clock(), "${i.type}"))
                    while (control.paused && !control.stopRequested && !control.takeoverRequested) delay(100)
                    if (control.stopRequested) return TaskStatus.STOPPED to "Stopped by the user"
                    // Setelah pengguna selesai: amati ulang realitas, jangan lanjut membabi buta.
                    ledger.record("${task.id}/_events", StepState.OBSERVED, "resume: ${observer.observe(step).snapshot.take(200)}")
                }
                InterruptionResponse.REPLAN -> return TaskStatus.NEEDS_REPLAN to "Environment changed (${i.type}); a new plan is needed"
                InterruptionResponse.STOP -> return TaskStatus.STOPPED to "Stopped because of ${i.type}"
            }
        }
        return null
    }

    suspend fun run(task: TaskContract): TaskResult {
        val verified = mutableListOf<String>()
        val usage = ResourceUsage(clock())

        fun result(s: TaskStatus, msg: String) = TaskResult(s, task.id, verified.toList(), msg)

        for ((index, step) in task.steps.withIndex()) {
            val actionId = "${task.id}/${step.id}"
            // Pemulihan: langkah yang sudah COMPLETED di ledger tidak diulang.
            if (ledger.stateOf(actionId) == StepState.COMPLETED) { verified += step.id; continue }

            if (control.stopRequested) return result(TaskStatus.STOPPED, "Stopped by the user")
            while (control.paused && !control.stopRequested) delay(100)
            if (control.stopRequested) return result(TaskStatus.STOPPED, "Stopped by the user")
            onProgress(index, task.steps.size, step.title)
            handleInterruptions(task, step, index)?.let { return result(it.first, it.second) }

            ledger.record(actionId, StepState.PLANNED)

            val intent = task.intent
            if (step.action in intent.restrictedActions ||
                (intent.allowedActions.isNotEmpty() && step.action !in intent.allowedActions)
            ) {
                ledger.record(actionId, StepState.FAILED, "Outside the contract scope")
                return result(TaskStatus.BLOCKED, "Step '${step.title}' is outside the contract scope")
            }

            // Anti-dobel lintas tugas/restart: aksi berefek yang sama baru saja berhasil → tanya dulu.
            idempotency?.check(step)?.let { dup ->
                if (!approver.approve(step, "Possible DUPLICATE: $dup. Run it again anyway?")) {
                    ledger.record(actionId, StepState.COMPLETED, "Skipped: duplicate")
                    auditRec(task, step, "Duplicate prevented: $dup", "Not repeated", ApprovalStatus.USER_DENIED, null)
                    verified += step.id
                    return result(TaskStatus.COMPLETED, "Skipped — the same action was already done before, not repeated")
                }
            }
            val pr = policy.decide(step, intent.autonomy)
            var approval = ApprovalStatus.NOT_NEEDED
            when (pr.decision) {
                Decision.DENY -> {
                    ledger.record(actionId, StepState.FAILED, pr.reason)
                    auditRec(task, step, pr.reason, "Forbidden", ApprovalStatus.POLICY_DENIED, false)
                    return result(TaskStatus.BLOCKED, pr.reason)
                }
                Decision.ASK -> if (!approver.approve(step, pr.reason)) {
                    ledger.record(actionId, StepState.FAILED, "Rejected by user")
                    auditRec(task, step, pr.reason, "Rejected", ApprovalStatus.USER_DENIED, false)
                    return result(TaskStatus.DENIED_BY_USER, "User rejected: ${step.title}")
                } else approval = if (approver.lastWasAuto()) ApprovalStatus.AUTO_APPROVED else ApprovalStatus.USER_APPROVED
                Decision.ALLOW -> Unit
            }
            ledger.record(actionId, StepState.AUTHORIZED, pr.reason)

            val caps = registry.candidates(step)
            if (caps.isEmpty()) {
                ledger.record(actionId, StepState.FAILED, "No capability")
                return result(TaskStatus.BLOCKED, "No capability for '${step.title}'")
            }
            var capIdx = 0
            var attempts = 0
            var lastSnapshot: String? = null
            var done = false
            while (!done) {
                if (control.stopRequested) return result(TaskStatus.STOPPED, "Stopped by the user")

                // Perlindungan duplikasi: jangan ulangi aksi yang mungkin sudah berhasil.
                if (ledger.mayHaveSucceeded(actionId)) {
                    val obs = observer.observe(step)
                    val v = verifier.verify(step, obs)
                    ledger.record(actionId, StepState.OBSERVED, obs.snapshot)
                    if (v.matched) { ledger.record(actionId, StepState.VERIFIED, v.evidence); done = true; break }
                    if (!v.conclusive && step.consequential) {
                        ledger.record(actionId, StepState.UNKNOWN, v.evidence)
                        return result(TaskStatus.NEEDS_USER, "Can't confirm '${step.title}'; not retried automatically")
                    }
                    ledger.record(actionId, StepState.FAILED, "Verified as not happened: ${v.evidence}")
                }

                if (attempts >= task.maxAttemptsPerStep) return result(TaskStatus.FAILED, "Attempt limit reached: ${step.title}")
                usage.executions++
                if (usage.executions > task.budgetExecutions) return result(TaskStatus.BUDGET_EXCEEDED, "Anggaran eksekusi habis")
                governor?.let { g ->
                    val (verdict, why) = g.check(usage)
                    when (verdict) {
                        BudgetVerdict.STOP -> return result(TaskStatus.BUDGET_EXCEEDED, why)
                        BudgetVerdict.ASK -> {
                            val ok = approver.approve(step.copy(title = "Continue the task", consequential = false), why)
                            if (!ok) return result(TaskStatus.STOPPED, "Stopped: $why")
                        }
                        BudgetVerdict.DEGRADE -> ledger.record("${task.id}/_events", StepState.OBSERVED, "degrade: $why")
                        BudgetVerdict.OK -> Unit
                    }
                }
                attempts++

                val cap = caps[capIdx]
                ledger.record(actionId, StepState.ATTEMPTED, "via ${cap.id}")
                idempotency?.begin(step)
                val res = try {
                    executor.execute(step, cap.method)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    ledger.record(actionId, StepState.UNKNOWN, "Exception: ${e.message}")
                    continue // loop berikutnya memverifikasi realitas lebih dulu
                }
                if (step.consequential) onEffect(step)
                if (!res.attempted) {
                    idempotency?.complete(step, false)
                    // Pasti belum ada efek: aman turun ke metode berikutnya (degradasi anggun).
                    ledger.record(actionId, StepState.FAILED, "Not attempted via ${cap.id}: ${res.detail.orEmpty()}")
                    if (capIdx + 1 < caps.size) capIdx++ else return result(TaskStatus.FAILED, "No method can run '${step.title}'")
                    continue
                }

                val obs = observer.observe(step)
                ledger.record(actionId, StepState.OBSERVED, obs.snapshot)
                val v = verifier.verify(step, obs)
                if (v.matched) {
                    ledger.record(actionId, StepState.VERIFIED, v.evidence)
                    idempotency?.complete(step, true)
                    auditRec(task, step, pr.reason, v.evidence, approval, true)
                    done = true
                } else {
                    // Bukti tidak konklusif pada aksi berefek nyata (mis. SMS): JANGAN diulang; serahkan ke pengguna.
                    if (!v.conclusive && step.consequential) {
                        idempotency?.complete(step, null)
                        auditRec(task, step, pr.reason, "Uncertain result: ${v.evidence}", approval, null)
                        ledger.record(actionId, StepState.UNKNOWN, v.evidence)
                        return result(TaskStatus.NEEDS_USER, "Can't confirm '${step.title}'; not retried automatically")
                    }
                    ledger.record(actionId, StepState.FAILED, v.evidence)
                    idempotency?.complete(step, false)
                    auditRec(task, step, pr.reason, "Failed: ${v.evidence}", approval, false)
                    if (obs.snapshot == lastSnapshot) {
                        return result(TaskStatus.DEADLOCK, "Environment didn't change after repeated actions: ${step.title}")
                    }
                    lastSnapshot = obs.snapshot
                }
            }
            ledger.record(actionId, StepState.COMPLETED)
            verified += step.id
        }
        return result(TaskStatus.COMPLETED, "All steps verified")
    }
}
