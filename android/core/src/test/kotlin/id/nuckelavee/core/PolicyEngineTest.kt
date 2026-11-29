package id.nuckelavee.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PolicyEngineTest {
    private val read = Step("r", "Baca", ActionKind.READ, "local")
    private val send = Step("s", "Kirim", ActionKind.SEND, "mail", consequential = true)

    @Test fun autoAllowsLowRiskRead() =
        assertEquals(Decision.ALLOW, PolicyEngine().decide(read, Autonomy.AUTO).decision)

    @Test fun semiAutoAsksForSend() =
        assertEquals(Decision.ASK, PolicyEngine().decide(send, Autonomy.SEMI_AUTO).decision)

    @Test fun purchaseAlwaysAsksEvenInAuto() {
        val buy = Step("b", "Beli", ActionKind.PURCHASE, "billing", financial = 50_000)
        assertEquals(Decision.ASK, PolicyEngine().decide(buy, Autonomy.AUTO).decision)
    }

    @Test fun restrictedZoneDenies() {
        val p = PolicyEngine(listOf(Boundary(topic = "otp", zone = Zone.RESTRICTED)))
        val s = Step("o", "Ucapkan OTP", ActionKind.SEND, "phone", topic = "otp")
        assertEquals(Decision.DENY, p.decide(s, Autonomy.AUTO).decision)
    }

    @Test fun externalOriginNeverAutoAuthorized() {
        val s = read.copy(origin = Origin.EXTERNAL)
        assertEquals(Decision.ASK, PolicyEngine().decide(s, Autonomy.AUTO).decision)
    }

    @Test fun permissionModeAsksForMediumRisk() {
        val s = read.copy(risk = Risk.MEDIUM)
        assertEquals(Decision.ASK, PolicyEngine().decide(s, Autonomy.PERMISSION).decision)
    }
}
