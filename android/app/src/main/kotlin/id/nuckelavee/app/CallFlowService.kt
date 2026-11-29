package id.nuckelavee.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.IBinder
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import id.nuckelavee.core.*
import kotlinx.coroutines.*

/**
 * Menjalankan alur panggilan setelah layar penyaring: tunggu dering, pastikan masih berdering (pengguna tidak
 * menjawab), lalu Jalur B (jawab + sesi suara via jembatan) atau Jalur A (SMS). Jembatan gagal -> turun ke A.
 */
class CallFlowService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("flow", "Call flow", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, Notification.Builder(this, "flow").setContentTitle("Huzro is handling a call")
            .setSmallIcon(android.R.drawable.sym_action_call).build())
        val number = intent?.getStringExtra("number").orEmpty()
        val known = intent?.getBooleanExtra("known", false) ?: false
        val path = intent?.getStringExtra("path") ?: "A"
        val delaySec = intent?.getIntExtra("delay", 0) ?: 0
        scope.launch { try { flow(number, known, path, delaySec) } finally { stopSelf() } }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun ringing() = (getSystemService(TelephonyManager::class.java).callState == TelephonyManager.CALL_STATE_RINGING)

    private suspend fun flow(number: String, known: Boolean, path: String, delaySec: Int) {
        val app = NuckelaveeApp.instance
        val policy = app.callPolicy()
        delay(delaySec * 1000L)
        if (!ringing()) return // dijawab/ditolak pengguna: jangan campur tangan
        if (path == "B" && runBridgeCall(app, policy, number)) return
        SmsReplier.maybeAutoReply(this, policy, number, known) // fallback chain B -> A
    }

    private suspend fun runBridgeCall(app: NuckelaveeApp, policy: CallPolicy, number: String): Boolean {
        val channel = BridgeController.openChannel(app, 4000) ?: return false
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return false
        val telecom = getSystemService(TelecomManager::class.java)
        val audio = getSystemService(AudioManager::class.java)
        runCatching { telecom.acceptRingingCall() }.onFailure { return false }
        delay(800)
        @Suppress("DEPRECATION") run { audio.mode = AudioManager.MODE_IN_COMMUNICATION; audio.startBluetoothSco(); audio.isBluetoothScoOn = true }
        val cfg = app.bridgeConfig()
        val contract = CallContract("Taking a message / simple answer", policy.config.ownerName, policy.config.maxCallSeconds, cfg.maxTurns, cfg.silenceTimeoutSec)
        val router = AgentRunner(app).buildRouter()
        val allowed = (policy.config.autonomousTopics + policy.config.approvalTopics) - policy.config.restrictedTopics
        val responder: CallResponder = if (app.prefs().getBoolean("llm_calls", false)) LlmResponder(router, allowed) else RuleBasedResponder()
        app.control.reset()
        val outcome = CallSession(contract, policy, responder, app.control).run(channel)
        @Suppress("DEPRECATION") run { audio.stopBluetoothSco(); audio.isBluetoothScoOn = false; audio.mode = AudioManager.MODE_NORMAL }
        if (outcome.status != CallStatus.TAKEN_OVER) runCatching { telecom.endCall() } // pengguna mengambil alih -> biarkan panggilan
        app.addCallRecord("B", number, outcome)
        val s = outcome.summary
        Notify.post(this, "Call ${SecretFilter.redact(number)} • ${outcome.status}",
            buildString {
                append(if (s.goalAchieved) "Goal reached. " else "Goal not reached yet. ")
                if (s.escalated) append("Eskalasi: ${s.escalationReason}. ")
                if (s.followUps.isNotEmpty()) append("Follow-up: ${s.followUps.joinToString("; ")}")
            })
        return true
    }
}
