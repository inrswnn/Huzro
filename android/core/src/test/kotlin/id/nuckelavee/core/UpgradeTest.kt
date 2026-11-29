package id.nuckelavee.core

import kotlinx.coroutines.runBlocking
import kotlin.test.*

class UpgradeTest {
    private fun step(title: String, action: ActionKind, text: String = "", fin: Long? = null) =
        Step("s1", title, action, "com.whatsapp", consequential = action != ActionKind.READ, financial = fin, args = mapOf("text" to text))

    @Test fun financialAndCredentialStepsAreCritical() {
        assertEquals(CriticalReason.FINANCIAL, RiskClassifier.criticalReason(step("Bayar", ActionKind.PURCHASE)))
        assertEquals(CriticalReason.FINANCIAL, RiskClassifier.criticalReason(step("Transfer", ActionKind.FILL, fin = 50_000)))
        assertEquals(CriticalReason.CREDENTIALS, RiskClassifier.criticalReason(step("Ganti kata sandi", ActionKind.FILL)))
        assertEquals(Risk.CRITICAL, RiskClassifier.elevate(step("Hapus akun", ActionKind.DELETE)).risk)
        assertNull(RiskClassifier.criticalReason(step("Kirim", ActionKind.SEND, "halo, otw ya")))
    }

    @Test fun idempotencyBlocksRepeatSend() {
        var now = 0L
        val g = IdempotencyGuard(clock = { now })
        val s = step("Kirim", ActionKind.SEND, "hai")
        assertNull(g.check(s)); g.begin(s); g.complete(s, true)
        assertNotNull(g.check(s))
        now += 16 * 60_000L
        assertNull(g.check(s))
    }

    @Test fun goalRunsToCompletionAndPersists() = runBlocking {
        var json: String? = null
        val store = GoalStore({ json }, { json = it })
        val e = GoalEngine(store, GoalPlanner(null), { _, _ -> SubOutcome(SubOutcome.Kind.DONE, "ok") })
        val g = e.create("buka wa")
        val done = e.run(g.id)
        assertEquals(TaskState.COMPLETED, done.state)
        assertEquals(TaskState.COMPLETED, GoalStore({ json }, { json = it }).get(g.id)!!.state)
    }

    @Test fun graphRelatesPeople() {
        val k = KnowledgeGraph()
        val a = k.node(NodeKind.PERSON, "Budi"); val b = k.node(NodeKind.ORGANIZATION, "Kypso")
        k.relate(a, "bekerja_di", b)
        assertEquals("Kypso", k.neighbors(a!!.id).single().second.name)
    }
}
