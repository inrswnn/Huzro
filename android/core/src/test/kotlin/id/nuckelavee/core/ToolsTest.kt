package id.nuckelavee.core

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ToolsTest {
    private val tools = listOf(
        ToolSpec("location.get", "Lokasi saat ini"),
        ToolSpec("sms.read", "Baca SMS", listOf(ToolParam("limit", "jumlah"), ToolParam("from", ""))),
        ToolSpec("phone.call", "Telepon", listOf(ToolParam("number", "nomor", required = true)), ActionKind.SEND, "phone", counterpartyParam = "number"),
        ToolSpec("shell.run", "Perintah ADB", listOf(ToolParam("command", "", required = true)), ActionKind.CONFIGURE, "shell", risk = Risk.HIGH),
    )
    private val snap = ScreenSnapshot("com.launcher", 1080, 2400, listOf(ScreenElement(1, "Beranda", "v", "", false, false, false, false, 0, 0, 500, 100)))

    private fun dec(name: String, args: Map<String, String>, effect: ActionKind? = null) =
        AgentDecision("", "tool", args + ("name" to name), "", effect, false, "", null)

    @Test fun mapsToolCallToStepWithSpecEffectAndEnvironment() {
        val st = ActionMapper.toStep(dec("phone.call", mapOf("number" to "08123", "junk" to "x")), snap, "a0", null, tools)
        assertEquals("tool", st.args["op"]); assertEquals("phone.call", st.args["tool"]); assertEquals("08123", st.args["number"])
        assertNull(st.args["junk"], "parameter tak dikenal dibuang")
        assertEquals(ActionKind.SEND, st.action); assertTrue(st.consequential); assertEquals("phone", st.environment)
        assertEquals("08123", st.args["ctx"], "lawan bicara jadi konteks persetujuan")
    }

    @Test fun modelCannotLowerToolEffectButCanRaiseIt() {
        assertEquals(ActionKind.SEND, ActionMapper.toStep(dec("phone.call", mapOf("number" to "1"), ActionKind.READ), snap, "a", null, tools).action)
        assertEquals(ActionKind.READ, ActionMapper.toStep(dec("location.get", emptyMap()), snap, "a", null, tools).action)
        assertEquals(Risk.HIGH, ActionMapper.toStep(dec("shell.run", mapOf("command" to "ls")), snap, "a", null, tools).risk)
    }

    @Test fun unknownToolAndMissingRequiredParamAreRejected() {
        assertFailsWith<PlanException> { ActionMapper.toStep(dec("root.su", emptyMap()), snap, "a", null, tools) }
        assertFailsWith<PlanException> { ActionMapper.toStep(dec("phone.call", emptyMap()), snap, "a", null, tools) }
    }

    @Test fun highRiskToolAlwaysAsksEvenInAutoMode() {
        val st = ActionMapper.toStep(dec("shell.run", mapOf("command" to "pm list packages")), snap, "a", null, tools)
        assertEquals(Decision.ASK, PolicyEngine().decide(st, Autonomy.AUTO).decision)
        val read = ActionMapper.toStep(dec("sms.read", mapOf("limit" to "5")), snap, "a", null, tools)
        assertEquals(Decision.ALLOW, PolicyEngine().decide(read, Autonomy.SEMI_AUTO).decision)
    }

    @Test fun promptListsToolsWithSignatures() {
        val p = ToolPrompt.section(tools)
        assertTrue(p.contains("phone.call(number)")); assertTrue(p.contains("sms.read(limit?, from?)")); assertTrue(p.contains("[SEND]"))
        assertEquals("", ToolPrompt.section(emptyList()))
    }

    private class Script(val replies: List<String>) : ModelProvider {
        override val id = "s"; var i = 0; val users = mutableListOf<String>(); val systems = mutableListOf<String>()
        override suspend fun complete(system: String, user: String): String { systems += system; users += user; return replies[minOf(i++, replies.size - 1)] }
        override suspend fun completeVision(system: String, user: String, jpeg: ByteArray) = complete(system, user)
    }

    @Test fun loopFeedsToolOutputBackAndDoesNotTreatStaticScreenAsDeadlock() = runTest {
        val p = Script(listOf(
            """{"action":{"op":"tool","args":{"name":"location.get"}},"effect":"NONE"}""",
            """{"action":{"op":"tool","args":{"name":"sms.read","limit":3}},"effect":"NONE"}""",
            """{"action":{"op":"tool","args":{"name":"sms.read","limit":5}},"effect":"NONE"}""",
            """{"done":true,"message":"Anda di Batam; 3 SMS terbaru dari Ani"}""",
        ))
        val outputs = mutableMapOf<String, String>()
        val executed = mutableListOf<Step>()
        val approver = object : Approver { override suspend fun approve(step: Step, reason: String) = true }
        val orch = Orchestrator(PolicyEngine(), CapabilityRegistry(listOf(Capability("tool", Method.NATIVE, ActionKind.values().toSet(), ops = setOf("tool")))), EvidenceLedger(),
            object : Executor { override suspend fun execute(step: Step, method: Method): ExecResult {
                executed += step; outputs[step.id] = if (step.args["tool"] == "location.get") "Batam, Kepulauan Riau" else "Ani: halo"; return ExecResult(true) } },
            object : Observer { override suspend fun observe(step: Step) = Observation("tool:OK") },
            object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(true, "ok") }, approver)
        val source = object : ScreenSource { override suspend fun capture(level: Perception) = snap }
        val loop = ScreenAgentLoop(ScreenAgent(ModelRouter(listOf(ProviderProfile(p))), { tools }), source, orch, approver, EvidenceLedger(),
            tools = { tools }, toolOutput = { outputs[it] })
        val r = loop.run(IntentContract("saya di mana dan apa SMS terakhir?", ""), "t")
        assertEquals(TaskStatus.COMPLETED, r.status, r.message)
        assertEquals(3, executed.size, "3 panggilan tool pada layar yang sama tidak boleh dianggap macet")
        assertTrue(p.users.last().contains("RESULT location.get: Batam"), "keluaran tool masuk riwayat")
        assertTrue(p.systems.first().contains("location.get()"), "tool diperkenalkan di prompt sistem")
    }

    @Test fun repeatedConsequentialToolCallNeedsApproval() = runTest {
        val p = Script(listOf(
            """{"action":{"op":"tool","args":{"name":"phone.call","number":"0811"}},"effect":"SEND"}""",
            """{"action":{"op":"tool","args":{"name":"phone.call","number":"0811"}},"effect":"SEND"}""",
        ))
        var asks = 0
        val approver = object : Approver { override suspend fun approve(step: Step, reason: String): Boolean { asks++; return asks == 1 } }
        val orch = Orchestrator(PolicyEngine(), CapabilityRegistry(listOf(Capability("tool", Method.NATIVE, ActionKind.values().toSet(), ops = setOf("tool")))), EvidenceLedger(),
            object : Executor { override suspend fun execute(step: Step, method: Method) = ExecResult(true) },
            object : Observer { override suspend fun observe(step: Step) = Observation("tool:OK") },
            object : Verifier { override fun verify(step: Step, observation: Observation) = Verdict(true, "ok") }, approver)
        val source = object : ScreenSource { override suspend fun capture(level: Perception) = snap }
        val loop = ScreenAgentLoop(ScreenAgent(ModelRouter(listOf(ProviderProfile(p))), { tools }), source, orch, approver, EvidenceLedger(), tools = { tools })
        val r = loop.run(IntentContract("telepon 0811", "", autonomy = Autonomy.SEMI_AUTO), "t")
        assertEquals(TaskStatus.DENIED_BY_USER, r.status, "panggilan kedua yang identik harus ditanya & ditolak")
    }
}
