package id.huzro.app

import id.huzro.core.ActionKind
import id.huzro.core.ApprovalPreview
import id.huzro.core.RiskClassifier
import id.huzro.core.ApprovalOutcome
import id.huzro.core.Approver
import id.huzro.core.AutoDecision
import id.huzro.core.EventKind
import id.huzro.core.EventSource
import id.huzro.core.Step
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Other places that also show permission requests (Telegram, VPS dashboard). */
interface ApprovalSink {
    fun onPending(p: ApprovalCenter.Pending)
    fun onClosed(p: ApprovalCenter.Pending, result: String)
}

/**
 * Approvals can be answered from the app, the overlay, a notification, Telegram or the VPS dashboard.
 * Every answer is learned (approval rate per action kind). If unanswered for 2 minutes:
 * high rate + all safeguards passed -> approved automatically; otherwise -> declined (safe).
 */
object ApprovalCenter : Approver {
    const val TIMEOUT_MS = 120_000L

    class Pending(
        val id: String,
        val step: Step,
        val title: String,
        val reason: String,
        val createdAt: Long,
        val deferred: CompletableDeferred<Boolean>,
        /** Estimated automatic decision if unanswered. */
        val preview: AutoDecision?,
        /** Full preview: WHAT / WHY / DATA / EFFECT / RISK. */
        val detail: ApprovalPreview = RiskClassifier.preview(step, reason),
    ) {
        /** What happens if unanswered (critical and money actions are never approved automatically). */
        fun timeoutLine(): String = if (preview?.approve == true) "No answer in 2 minutes: auto-approved (${preview.reason})"
            else "No answer in 2 minutes: REJECTED" + (preview?.reason?.let { " ($it)" } ?: "")
    }

    @Volatile private var lastAuto = false
    override fun lastWasAuto(): Boolean = lastAuto

    val pending = MutableStateFlow<Pending?>(null)
    val sinks = CopyOnWriteArrayList<ApprovalSink>()

    override suspend fun approve(step: Step, reason: String): Boolean {
        val app = HuzroApp.instance
        // The owner's "automatic (no asking)" choice, per feature. Money, deleting, critical actions and risky text still ask (AutoMode).
        val source = TaskQueue.current.value?.source
        val feature = id.huzro.core.AutoMode.feature(step, source)
        val autoOn = AutoSettings.isAuto(app, feature) && (feature != id.huzro.core.AutoFeature.CS_REPLIES || Autopilot.enabled(app))
        val auto = runCatching { id.huzro.core.AutoMode.check(step, feature, autoOn, Autopilot.apps(app)) }.getOrNull()
        if (auto?.allow == true) {
            lastAuto = true
            AppLog.i("Done without asking (automatic mode, ${feature.name.lowercase()}): ${step.title}")
            TwinRecorder.log(EventKind.APPROVAL, EventSource.SYSTEM, step.environment, step.title, "automatic mode",
                mapOf("action" to step.action.name, "ctx" to step.args["ctx"].orEmpty(), "feature" to feature.name))
            return true
        }
        if (autoOn && auto != null) AppLog.i("Automatic mode asks you this time: ${auto.reason}")
        val preview = runCatching { app.approvals.decideOnTimeout(step, app.autoApproveSettings()) }.getOrNull()
        val p = Pending(UUID.randomUUID().toString().take(8), step, step.title, reason, System.currentTimeMillis(), CompletableDeferred(), preview)
        pending.value = p
        AppLog.w("Needs permission: ${step.title} ($reason)")
        Notify.approval(app, p)
        sinks.forEach { runCatching { it.onPending(p) } }

        var result = "rejected"
        lastAuto = false
        try {
            val answer = withTimeoutOrNull(TIMEOUT_MS) { p.deferred.await() }
            if (answer != null) {
                app.approvals.record(step, if (answer) ApprovalOutcome.APPROVED else ApprovalOutcome.DENIED)
                result = if (answer) "approved" else "rejected"
                return answer
            }
            val d = app.approvals.decideOnTimeout(step, app.autoApproveSettings())
            if (d.approve && needsBiometric(step)) {
                app.approvals.record(step, ApprovalOutcome.TIMEOUT_DENIED)
                result = "no answer → rejected (money actions require fingerprint)"
                return false
            }
            return if (d.approve) {
                app.approvals.record(step, ApprovalOutcome.AUTO_APPROVED)
                lastAuto = true
                result = "auto-approve (${d.reason})"
                AppLog.i("Auto-approve: ${step.title} — ${d.reason}")
                true
            } else {
                app.approvals.record(step, ApprovalOutcome.TIMEOUT_DENIED)
                result = "no answer → rejected (${d.reason})"
                AppLog.w("No answer, rejected: ${step.title} — ${d.reason}")
                false
            }
        } finally {
            app.saveApprovals()
            pending.value = null
            Notify.cancelApproval(app)
            TwinRecorder.log(EventKind.APPROVAL, EventSource.SYSTEM, step.environment, step.title, result,
                mapOf("action" to step.action.name, "ctx" to step.args["ctx"].orEmpty()))
            sinks.forEach { runCatching { it.onClosed(p, result) } }
        }
    }

    /** When "Require fingerprint for money actions" is on: money actions can only be approved from the app after biometric/PIN verification. */
    fun needsBiometric(step: Step): Boolean =
        HuzroApp.instance.prefs().getBoolean("bio_money", false) && (step.action == ActionKind.PURCHASE || (step.financial ?: 0L) > 0L)

    private fun refuseUnverified(p: Pending) {
        AppLog.w("Money-action approval without fingerprint rejected: ${p.title}")
        Notify.info(HuzroApp.instance, "Fingerprint / PIN required", "Open Huzro to approve: ${p.title}")
    }

    /** verified=true only from the app dialog after BiometricPrompt succeeds. */
    fun resolve(ok: Boolean, verified: Boolean = false) {
        val p = pending.value ?: return
        if (ok && !verified && needsBiometric(p.step)) { refuseUnverified(p); return }
        p.deferred.complete(ok)
    }

    fun resolveById(id: String, ok: Boolean, verified: Boolean = false): Boolean {
        val p = pending.value ?: return false
        if (p.id != id) return false
        if (ok && !verified && needsBiometric(p.step)) { refuseUnverified(p); return false }
        return p.deferred.complete(ok)
    }
}

/** The agent asks the owner (clarification, an OTP the owner must type, missing information). */
object UserAsk {
    class Question(val id: String, val text: String, val answer: CompletableDeferred<String?>)

    val pending = MutableStateFlow<Question?>(null)
    val listeners = CopyOnWriteArrayList<(Question) -> Unit>()

    suspend fun ask(text: String, timeoutMs: Long = 15 * 60_000L): String? {
        val q = Question(UUID.randomUUID().toString().take(8), text, CompletableDeferred())
        pending.value = q
        AppLog.w("Question: $text")
        val app = HuzroApp.instance
        Notify.question(app, q)
        if (android.provider.Settings.canDrawOverlays(app) && !OverlayService.running) runCatching { OverlayService.start(app) }
        listeners.forEach { runCatching { it(q) } }
        return try { withTimeoutOrNull(timeoutMs) { q.answer.await() } } finally { pending.value = null; Notify.cancelQuestion(app) }
    }

    fun answer(text: String): Boolean = pending.value?.answer?.complete(text) ?: false
}
