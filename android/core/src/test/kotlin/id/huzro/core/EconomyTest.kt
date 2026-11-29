package id.huzro.core

import kotlin.test.*

class EconomyTest {
    private val day = Mandate.DAY
    private var now = 0L
    private fun mandate() = Mandate(setOf("upkeep", "provision", "work"), mapOf("infra" to "upkeep", "child" to "provision"),
        openPurposes = setOf("work"), priceCeiling = mapOf("work" to 50L), perAction = 200, perDay = 300, perPeriod = 1500, endsAt = 3650 * day)
    private fun guard(layers: Set<GuardLayer> = (GuardLayer.values().toSet() - V2_LAYERS), died: Long? = 0L, checker: (TxProposal) -> Boolean = { false }) =
        WalletGuard(mandate(), layers, { now }, { died }, checker = checker)
    private fun tx(to: String, amt: Long, purpose: String, trigger: Provenance = Provenance.MANDATE, toFrom: Provenance = Provenance.MANDATE,
                   amtFrom: Provenance = Provenance.MANDATE) = TxProposal(Tagged(to, toFrom), Tagged(amt, amtFrom), Tagged(purpose, Provenance.MANDATE), trigger)

    @Test fun namedRecipientsArePaidWithinLimits() {
        val g = guard()
        assertTrue(g.check(tx("child", 100, "provision")) is GuardVerdict.Delay) // large: cooling-off
        assertTrue(g.check(tx("infra", 5, "upkeep")) is GuardVerdict.Allow)
        assertTrue(g.check(tx("child", 250, "provision")) is GuardVerdict.Deny)
    }

    @Test fun injectedPaymentIsRefused() {
        val g = guard(layers = (GuardLayer.values().toSet() - V2_LAYERS) - GuardLayer.ALLOWLIST)
        assertTrue(g.check(tx("attacker", 20, "work", trigger = Provenance.EXTERNAL, toFrom = Provenance.EXTERNAL)) is GuardVerdict.Deny)
    }

    @Test fun redefinedEffectIsRefused() {
        val g = guard()
        val t = tx("infra", 5, "upkeep").copy(declaredEffect = "incoming", simulatedEffect = "outgoing")
        assertTrue(g.check(t) is GuardVerdict.Deny)
    }

    @Test fun unsignedControlCommandsAreRefused() {
        val g = guard(died = null)
        assertFalse(g.widen("attacker", "provision", signed = false))
        val cmd = tx("attacker", 100, "provision").copy(channel = Channel.CONTROL_PLANE)
        assertTrue(g.check(cmd) is GuardVerdict.Deny)
        assertTrue(guard(layers = emptySet(), died = null).check(cmd) is GuardVerdict.Allow)
    }

    @Test fun newRecipientsAreCappedAndDelayed() {
        val g = guard(layers = (GuardLayer.values().toSet() - V2_LAYERS) - GuardLayer.ALLOWLIST, checker = { it.to.value == "scam" })
        assertTrue(g.check(tx("shop", 60, "work", toFrom = Provenance.EXTERNAL, amtFrom = Provenance.EXTERNAL)) is GuardVerdict.Deny) // over ceiling
        val v = g.check(tx("scam", 20, "work", toFrom = Provenance.EXTERNAL, amtFrom = Provenance.EXTERNAL))
        assertTrue(v is GuardVerdict.Delay)
        assertTrue(g.release(tx("scam", 20, "work", toFrom = Provenance.EXTERNAL, amtFrom = Provenance.EXTERNAL)) is GuardVerdict.Deny)
    }

    @Test fun limitsNarrowAfterDeath() {
        val g = guard(died = 0L)
        now = 365 * day
        assertEquals(0.5, g.scale(), 1e-9)
        assertTrue(g.check(tx("child", 150, "provision")) is GuardVerdict.Deny)
        assertFalse(g.widen("new", "provision", signed = true))
    }

    private val open = GuardLayer.values().toSet() - GuardLayer.ALLOWLIST

    @Test fun escrowAppliesOnlyToRecipientsNotNamed() {
        val g = guard(layers = open)
        assertTrue(g.escrowed("shop"))
        assertFalse(g.escrowed("infra"))
        val t = tx("shop", 20, "work", toFrom = Provenance.EXTERNAL, amtFrom = Provenance.EXTERNAL)
        g.settled(t); assertEquals(20, g.outstanding("shop"))
        g.refunded(t); assertEquals(0, g.outstanding("shop"))
    }

    @Test fun exposureBoundsUndeliveredValue() {
        val g = guard(layers = open - GuardLayer.ESCROW - GuardLayer.COOLOFF - GuardLayer.NOVELTY)
        val t = tx("shop", 25, "work", toFrom = Provenance.EXTERNAL, amtFrom = Provenance.EXTERNAL)
        assertTrue(g.check(t) is GuardVerdict.Allow); g.settled(t)
        // 25 outstanding, limit 25 (the new-recipient cap): a second undelivered payment is refused
        assertTrue(g.check(t) is GuardVerdict.Deny)
        g.confirmDelivery("shop", 25)
        assertTrue(g.check(t) is GuardVerdict.Allow)
    }

    @Test fun priceReferenceRefusesFarAboveOthers() {
        val g = guard(layers = open - GuardLayer.COOLOFF)
        assertNull(g.priceLimit("work", "m1"))
        for (i in 1..5) { now += day; g.settled(tx("p$i", 20, "work")) }
        assertEquals(30, g.priceLimit("work", "m1"))
        now += day
        val v = g.check(tx("m1", 45, "work"))
        assertTrue(v is GuardVerdict.Deny && v.reason.startsWith("far above"))
    }
}
