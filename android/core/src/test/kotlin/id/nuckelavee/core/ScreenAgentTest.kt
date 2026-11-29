package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ScreenAgentTest {
    private fun el(id: Int, label: String, l: Int, t: Int, r: Int, b: Int, idName: String = "", editable: Boolean = false, password: Boolean = false) =
        ScreenElement(id, label, "android.widget.View", idName, !editable, editable, false, password, l, t, r, b)

    /** Penyedia model berskrip: tiap panggilan mengembalikan keputusan berikutnya. */
    private class Script(val replies: List<String>) : ModelProvider {
        override val id = "script"; var i = 0; var visionCalls = 0; var plainCalls = 0
        override suspend fun complete(system: String, user: String): String { plainCalls++; return replies[minOf(i++, replies.size - 1)] }
        override suspend fun completeVision(system: String, user: String, jpeg: ByteArray): String { visionCalls++; return replies[minOf(i++, replies.size - 1)] }
    }

    private class FakeSource(val snaps: List<ScreenSnapshot>) : ScreenSource {
        var i = 0; val levels = mutableListOf<Perception>()
        override suspend fun capture(level: Perception): ScreenSnapshot { levels += level; return snaps[minOf(i++, snaps.size - 1)].copy(level = level) }
    }

    private class Rec { val steps = mutableListOf<Step>(); var approvals = 0 }

    private fun loop(provider: Script, snaps: List<ScreenSnapshot>, rec: Rec, autonomy: Autonomy = Autonomy.AUTO, approve: Boolean = true,
                     visible: String = "terkirim", mode: PerceptionMode = PerceptionMode.TREE_ONLY, policy: VisionPolicy = VisionPolicy.ANY,
                     blocked: Set<String> = emptySet(), source: FakeSource? = null): Pair<ScreenAgentLoop, IntentContract> {
        val router = ModelRouter(listOf(ProviderProfile(provider, vision = true)))
        val approver = object : Approver { override suspend fun approve(step: Step, reason: String): Boolean { rec.approvals++; return approve } }
        val orch = Orchestrator(PolicyEngine(), CapabilityRegistry(listOf(Capability("ui", Method.UI, ActionKind.values().toSet()))), EvidenceLedger(),
            object : Executor { override suspend fun execute(step: Step, method: Method): ExecResult { rec.steps += step; return ExecResult(true) } },
            object : Observer { override suspend fun observe(step: Step) = Observation(visible + rec.steps.size) },
            object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(true, "ok") },
            approver)
        val l = ScreenAgentLoop(ScreenAgent(router), source ?: FakeSource(snaps), orch, approver, EvidenceLedger(), { blocked }, { mode }, { policy })
        return l to IntentContract("kirim pesan halo ke Ani", "terkirim", autonomy = autonomy)
    }

    private fun msgSnap(shot: ByteArray? = null) = ScreenSnapshot("com.chat.app", 1080, 2400,
        listOf(el(1, "Pesan", 100, 2000, 800, 2100, editable = true), el(2, "Kirim", 850, 2000, 1050, 2100, "btn_send"),
            el(3, "Ani", 100, 100, 500, 200), el(4, "Hari ini", 100, 300, 500, 400)), shot, 540, 1200)

    private fun act(json: String) = json

    @Test fun parsesDecisionAndMapsElementToCenterCoordinates() = runTest {
        val d = ScreenAgent(ModelRouter(emptyList())).parse("""{"thought":"x","action":{"op":"tap_element","args":{"id":2}},"effect":"NONE","expected":"","done":false}""")
        val st = ActionMapper.toStep(d, msgSnap(), "a0", "halo")
        assertEquals("tap", st.args["op"]); assertEquals("950", st.args["x"]); assertEquals("2050", st.args["y"])
        assertEquals(ActionKind.SEND, st.action, "label Kirim harus dinaikkan jadi SEND walau model bilang NONE")
        assertTrue(st.consequential); assertTrue(st.title.contains("halo"), "persetujuan menampilkan isi pesan")
        assertEquals("com.chat.app", st.environment)
    }

    @Test fun tapXyScalesScreenshotCoordinatesAndFindsLabel() {
        val d = AgentDecision("", "tap_xy", mapOf("x" to "475", "y" to "1025"), "", null, false, "", null) // dalam ruang tangkapan 540x1200
        val st = ActionMapper.toStep(d, msgSnap(), "a0", null)
        assertEquals("950", st.args["x"]); assertEquals("2050", st.args["y"]); assertEquals(ActionKind.SEND, st.action)
    }

    @Test fun iconOnlySendButtonIsCaughtByResourceIdOrDeclaredEffect() {
        val snap = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "", 0, 0, 100, 100, "composer_send"), el(2, "", 200, 0, 300, 100)))
        assertEquals(ActionKind.SEND, ActionMapper.toStep(AgentDecision("", "tap_element", mapOf("id" to "1"), "", null, false, "", null), snap, "x", null).action)
        assertEquals(ActionKind.SEND, ActionMapper.toStep(AgentDecision("", "tap_element", mapOf("id" to "2"), "", ActionKind.SEND, false, "", null), snap, "x", null).action)
    }

    @Test fun passwordFieldAndBadIdsAreRejected() {
        val snap = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "", 0, 0, 10, 10, editable = true, password = true)))
        assertFailsWith<PlanException> { ActionMapper.toStep(AgentDecision("", "type_text", mapOf("text" to "x", "id" to "1"), "", null, false, "", null), snap, "x", null) }
        assertFailsWith<PlanException> { ActionMapper.toStep(AgentDecision("", "tap_element", mapOf("id" to "99"), "", null, false, "", null), snap, "x", null) }
        assertFailsWith<PlanException> { ActionMapper.toStep(AgentDecision("", "hack", emptyMap(), "", null, false, "", null), snap, "x", null) }
    }

    @Test fun describeMasksPasswordsAndSecrets() {
        val snap = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "rahasia123", 0, 0, 10, 10, password = true), el(2, "kode OTP 123456", 0, 0, 10, 10)))
        val d = snap.describe()
        assertFalse(d.contains("rahasia123")); assertFalse(d.contains("123456")); assertTrue(d.contains("PASSWORD"))
    }

    @Test fun loopCompletesTaskByObservingAndActing() = runTest {
        val rec = Rec()
        val p = Script(listOf(
            """{"action":{"op":"type_text","args":{"text":"halo","id":1}},"expected":"","done":false}""",
            """{"action":{"op":"tap_element","args":{"id":2}},"effect":"SEND","expected":"terkirim","done":false}""",
            """{"done":true,"message":"Pesan terkirim ke Ani"}"""))
        val (l, intent) = loop(p, listOf(msgSnap(), msgSnap(), msgSnap().copy(elements = listOf(el(1, "terkirim", 0, 0, 10, 10)))), rec)
        val r = l.run(intent, "t1")
        assertEquals(TaskStatus.COMPLETED, r.status)
        assertEquals(listOf("type_text", "tap"), rec.steps.map { it.args["op"] })
        assertTrue(rec.steps[1].title.contains("halo"))
    }

    @Test fun semiAutoAsksBeforeSendAndDenialStopsWithoutActing() = runTest {
        val rec = Rec()
        val p = Script(listOf("""{"action":{"op":"tap_element","args":{"id":2}},"expected":"terkirim","done":false}"""))
        val (l, intent) = loop(p, listOf(msgSnap()), rec, Autonomy.SEMI_AUTO, approve = false)
        val r = l.run(intent, "t")
        assertEquals(TaskStatus.DENIED_BY_USER, r.status); assertTrue(rec.steps.isEmpty()); assertEquals(1, rec.approvals)
    }

    @Test fun repeatedConsequentialActionNeedsApprovalEvenInAutoMode() = runTest {
        val rec = Rec()
        val tapSend = """{"action":{"op":"tap_element","args":{"id":2}},"expected":"terkirim","done":false}"""
        val p = Script(listOf(tapSend, tapSend, """{"done":true,"message":"ok"}"""))
        val (l, intent) = loop(p, listOf(msgSnap(), msgSnap().copy(elements = msgSnap().elements.map { it.copy(top = it.top + 0) } + el(5, "x", 0, 0, 1, 1))), rec, Autonomy.AUTO, approve = false)
        val r = l.run(intent, "t")
        assertEquals(1, rec.steps.size, "aksi kirim pertama jalan, pengulangan ditolak")
        assertEquals(TaskStatus.DENIED_BY_USER, r.status); assertEquals(1, rec.approvals)
    }

    @Test fun needUserStopsLoop() = runTest {
        val rec = Rec(); val p = Script(listOf("""{"need_user":"Layar meminta kode verifikasi"}"""))
        val (l, intent) = loop(p, listOf(msgSnap()), rec)
        val r = l.run(intent, "t")
        assertEquals(TaskStatus.NEEDS_USER, r.status); assertTrue(r.message.contains("verifikasi"))
    }

    @Test fun unchangedScreenIsDeadlock() = runTest {
        val rec = Rec(); val p = Script(listOf("""{"action":{"op":"scroll","args":{"dir":"down"}},"expected":"","done":false}"""))
        val (l, intent) = loop(p, listOf(msgSnap()), rec)
        assertEquals(TaskStatus.DEADLOCK, l.run(intent, "t").status)
    }

    @Test fun blockedPackageStopsBeforeAnyDecision() = runTest {
        val rec = Rec(); val p = Script(listOf("""{"done":true}"""))
        val (l, intent) = loop(p, listOf(msgSnap()), rec, blocked = setOf("com.chat.app"))
        assertEquals(TaskStatus.NEEDS_USER, l.run(intent, "t").status); assertEquals(0, p.i)
    }

    @Test fun screenshotNotSentWhenPasswordFieldVisibleOrVisionOff() = runTest {
        val shot = ByteArray(10)
        val pw = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "", 0, 0, 10, 10, editable = true, password = true)), shot, 500, 1000)
        val p1 = Script(listOf("""{"need_user":"login"}""")); loop(p1, listOf(pw), Rec(), mode = PerceptionMode.VISION_ALWAYS).let { (l, i) -> l.run(i, "t") }
        assertEquals(0, p1.visionCalls)
        val p2 = Script(listOf("""{"need_user":"x"}""")); loop(p2, listOf(msgSnap(shot)), Rec(), mode = PerceptionMode.VISION_ALWAYS, policy = VisionPolicy.OFF).let { (l, i) -> l.run(i, "t") }
        assertEquals(0, p2.visionCalls)
        val p3 = Script(listOf("""{"need_user":"x"}""")); loop(p3, listOf(msgSnap(shot)), Rec(), mode = PerceptionMode.VISION_ALWAYS).let { (l, i) -> l.run(i, "t") }
        assertEquals(1, p3.visionCalls, "gambar dikirim hanya bila aman dan kebijakan visi mengizinkan")
    }

    // ---------- persepsi bertingkat ----------
    @Test fun sufficiencyDetectsPoorTrees() {
        assertTrue(ScreenSufficiency.ok(msgSnap()))
        assertFalse(ScreenSufficiency.ok(ScreenSnapshot("a", 1000, 2000, listOf(el(1, "x", 0, 0, 5, 5)))))
        val icons = ScreenSnapshot("a", 1000, 2000, (1..5).map { el(it, "", it * 10, 0, it * 10 + 5, 5) })
        assertFalse(ScreenSufficiency.ok(icons), "banyak elemen interaktif tanpa label")
        val web = ScreenSnapshot("a", 1000, 2000, listOf(
            ScreenElement(1, "", "android.webkit.WebView", "", false, false, false, false, 0, 0, 1000, 1900), el(2, "a", 0, 0, 1, 1), el(3, "b", 0, 0, 1, 1), el(4, "c", 0, 0, 1, 1)))
        assertFalse(ScreenSufficiency.ok(web), "WebView besar tanpa isi berlabel")
    }

    @Test fun ocrMergeAddsOnlyNewTextAndSkipsSecrets() {
        val m = msgSnap().mergeOcr(listOf(
            OcrBlock("Kirim", 860, 2010, 1040, 2090),         // sudah ada di struktur UI
            OcrBlock("Diskon 50%", 100, 600, 400, 680),        // baru
            OcrBlock("kode OTP 123456", 100, 700, 400, 780),   // rahasia
            OcrBlock("x", 0, 0, 1, 1)))                        // terlalu pendek
        val added = m.elements.filter { it.fromOcr }
        assertEquals(listOf("Diskon 50%"), added.map { it.label })
        assertTrue(m.describe().contains("ocr"))
    }

    @Test fun autoModeEscalatesTreeToOcrToVisionOnlyWhenInsufficient() = runTest {
        val poor = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "x", 0, 0, 5, 5)))
        val src = FakeSource(listOf(poor))
        val p = Script(listOf("""{"need_user":"x"}"""))
        loop(p, listOf(poor), Rec(), mode = PerceptionMode.AUTO, source = src).let { (l, i) -> l.run(i, "t") }
        assertEquals(listOf(Perception.TREE, Perception.OCR, Perception.VISION), src.levels)

        val good = FakeSource(listOf(msgSnap()))
        loop(Script(listOf("""{"need_user":"x"}""")), listOf(msgSnap()), Rec(), mode = PerceptionMode.AUTO, source = good).let { (l, i) -> l.run(i, "t") }
        assertEquals(listOf(Perception.TREE), good.levels, "struktur cukup -> tidak naik tingkat")
    }

    @Test fun visionPolicyOffCapsAtOcr() = runTest {
        val poor = ScreenSnapshot("a.b", 1000, 2000, listOf(el(1, "x", 0, 0, 5, 5)))
        val src = FakeSource(listOf(poor))
        loop(Script(listOf("""{"need_user":"x"}""")), listOf(poor), Rec(), mode = PerceptionMode.AUTO, policy = VisionPolicy.OFF, source = src).let { (l, i) -> l.run(i, "t") }
        assertEquals(listOf(Perception.TREE, Perception.OCR), src.levels)
    }

    @Test fun modelCanRequestVisionAndTreeOnlyNeverEscalates() = runTest {
        val rec = Rec()
        val src = FakeSource(listOf(msgSnap(ByteArray(5))))
        val p = Script(listOf("""{"need_vision":true}""", """{"done":true,"message":"ok"}"""))
        val r = loop(p, listOf(msgSnap(ByteArray(5))), rec, mode = PerceptionMode.AUTO, source = src).let { (l, i) -> l.run(i, "t") }
        assertEquals(TaskStatus.COMPLETED, r.status)
        assertEquals(listOf(Perception.TREE, Perception.OCR), src.levels, "need_vision menaikkan satu tingkat")
        val src2 = FakeSource(listOf(msgSnap()))
        val r2 = loop(Script(listOf("""{"need_vision":true}""")), listOf(msgSnap()), Rec(), mode = PerceptionMode.TREE_ONLY, source = src2).let { (l, i) -> l.run(i, "t") }
        assertEquals(listOf(Perception.TREE), src2.levels); assertEquals(TaskStatus.NEEDS_USER, r2.status)
    }

    @Test fun localOnlyPolicyRoutesImageToLocalProviderOnly() = runTest {
        val cloud = Script(listOf("""{"need_user":"cloud"}""")); val local = Script(listOf("""{"need_user":"lokal"}"""))
        val router = ModelRouter(listOf(ProviderProfile(cloud, vision = true, quality = 3), ProviderProfile(object : ModelProvider {
            override val id = "local"; override suspend fun complete(system: String, user: String) = local.complete(system, user)
            override suspend fun completeVision(system: String, user: String, jpeg: ByteArray) = local.completeVision(system, user, jpeg)
        }, local = true, vision = true, quality = 1)))
        val d = ScreenAgent(router).decide(IntentContract("g", "o"), emptyList(), msgSnap(ByteArray(5)).copy(level = Perception.VISION), VisionPolicy.LOCAL_ONLY)
        assertEquals("lokal", d.needUser); assertEquals(0, cloud.visionCalls + cloud.plainCalls)
    }

    @Test fun invalidModelOutputIsRetriedThenFails() = runTest {
        val rec = Rec(); val p = Script(listOf("bukan json"))
        val (l, intent) = loop(p, listOf(msgSnap()), rec)
        assertEquals(TaskStatus.FAILED, l.run(intent, "t").status); assertEquals(3, p.plainCalls + p.visionCalls)
    }
}
