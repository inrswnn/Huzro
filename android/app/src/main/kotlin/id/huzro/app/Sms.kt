package id.huzro.app

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import id.huzro.core.*

/** Automatic SMS replies: rate-limited, disclose the digital assistant, and verified via sentIntent. */
object SmsReplier {
    private var req = 0

    fun maybeAutoReply(ctx: Context, policy: CallPolicy, number: String, known: Boolean): Boolean {
        val app = HuzroApp.instance
        if (number.isEmpty() || !policy.isEligibleForAutoReply(number, known)) return false
        val limiter = AutoReplyLimiter(policy.config.autoReplyOncePerHours)
        limiter.restore(load())
        if (!limiter.tryAcquire(number)) return false
        save(limiter.snapshot())
        return send(ctx, number, policy.autoReplyText())
    }

    fun send(ctx: Context, number: String, text: String): Boolean = sendWithId(ctx, number, text) != null

    /** Returns the ledger actionId (for verification via sentIntent) or null if it failed to start. */
    fun sendWithId(ctx: Context, number: String, text: String): String? {
        val app = HuzroApp.instance
        val actionId = "sms/$number/${System.currentTimeMillis()}"
        app.ledger.record(actionId, StepState.ATTEMPTED, "auto-reply")
        return runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            val parts = sms.divideMessage(text)
            val sent = ArrayList<PendingIntent>(parts.map {
                PendingIntent.getBroadcast(ctx, ++req, Intent(ctx, SmsSentReceiver::class.java).putExtra("actionId", actionId),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            })
            sms.sendMultipartTextMessage(number, null, parts, sent, null)
            actionId
        }.getOrElse {
            app.ledger.record(actionId, StepState.FAILED, "Exception: ${it.message}"); app.saveLedger(); null
        }
    }

    private fun load(): Map<String, Long> =
        HuzroApp.instance.prefs().getStringSet("last_reply", emptySet()).orEmpty().mapNotNull {
            val i = it.lastIndexOf('|'); if (i < 0) null else it.substring(0, i) to (it.substring(i + 1).toLongOrNull() ?: return@mapNotNull null)
        }.toMap()

    private fun save(m: Map<String, Long>) {
        HuzroApp.instance.prefs().edit().putStringSet("last_reply", m.map { "${it.key}|${it.value}" }.toSet()).apply()
    }
}

/** Proof: SMS accepted by the carrier network (RESULT_OK) -> VERIFIED; otherwise FAILED. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("actionId") ?: return
        val app = HuzroApp.instance
        if (resultCode == Activity.RESULT_OK) app.ledger.record(id, StepState.VERIFIED, "SMS accepted by the carrier network")
        else app.ledger.record(id, StepState.FAILED, "SMS sending failed (code $resultCode)")
        app.saveLedger()
    }
}
