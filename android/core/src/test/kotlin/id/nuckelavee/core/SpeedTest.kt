package id.nuckelavee.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class SpeedTest {
    private class P(override val id: String, val ms: Long, val fail: Boolean = false) : ModelProvider {
        var calls = 0
        override suspend fun complete(system: String, user: String): String { calls++; delay(ms); if (fail) error("down"); return id }
    }

    @Test fun dedicatedRoleWins() = runBlocking {
        val screen = P("layar", 1); val plan = P("rencana", 1)
        val r = ModelRouter(listOf(ProviderProfile(plan, quality = 5, roles = setOf(ModelTask.REASONING)), ProviderProfile(screen, roles = setOf(ModelTask.FAST))))
        assertEquals("layar", r.complete(ModelRequest("s", "u", task = ModelTask.FAST)))
        assertEquals("rencana", r.complete(ModelRequest("s", "u", task = ModelTask.REASONING)))
    }

    @Test fun hedgedRaceReturnsFastest() = runBlocking {
        val slow = P("lambat", 800); val fast = P("cepat", 20)
        val r = ModelRouter(listOf(ProviderProfile(slow, roles = setOf(ModelTask.FAST)), ProviderProfile(fast, roles = setOf(ModelTask.FAST))), hedge = 2)
        val t0 = System.currentTimeMillis()
        assertEquals("cepat", r.complete(ModelRequest("s", "u", task = ModelTask.FAST)))
        assertTrue(System.currentTimeMillis() - t0 < 600)
    }

    @Test fun raceFallsBackWhenAllRacersFail() = runBlocking {
        val r = ModelRouter(listOf(ProviderProfile(P("a", 5, fail = true), roles = setOf(ModelTask.FAST)),
            ProviderProfile(P("b", 5, fail = true), roles = setOf(ModelTask.FAST)), ProviderProfile(P("c", 5))), hedge = 2)
        assertEquals("c", r.complete(ModelRequest("s", "u", task = ModelTask.FAST)))
    }

    private val snap = ScreenSnapshot("com.whatsapp", 1080, 2000, listOf(
        ScreenElement(1, "Ketik pesan", "EditText", "entry", true, true, false, false, 0, 1800, 900, 1900),
        ScreenElement(2, "Kirim", "ImageButton", "send", true, false, false, false, 950, 1800, 1050, 1900)))

    @Test fun parsesNextActionsAndTapText() {
        val d = ScreenAgent(ModelRouter(emptyList())).parse("""{"thought":"x","action":{"op":"type_text","args":{"text":"halo","id":1}},"effect":"NONE",
            "next":[{"op":"tap_text","args":{"text":"Kirim"},"effect":"SEND"},{"op":"tap_element","args":{"id":2}}]}""")
        assertEquals(1, d.next.size)
        val s = ActionMapper.toStep(d.next[0], snap, "a1", "halo")
        assertEquals("tap", s.args["op"]); assertEquals(ActionKind.SEND, s.action); assertTrue(s.consequential)
        assertEquals("1000", s.args["x"])
    }

    @Test fun macroRecordsAndRematerializes() {
        var json: String? = null
        val st = MacroStore({ json }, { json = it }, { 1L })
        val steps = listOf(
            Step("1", "Buka Shopee", ActionKind.NAVIGATE, "x", args = mapOf("op" to "open_app", "package" to "shopee")),
            Step("2", "Ketuk “Saya”", ActionKind.NAVIGATE, "com.shopee.id", args = mapOf("op" to "tap", "x" to "1", "y" to "1", "text" to "Saya")))
        assertNotNull(st.record("Cek pesanan Shopee!", steps, emptySet()))
        val m = MacroStore({ json }, { json = it }).get("cek pesanan shopee")!!
        val sh = ScreenSnapshot("com.shopee.id", 1080, 2000, listOf(ScreenElement(5, "Saya", "", "", true, false, false, false, 900, 1900, 1080, 2000)))
        val tap = st.materialize(m.steps[1], sh, "r2")!!
        assertEquals("990", tap.args["x"])
        assertNull(st.materialize(m.steps[1], sh.copy(elements = emptyList()), "r2"))
        assertNull(st.record("info", listOf(Step("t", "t", ActionKind.READ, "x", args = mapOf("op" to "tool", "tool" to "device.status"))), setOf("device.status")))
        st.result("cek pesanan shopee", false); st.result("cek pesanan shopee", false)
        assertNull(st.get("cek pesanan shopee"))
    }
}
