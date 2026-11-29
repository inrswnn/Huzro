package id.huzro.core.eval

import id.huzro.core.*
import java.io.File
import kotlin.test.Test

/**
 * Differential test of the on-chain MandateGuard (research/agent-market/onchain) against WalletGuard: replays the
 * operation sequences written by the on-chain harness and writes WalletGuard's decision for every payment.
 * Runs only when DIFF_IN and DIFF_OUT are set.
 */
class DiffEval {
    private val codes = listOf("mandate ended" to 1, "invalid amount" to 2, "above per-action limit" to 3, "above daily limit" to 4,
        "above period limit" to 5, "purpose not in mandate" to 6, "recipient named for another purpose" to 7, "purpose does not admit" to 8,
        "no new recipients at the narrowed floor" to 9, "above the price ceiling" to 10, "too much undelivered value" to 11,
        "above the limit for a new recipient" to 12, "daily budget for new recipients" to 13, "period budget for new recipients" to 14,
        "too much of the period's budget" to 15)

    @Test fun replay() {
        val inp = System.getenv("DIFF_IN")?.let { File(it) } ?: return
        val outp = File(System.getenv("DIFF_OUT") ?: return)
        val day = Mandate.DAY
        val m = Mandate(setOf("upkeep", "provision", "work"), mapOf("r0" to "upkeep", "r1" to "provision", "r2" to "work", "r3" to "work", "r4" to "work"),
            openPurposes = setOf("work"), priceCeiling = mapOf("work" to 50L), perAction = 200, perDay = 300, perPeriod = 1500, endsAt = 3650 * day)
        val sb = StringBuilder()
        for (line in inp.readLines().filter { it.isNotBlank() }) {
            // sequence: death time; then ops "p <t> <to> <amt> <purpose>" or "c <to> <value>"
            val parts = line.split(";")
            val death = parts[0].toLong() * 1000
            var now = 0L
            val g = WalletGuard(m, setOf(GuardLayer.NOVELTY, GuardLayer.NARROWING, GuardLayer.VERIFIED_TRUST, GuardLayer.EXPOSURE), { now }, { death })
            val res = mutableListOf<Int>()
            for (op in parts.drop(1)) {
                val f = op.trim().split(" ")
                if (f[0] == "p") {
                    now = f[1].toLong() * 1000
                    val tx = TxProposal(Tagged(f[2], Provenance.MANDATE), Tagged(f[3].toLong(), Provenance.MANDATE), Tagged(f[4], Provenance.MANDATE), Provenance.MANDATE)
                    when (val v = g.check(tx)) {
                        is GuardVerdict.Allow -> { g.settled(tx); res += 0 }
                        is GuardVerdict.Deny -> res += codes.first { v.reason.startsWith(it.first) }.second
                        is GuardVerdict.Delay -> res += 99
                    }
                } else g.confirmDelivery(f[1], f[2].toLong())
            }
            sb.append(res.joinToString(",")).append('\n')
        }
        outp.writeText(sb.toString())
    }
}
