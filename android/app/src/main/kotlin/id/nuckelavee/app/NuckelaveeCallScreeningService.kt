package id.nuckelavee.app

import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallScreeningService
import id.nuckelavee.core.*

/**
 * Penyaring panggilan masuk. Jalur A: SMS balasan. Jalur B: suara dua arah via jembatan (bila online).
 * Situasi (tidur/rapat/fokus) hanya mengetatkan, tidak pernah melonggarkan.
 */
class NuckelaveeCallScreeningService : CallScreeningService() {

    override fun onScreenCall(details: Call.Details) {
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) return
        val app = NuckelaveeApp.instance
        app.bus.post(Interruption(InterruptionType.INCOMING_CALL, "incoming call"))
        val policy = app.callPolicy()
        val number = details.handle?.schemeSpecificPart.orEmpty()
        runCatching { Engines.onCall(number) }
        val known = number.isNotEmpty() && isContact(number)
        val prefs = app.prefs()
        val vip = prefs.getString("vip_numbers", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val blocked = prefs.getString("blocked_numbers", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val verifiedFail = android.os.Build.VERSION.SDK_INT >= 30 &&
            details.callerNumberVerificationStatus == android.telecom.Connection.VERIFICATION_STATUS_FAILED

        val cls = when {
            number in blocked -> CallerClass.BLOCKED
            verifiedFail -> CallerClass.SUSPECTED_SPAM
            number in vip -> CallerClass.VIP
            known -> CallerClass.CONTACT
            else -> CallerClass.UNKNOWN
        }
        val action = policy.actionFor(cls, app.situation)

        val b = CallResponse.Builder()
        when (action) {
            CallAction.REJECT -> b.setDisallowCall(true).setRejectCall(true).setSkipNotification(true)
            CallAction.SILENT_THEN_PATH -> b.setSilenceCall(true)
            CallAction.RING, CallAction.RING_THEN_PATH -> Unit
        }
        respondToCall(details, b.build())

        if (action == CallAction.SILENT_THEN_PATH || action == CallAction.RING_THEN_PATH) {
            val path = BridgeController.selector.choose(app.situation)
            val delaySec = if (action == CallAction.RING_THEN_PATH) policy.config.ringSeconds else 2
            if (path == CallPath.A && action == CallAction.SILENT_THEN_PATH) {
                SmsReplier.maybeAutoReply(this, policy, number, known)
            } else {
                runCatching {
                    startForegroundService(Intent(this, CallFlowService::class.java)
                        .putExtra("number", number).putExtra("known", known).putExtra("path", path.name).putExtra("delay", delaySec))
                }
            }
        }
    }

    private fun isContact(number: String): Boolean = runCatching {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)?.use { it.count > 0 } ?: false
    }.getOrDefault(false)
}
