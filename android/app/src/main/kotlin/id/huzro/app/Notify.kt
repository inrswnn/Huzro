package id.huzro.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Notification channel + approval notifications with Approve/Decline buttons. */
object Notify {
    const val CH_SERVICE = "nuck_service"
    const val CH_ALERT = "nuck_alert"
    const val ID_SERVICE = 7
    private const val ID_APPROVAL = 8
    private const val ID_INFO = 9
    private const val ID_QUESTION = 10
    const val KEY_ANSWER = "nuck_answer"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_SERVICE, "Huzro running", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Approvals & alerts", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel("nuck", "Overlay", NotificationManager.IMPORTANCE_LOW))
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
    )

    fun service(ctx: Context, text: String): Notification = Notification.Builder(ctx, CH_SERVICE)
        .setSmallIcon(android.R.drawable.ic_menu_manage)
        .setContentTitle("Huzro active")
        .setContentText(text)
        .setOngoing(true)
        .setContentIntent(openApp(ctx))
        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        .build()

    fun updateService(ctx: Context, text: String) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_SERVICE, service(ctx, text)) }
    }

    fun approval(ctx: Context, p: ApprovalCenter.Pending) {
        fun action(ok: Boolean) = PendingIntent.getBroadcast(
            ctx, if (ok) 1 else 2,
            Intent(ctx, ApprovalReceiver::class.java).putExtra("id", p.id).putExtra("ok", ok),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val autoLine = "\n" + p.timeoutLine()
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Huzro needs approval")
            .setContentText(p.title)
            .setStyle(Notification.BigTextStyle().bigText(p.detail.text() + autoLine))
            .addAction(Notification.Action.Builder(null, "Approve", action(true)).build())
            .addAction(Notification.Action.Builder(null, "Reject", action(false)).build())
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_APPROVAL, n) }
    }

    /** Agent questions: answer straight from the notification (reply field), without opening the app. */
    fun question(ctx: Context, q: UserAsk.Question) {
        val pi = PendingIntent.getBroadcast(ctx, 20, Intent(ctx, AnswerReceiver::class.java).putExtra("id", q.id),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val input = RemoteInput.Builder(KEY_ANSWER).setLabel("Type an answer…").build()
        val answer = Notification.Action.Builder(null, "Answer", pi).addRemoteInput(input).setAllowGeneratedReplies(false).build()
        fun quick(text: String, rc: Int) = Notification.Action.Builder(null, text, PendingIntent.getBroadcast(ctx, rc,
            Intent(ctx, AnswerReceiver::class.java).putExtra("id", q.id).putExtra("quick", text), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Huzro is asking")
            .setContentText(q.text)
            .setStyle(Notification.BigTextStyle().bigText(q.text))
            .addAction(answer).addAction(quick("Ya", 21)).addAction(quick("No", 22))
            .setContentIntent(openApp(ctx)).setOnlyAlertOnce(true)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_QUESTION, n) }
    }

    fun cancelQuestion(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(ID_QUESTION) }
    }

    fun cancelApproval(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(ID_APPROVAL) }
    }

    /** Call summary (used by the call flow). */
    fun post(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("calls", "Call summary", NotificationManager.IMPORTANCE_DEFAULT))
        runCatching {
            nm.notify((System.currentTimeMillis() % 100000).toInt(), Notification.Builder(ctx, "calls").setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text)).setSmallIcon(android.R.drawable.sym_action_call).build())
        }
    }

    fun info(ctx: Context, title: String, text: String) {
        val n = Notification.Builder(ctx, CH_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx)).setAutoCancel(true).build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID_INFO, n) }
    }
}

class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val text = intent.getStringExtra("quick") ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notify.KEY_ANSWER)?.toString()
        if (text.isNullOrBlank()) return
        if (UserAsk.pending.value?.id == id) UserAsk.answer(text.trim())
        Notify.cancelQuestion(context)
    }
}

class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ApprovalCenter.resolveById(intent.getStringExtra("id") ?: return, intent.getBooleanExtra("ok", false))
    }
}
