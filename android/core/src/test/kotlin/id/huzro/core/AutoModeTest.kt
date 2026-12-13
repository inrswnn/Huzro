package id.huzro.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoModeTest {
    private val wa = "com.whatsapp.w4b"
    private val apps = setOf(wa)
    private fun step(
        action: ActionKind = ActionKind.SEND, msg: String? = null, env: String = wa, origin: Origin = Origin.USER,
        extra: Map<String, String> = emptyMap(), financial: Long? = null,
    ) = Step("s", "Step", action, env, risk = Risk.MEDIUM, consequential = true, origin = origin, financial = financial,
        args = mapOf("op" to "tap_element") + (msg?.let { mapOf("message" to it) } ?: emptyMap()) + extra)

    private fun cs(msg: String?, env: String = wa) = step(msg = msg, env = env, origin = Origin.EXTERNAL)

    @Test fun featureFromSourceAndAction() {
        assertEquals(AutoFeature.CS_REPLIES, AutoMode.feature(step(), "autopilot"))
        assertEquals(AutoFeature.POSTING, AutoMode.feature(step(ActionKind.PUBLISH), "app"))
        assertEquals(AutoFeature.SCHEDULED, AutoMode.feature(step(), "routine"))
        assertEquals(AutoFeature.SCHEDULED, AutoMode.feature(step(), "trigger:pagi"))
        assertEquals(AutoFeature.APP_COMMANDS, AutoMode.feature(step(), "telegram"))
    }

    @Test fun askModeAlwaysAsks() = assertFalse(AutoMode.check(step(msg = "Halo"), AutoFeature.APP_COMMANDS, false).allow)

    @Test fun ownerCommandsAndPostsRunAutomatically() {
        assertTrue(AutoMode.check(step(msg = "Otw ya"), AutoFeature.APP_COMMANDS, true).allow)
        assertTrue(AutoMode.check(step(ActionKind.PUBLISH, msg = "Tas kulit baru, harga Rp450rb"), AutoFeature.POSTING, true).allow)
        assertTrue(AutoMode.check(step(ActionKind.PUBLISH), AutoFeature.POSTING, true).allow) // image with no caption
        assertTrue(AutoMode.check(step(ActionKind.CONFIGURE), AutoFeature.SCHEDULED, true).allow)
    }

    @Test fun moneyDeleteAndCriticalAlwaysAsk() {
        assertFalse(AutoMode.check(step(ActionKind.PURCHASE, financial = 50_000), AutoFeature.APP_COMMANDS, true).allow)
        assertFalse(AutoMode.check(step(financial = 10_000), AutoFeature.APP_COMMANDS, true).allow)
        assertFalse(AutoMode.check(step(ActionKind.DELETE), AutoFeature.APP_COMMANDS, true).allow)
        assertFalse(AutoMode.check(step().copy(risk = Risk.CRITICAL), AutoFeature.APP_COMMANDS, true).allow)
    }

    @Test fun linksNumbersCodesAndTransfersAlwaysAsk() {
        listOf("Cek https://contoh.com", "Order lewat toko.shop", "Nomor saya 0812 3456 7890", "Kode OTP 1234",
            "Silakan transfer ke rekening", "pembayaran via VA").forEach {
            assertFalse(AutoMode.check(step(ActionKind.PUBLISH, msg = it), AutoFeature.POSTING, true).allow, it)
        }
    }

    @Test fun plainCustomerReplyAllowed() =
        assertTrue(AutoMode.check(cs("Halo kak, terima kasih sudah menghubungi kami. Barangnya ready ya 😊"), AutoFeature.CS_REPLIES, true, apps).allow)

    @Test fun customerRepliesAskOnPromisesAppsAndUnknownText() {
        assertFalse(AutoMode.check(cs("Harganya Rp150.000 kak"), AutoFeature.CS_REPLIES, true, apps).allow)
        assertFalse(AutoMode.check(cs("Ada diskon 10% hari ini"), AutoFeature.CS_REPLIES, true, apps).allow)
        assertFalse(AutoMode.check(cs("Refund diproses besok"), AutoFeature.CS_REPLIES, true, apps).allow)
        assertFalse(AutoMode.check(cs("Halo kak", env = "com.whatsapp"), AutoFeature.CS_REPLIES, true, apps).allow)
        assertFalse(AutoMode.check(cs(null), AutoFeature.CS_REPLIES, true, apps).allow)
        assertFalse(AutoMode.check(cs("Halo").copy(args = mapOf("message" to "Halo", "tool" to "send_wa")), AutoFeature.CS_REPLIES, true, apps).allow)
    }

    @Test fun otherExternalTriggersAlwaysAsk() =
        assertFalse(AutoMode.check(step(msg = "Halo", origin = Origin.EXTERNAL), AutoFeature.SCHEDULED, true).allow)
}
