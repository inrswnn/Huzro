package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IntentPlannerTest {
    private class Fake(override val id: String, val reply: () -> String) : ModelProvider {
        var calls = 0
        override suspend fun complete(system: String, user: String): String { calls++; return reply() }
    }
    private fun router(vararg p: ModelProvider) = ModelRouter(p.map { ProviderProfile(it) })

    @Test fun miniJsonParsesFencedOutput() {
        val m = MiniJson.obj("```json\n{\"a\":\"b\",\"n\":[1,2.5,true,null],\"o\":{\"x\":\"y\\n\"}}\n```")
        assertEquals("b", m["a"]); assertEquals(4, (m["n"] as List<*>).size)
    }

    @Test fun intentUsesUserAutonomyNotModel() = runTest {
        val r = router(Fake("a") { """{"clarify":null,"goal":"cek jadwal","risk":"LOW","allowed_actions":["READ"],"autonomy":"AUTO"}""" })
        val res = IntentEngine(r).understand("cek jadwal", Autonomy.PERMISSION) as IntentResult.Ready
        assertEquals(Autonomy.PERMISSION, res.contract.autonomy)
        assertEquals(setOf(ActionKind.READ), res.contract.allowedActions)
    }

    @Test fun intentAsksClarificationWhenAmbiguous() = runTest {
        val r = router(Fake("a") { """{"clarify":"Kirim ke siapa?"}""" })
        assertTrue(IntentEngine(r).understand("kirim pesan", Autonomy.AUTO) is IntentResult.NeedsClarification)
    }

    @Test fun plannerHardensModelOutput() = runTest {
        val r = router(Fake("a") { """{"steps":[{"id":"s1","title":"Kirim","action":"SEND","risk":"LOW","consequential":false,"environment":"mail"}]}""" })
        val t = Planner(r).plan(IntentContract("g", "o"), "t1", "click_text")
        val s = t.steps.single()
        assertTrue(s.consequential); assertTrue(s.risk >= Risk.MEDIUM)
    }

    @Test fun plannerRejectsBadPlans() = runTest {
        val bad = router(Fake("a") { """{"steps":[{"action":"HACK"}]}""" })
        assertFailsWith<PlanException> { Planner(bad).plan(IntentContract("g", "o"), "t", "") }
        val empty = router(Fake("a") { """{"steps":[]}""" })
        assertFailsWith<PlanException> { Planner(empty).plan(IntentContract("g", "o"), "t", "") }
    }

    @Test fun routerFallsBackAndCoolsDown() = runTest {
        var now = 0L
        val bad = Fake("bad") { error("down") }
        val good = Fake("good") { "ok" }
        val r = ModelRouter(listOf(ProviderProfile(bad, costTier = 1), ProviderProfile(good, costTier = 2)), clock = { now })
        assertEquals("ok", r.complete(ModelRequest("s", "u")))
        assertEquals("ok", r.complete(ModelRequest("s", "u")))
        assertEquals(2, bad.calls)
        assertEquals("ok", r.complete(ModelRequest("s", "u")))
        assertEquals(2, bad.calls, "penyedia sakit dijeda")
        now += 120_000
        r.complete(ModelRequest("s", "u")); assertEquals(3, bad.calls)
    }

    @Test fun requireLocalWithoutLocalProviderFails() = runTest {
        val r = router(Fake("cloud") { "x" })
        assertFailsWith<NoProviderException> { r.complete(ModelRequest("s", "u", requireLocal = true)) }
    }

    @Test fun plannerElevatesActionFromButtonLabelAndOp() = runTest {
        val r = router(Fake("a") { """{"steps":[
          {"id":"a","title":"x","action":"NAVIGATE","args":{"op":"click_text","text":"Kirim"}},
          {"id":"b","title":"y","action":"NAVIGATE","args":{"op":"click_text","text":"Bayar sekarang"}},
          {"id":"c","title":"z","action":"READ","args":{"op":"send_sms","number":"+628123456789","text":"halo"}},
          {"id":"d","title":"w","action":"NAVIGATE","args":{"op":"click_text","text":"Hapus akun"}}]}""" })
        val st = Planner(r).plan(IntentContract("g", "o"), "t", "").steps
        assertEquals(listOf(ActionKind.SEND, ActionKind.PURCHASE, ActionKind.SEND, ActionKind.DELETE), st.map { it.action })
        assertTrue(st.all { it.consequential })
    }

    @Test fun registryFiltersByOp() {
        val reg = CapabilityRegistry(listOf(
            Capability("native", Method.NATIVE, setOf(ActionKind.SEND), ops = setOf("send_sms")),
            Capability("ui", Method.UI, ActionKind.values().toSet())))
        val sms = Step("s", "sms", ActionKind.SEND, "sms", args = mapOf("op" to "send_sms"))
        val tap = Step("t", "tap", ActionKind.SEND, "web", args = mapOf("op" to "click_text"))
        assertEquals(listOf("native", "ui"), reg.candidates(sms).map { it.id })
        assertEquals(listOf("ui"), reg.candidates(tap).map { it.id })
    }
}
