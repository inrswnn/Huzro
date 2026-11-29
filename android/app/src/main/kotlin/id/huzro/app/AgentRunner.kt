package id.huzro.app

import id.huzro.core.*

/**
 * Screen agent: understands the goal (Intent Engine), then repeatedly LOOKS at the screen (structure + screenshot) -> decides the next
 * action -> passes the PolicyEngine/approval -> acts -> verifies, until done, the user is needed, or it stops.
 * Digital-twin context (language style, preferences, procedures, business knowledge) is included so it acts like the owner.
 */
class AgentRunner(private val app: HuzroApp) {

    fun buildRouter(): ModelRouter = ProviderCatalog.router(app)

    fun perceptionMode(): PerceptionMode = runCatching { PerceptionMode.valueOf(app.prefs().getString("perception_mode", "AUTO")!!) }.getOrDefault(PerceptionMode.AUTO)

    /** LOCAL_ONLY without an owned vision model (phone/VPS) -> OFF (no image leaves the device). */
    fun visionPolicy(): VisionPolicy {
        val p = runCatching { VisionPolicy.valueOf(app.prefs().getString("vision_policy", "ANY")!!) }.getOrDefault(VisionPolicy.ANY)
        val hasOwnVision = ProviderCatalog.hasUsable(app) { it.place != Place.CLOUD && it.vision }
        return if (p == VisionPolicy.LOCAL_ONLY && !hasOwnVision) VisionPolicy.OFF else p
    }

    /** Memory learns from outcomes: guides that were used are reinforced or corrected automatically; new methods that worked are saved as tools. */
    private suspend fun learnFromRun(router: ModelRouter, goal: String, result: TaskResult, steps: List<Step>) = runCatching {
        val p = app.prefs()
        val used = MemoryRepair.usedIn(app.memory, steps)
        val success = result.status == TaskStatus.COMPLETED
        if (used.isNotEmpty()) {
            val toFix = MemoryRepair.record(app.memory, used, success, steps)
            if (!success && result.status == TaskStatus.FAILED && p.getBoolean("memory_autorepair", true)) {
                for (m in toFix) {
                    val fixed = MemoryRepair.repair(router, app.memory, m, steps, result.message)
                    if (fixed != null) TaskQueue.report("Guide auto-repaired (${MemoryTools.nameOf(m)}): ${fixed.take(160)}")
                }
            }
        } else if (success && p.getBoolean("memory_autolearn", true)) {
            MemoryRepair.learnNew(app.memory, goal, steps)?.let { AppLog.i("New how-to learned as tool ${MemoryTools.nameOf(it)}") }
        }
        app.saveMemory()
    }.onFailure { AppLog.e("Learning from a failed task", it) }

    sealed class Outcome {
        data class Clarify(val question: String) : Outcome()
        data class Done(val result: TaskResult, val steps: List<Step>) : Outcome()
        data class Error(val message: String) : Outcome()
    }

    private fun set(phase: String, detail: String = "") {
        // The final phase is decided by TaskQueue.finish (one source of truth, and it returns to standby automatically).
        if (phase == "THINKING" || phase == "WORKING") TaskQueue.setPhase(phase, detail)
    }

    fun buildOrchestrator(): Orchestrator = Orchestrator(
        policy = PolicyEngine(app.boundaries()),
        registry = CapabilityRegistry(listOf(
            Capability("native", Method.NATIVE, setOf(ActionKind.SEND, ActionKind.NAVIGATE), ops = setOf("open_app", "send_sms")),
            Capability("tool", Method.NATIVE, ActionKind.values().toSet(), ops = setOf("tool")),
            Capability("ui", Method.UI, ActionKind.values().toSet()),
        )),
        ledger = app.ledger, executor = AppExecutor(app), observer = ScreenObserver(), verifier = AppVerifier(),
        approver = ApprovalCenter, control = app.control, interruptions = app.bus,
        governor = ResourceGovernor(ResourceBudget(), battery = { app.battery() }), checkpoints = app.checkpoints,
        audit = app.audit, idempotency = app.idempotency, goalId = { TaskQueue.current.value?.id?.toString().orEmpty() },
    )

    suspend fun run(goal: String, origin: Origin = Origin.USER, simple: Boolean = false, onStatus: (String) -> Unit): Outcome {
        return try {
            val router = buildRouter()
            // ---- Fast lane without AI: send WhatsApp directly, or repeat steps that worked before.
            if (origin == Origin.USER && app.prefs().getBoolean("fast_lane", true)) {
                app.bus.drain(); app.control.reset()
                val orch = buildOrchestrator()
                val step: (String) -> Unit = { t -> set("WORKING", t); onStatus(t) }
                DirectPlans.waSend(app, goal, origin, orch, step)?.let { r -> app.saveAudit(); return Outcome.Done(r, emptyList()) }
                if (app.prefs().getBoolean("macro_replay", true)) app.macros.get(goal)?.let { m ->
                    val r = Replay.run(app, m, orch, origin, step)
                    app.macros.result(goal, r?.status == TaskStatus.COMPLETED)
                    if (r != null) { app.saveAudit(); return Outcome.Done(r, emptyList()) }
                    AppLog.w("Fast lane '${m.key}' doesn't match the screen; handing over to the AI agent")
                }
            }
            set("THINKING", "Understanding the goal"); onStatus("Understanding the goal…")
            val intent0 = if (simple) {
                IntentContract(goal, goal, autonomy = app.autonomy)
            } else {
                val ctx = DeviceContext(
                    screenText = HuzroAccessibilityService.instance?.visibleText().orEmpty(),
                    batteryPct = app.battery()?.first, charging = app.battery()?.second, online = app.online(), situation = app.situation,
                )
                when (val r = IntentEngine(router).understand(goal, app.autonomy, ContextEngine.relevantFor(IntentContract("", ""), ctx))) {
                    is IntentResult.NeedsClarification -> { set("WAITING", r.question); return Outcome.Clarify(r.question) }
                    is IntentResult.Ready -> r.contract
                }
            }
            // Basic actions are always allowed; kinds with real effects (SEND/PURCHASE/DELETE/...) follow the intent contract.
            val intent = if (intent0.allowedActions.isEmpty()) intent0
                else intent0.copy(allowedActions = intent0.allowedActions + setOf(ActionKind.READ, ActionKind.NAVIGATE, ActionKind.FILL, ActionKind.VERIFY))

            set("THINKING", "Recalling the owner's habits"); onStatus("Recalling the owner's habits…")
            val twinContext = runCatching { TwinBrain.contextFor(app, goal) }.getOrDefault(emptyList())

            app.bus.drain(); app.control.reset()
            val maxSteps = app.prefs().getString("max_agent_steps", "30")?.toIntOrNull()?.coerceIn(1, 100) ?: 30
            val loop = ScreenAgentLoop(
                agent = ScreenAgent(router) { DeviceTools.specs(app, goal) }, source = AccessibilityScreenSource(app), orchestrator = buildOrchestrator(), approver = ApprovalCenter,
                ledger = app.ledger, blockedPackages = { app.blockedPackages() },
                perceptionMode = { perceptionMode() }, visionPolicy = { visionPolicy() },
                memory = { twinContext },
                maxSteps = maxSteps,
                onStep = { n, t ->
                    set("WORKING", "#$n: $t"); onStatus("#$n: $t")
                    TwinRecorder.log(EventKind.STEP, EventSource.AGENT, HuzroAccessibilityService.instance?.currentPackage().orEmpty(), t)
                },
                origin = origin,
                tools = { DeviceTools.specs(app, goal) },
                toolOutput = { DeviceTools.outputs[it]?.output },
            )
            set("THINKING", "Reading the screen"); onStatus("Reading the screen…")
            val result = loop.run(intent, "task-${System.currentTimeMillis()}")
            app.saveLedger()
            learnFromRun(router, goal, result, loop.executed.toList())
            if (result.status == TaskStatus.COMPLETED && origin == Origin.USER) runCatching {
                val readTools = DeviceTools.ALL.filter { it.spec.effect == ActionKind.READ }.map { it.spec.name }.toSet()
                app.macros.record(goal, loop.executed.toList(), readTools)?.let { AppLog.i("Fast lane saved: '${it.key}' (${it.steps.size} steps)") }
            }
            app.saveAudit()
            set(when (result.status) { TaskStatus.COMPLETED -> "COMPLETED"; TaskStatus.NEEDS_USER, TaskStatus.STOPPED -> "WAITING"; else -> "ERROR" }, result.message)
            Outcome.Done(result, loop.executed.toList())
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            set("ERROR", e.message.orEmpty())
            Outcome.Error(e.message ?: e.javaClass.simpleName)
        }
    }
}
