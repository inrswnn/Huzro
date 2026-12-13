package id.huzro.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CsAutoReplyTest {
    private val wa = "com.whatsapp.w4b"
    private val apps = setOf(wa)
    private fun send(msg: String?, env: String = wa, action: ActionKind = ActionKind.SEND, extra: Map<String, String> = emptyMap()) =
        Step("s", "Send", action, env, risk = Risk.MEDIUM, consequential = true, origin = Origin.EXTERNAL,
            args = mapOf("op" to "tap_element") + (msg?.let { mapOf("message" to it) } ?: emptyMap()) + extra)

    @Test fun plainReplyAllowedInAutoMode() =
        assertTrue(CsAutoReply.check(send("Halo kak, terima kasih sudah menghubungi kami. Barangnya ready ya 😊"), true, true, apps).allow)

    @Test fun approvalModeAlwaysAsks() =
        assertFalse(CsAutoReply.check(send("Halo kak"), false, true, apps).allow)

    @Test fun onlyAutopilotTasks() =
        assertFalse(CsAutoReply.check(send("Halo kak"), true, false, apps).allow)

    @Test fun onlyAppsSwitchedOn() =
        assertFalse(CsAutoReply.check(send("Halo kak", env = "com.whatsapp"), true, true, apps).allow)

    @Test fun onlySend() =
        assertFalse(CsAutoReply.check(send("Halo kak", action = ActionKind.PURCHASE), true, true, apps).allow)

    @Test fun unknownTextAsks() =
        assertFalse(CsAutoReply.check(send(null), true, true, apps).allow)

    @Test fun moneyLinksNumbersAndCodesAsk() {
        listOf(
            "Harganya Rp150.000 kak", "Silakan transfer ke rekening kami", "Cek di https://contoh.com",
            "Hubungi 0812 3456 7890", "Refund diproses besok", "Kode OTP jangan dibagikan", "pembayaran bisa COD",
            "Ada diskon 10% hari ini", "Order lewat toko.shop ya",
        ).forEach { assertFalse(CsAutoReply.check(send(it), true, true, apps).allow, it) }
    }

    @Test fun toolSendsAsk() =
        assertFalse(CsAutoReply.check(send("Halo kak", extra = mapOf("tool" to "send_whatsapp")), true, true, apps).allow)
}
