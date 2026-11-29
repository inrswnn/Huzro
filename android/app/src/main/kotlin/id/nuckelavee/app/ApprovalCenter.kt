package id.nuckelavee.app

import id.nuckelavee.core.ActionKind
import id.nuckelavee.core.ApprovalPreview
import id.nuckelavee.core.RiskClassifier
import id.nuckelavee.core.ApprovalOutcome
import id.nuckelavee.core.Approver
import id.nuckelavee.core.AutoDecision
import id.nuckelavee.core.EventKind
import id.nuckelavee.core.EventSource
import id.nuckelavee.core.Step
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Tempat lain yang ikut menampilkan permintaan izin (Telegram, dashboard VPS). */
interface ApprovalSink {
    fun onPending(p: ApprovalCenter.Pending)
    fun onClosed(p: ApprovalCenter.Pending, result: String)
}

/**
 * Persetujuan bisa dijawab dari app, overlay, notifikasi, Telegram, atau dashboard VPS.
 * Setiap jawaban dipelajari (approval rate per jenis aksi). Bila 2 menit tidak dijawab:
 * rate tinggi + semua pengaman lolos -> otomatis setuju; selain itu -> ditolak (aman).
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
        /** Perkiraan keputusan otomatis bila tidak dijawab. */
        val preview: AutoDecision?,
        /** Pratinjau lengkap: APA / KENAPA / DATA / AKIBAT / RISIKO. */
        val detail: ApprovalPreview = RiskClassifier.preview(step, reason),
    ) {
        /** Apa yang terjadi bila tidak dijawab (aksi kritis & uang tidak pernah disetujui otomatis). */
        fun timeoutLine(): String = if (preview?.approve == true) "No answer in 2 minutes: auto-approved (${preview.reason})"
            else "No answer in 2 minutes: REJECTED" + (preview?.reason?.let { " ($it)" } ?: "")
    }

    @Volatile private var lastAuto = false
    override fun lastWasAuto(): Boolean = lastAuto

    val pending = MutableStateFlow<Pending?>(null)
    val sinks = CopyOnWriteArrayList<ApprovalSink>()

    override suspend fun approve(step: Step, reason: String): Boolean {
        val app = NuckelaveeApp.instance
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

    /** Bila "Wajib sidik jari untuk aksi uang" aktif: aksi uang hanya bisa disetujui dari app setelah verifikasi biometrik/PIN. */
    fun needsBiometric(step: Step): Boolean =
        NuckelaveeApp.instance.prefs().getBoolean("bio_money", false) && (step.action == ActionKind.PURCHASE || (step.financial ?: 0L) > 0L)

    private fun refuseUnverified(p: Pending) {
        AppLog.w("Money-action approval without fingerprint rejected: ${p.title}")
        Notify.info(NuckelaveeApp.instance, "Fingerprint / PIN required", "Open Huzro to approve: ${p.title}")
    }

    /** verified=true hanya dari dialog app setelah BiometricPrompt berhasil. */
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

/** Agen bertanya ke pemilik (klarifikasi, OTP yang harus diketik pemilik, info yang kurang). */
object UserAsk {
    class Question(val id: String, val text: String, val answer: CompletableDeferred<String?>)

    val pending = MutableStateFlow<Question?>(null)
    val listeners = CopyOnWriteArrayList<(Question) -> Unit>()

    suspend fun ask(text: String, timeoutMs: Long = 15 * 60_000L): String? {
        val q = Question(UUID.randomUUID().toString().take(8), text, CompletableDeferred())
        pending.value = q
        AppLog.w("Question: $text")
        val app = NuckelaveeApp.instance
        Notify.question(app, q)
        if (android.provider.Settings.canDrawOverlays(app) && !OverlayService.running) runCatching { OverlayService.start(app) }
        listeners.forEach { runCatching { it(q) } }
        return try { withTimeoutOrNull(timeoutMs) { q.answer.await() } } finally { pending.value = null; Notify.cancelQuestion(app) }
    }

    fun answer(text: String): Boolean = pending.value?.answer?.complete(text) ?: false
}
