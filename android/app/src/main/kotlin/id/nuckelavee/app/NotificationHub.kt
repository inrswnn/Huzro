package id.nuckelavee.app

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

/** Satu notifikasi yang bisa dibaca/dibalas oleh agen (diadaptasi dari CellClaw & Mika). */
data class NotifItem(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val at: Long,
    val canReply: Boolean,
    val actions: List<String>,
)

/**
 * NotificationListenerService: membaca notifikasi aktif, membalas langsung lewat RemoteInput
 * (tanpa membuka aplikasi), menekan aksi notifikasi, membuka, dan menutup notifikasi.
 * Aplikasi bank & paket terlarang tidak pernah dibaca (PrivacyGuard / blocked_packages).
 */
class NuckelaveeNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() { instance = this; refresh() }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        put(sbn)
        items[sbn.key]?.let { runCatching { Engines.onNotification(it.pkg, it.app, it.key, it.title, it.text) } }
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { items.remove(sbn.key); raw.remove(sbn.key) }

    private fun refresh() = runCatching { activeNotifications?.forEach { put(it) } }

    private fun put(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val appLabel = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }
            .getOrDefault(sbn.packageName)
        if (blocked(sbn.packageName, appLabel)) return
        val ex = n.extras ?: Bundle()
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        items[sbn.key] = NotifItem(
            key = sbn.key, pkg = sbn.packageName, app = appLabel, title = title.take(200),
            text = (id.nuckelavee.core.PrivacyGuard.scrub(body) ?: "[hidden: contains a code/secret]").take(1000),
            at = sbn.postTime,
            canReply = replyAction(n) != null,
            actions = n.actions?.mapNotNull { it.title?.toString() }.orEmpty(),
        )
        raw[sbn.key] = sbn
        while (items.size > 150) items.keys.minByOrNull { items[it]?.at ?: 0 }?.let { items.remove(it); raw.remove(it) }
    }

    private fun blocked(pkg: String, label: String): Boolean {
        if (id.nuckelavee.core.PrivacyGuard.isBankApp(pkg, label)) return true
        val app = applicationContext as? NuckelaveeApp ?: return false
        return pkg in app.blockedPackages()
    }

    companion object {
        @Volatile var instance: NuckelaveeNotificationListener? = null
        private val items = ConcurrentHashMap<String, NotifItem>()
        private val raw = ConcurrentHashMap<String, StatusBarNotification>()

        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
            return flat.contains(ComponentName(ctx, NuckelaveeNotificationListener::class.java).flattenToString())
        }

        fun settingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun list(limit: Int = 30, pkgFilter: String? = null): List<NotifItem> =
            items.values.filter { pkgFilter.isNullOrBlank() || it.pkg.contains(pkgFilter, true) || it.app.contains(pkgFilter, true) }
                .sortedByDescending { it.at }.take(limit)

        private fun replyAction(n: Notification): Notification.Action? =
            n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }

        /** Balas langsung lewat notifikasi (seperti tombol "Balas" di notifikasi WhatsApp). */
        fun reply(ctx: Context, key: String, text: String): String {
            val sbn = raw[key] ?: return "Notification not found (it may be gone)"
            val action = replyAction(sbn.notification) ?: return "This notification has no reply button"
            val inputs = action.remoteInputs ?: return "No reply field"
            val intent = Intent()
            val bundle = Bundle()
            inputs.forEach { bundle.putCharSequence(it.resultKey, text) }
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            return try { action.actionIntent.send(ctx, 0, intent); "Reply sent via the notification" }
            catch (e: PendingIntent.CanceledException) { "Failed: notification expired" }
        }

        fun tapAction(ctx: Context, key: String, title: String): String {
            val sbn = raw[key] ?: return "Notification not found"
            val a = sbn.notification.actions?.firstOrNull { it.title?.toString().equals(title, true) } ?: return "Action '$title' not found"
            return runCatching { a.actionIntent.send(ctx, 0, Intent()); "Action '$title' pressed" }.getOrElse { "Failed: ${it.message}" }
        }

        fun open(key: String): String {
            val sbn = raw[key] ?: return "Notification not found"
            val pi = sbn.notification.contentIntent ?: return "Notification can't be opened"
            return runCatching { pi.send(); "Opened" }.getOrElse { "Failed: ${it.message}" }
        }

        fun dismiss(key: String): String {
            val svc = instance ?: return "Notification access not enabled"
            svc.cancelNotification(key); items.remove(key); raw.remove(key)
            return "Closed"
        }
    }
}
