package id.huzro.app

import id.huzro.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Connects the NEXT GEN core engines to the app:
 * Event Bus + Triggers, Goal Engine (+ recovery after restart), Knowledge Graph, Self-Healing, Proactive, Skill Registry.
 */
object Engines {
    val bus = EventBus()
    val recovery = RecoverySystem()
    /** Suggestions waiting for the owner's tap (from Semi/Permission triggers and the proactive engine). */
    val suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    /** Latest event decisions (for the timeline). */
    val outcomes = MutableStateFlow<List<EventOutcome>>(emptyList())
    val changes = MutableStateFlow(0)

    private lateinit var app: HuzroApp
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private fun f(name: String) = File(app.filesDir, name)

    // ------------------------------------------------------------------ install
    fun install(a: HuzroApp) {
        app = a
        bus.subscribe { e -> runCatching { handle(e) }.onFailure { AppLog.e("Event processing failed", it) } }
        io.execute {
            runCatching { recoverGoals() }.onFailure { AppLog.e("Goal recovery failed", it) }
        }
    }

    // ------------------------------------------------------------------ knowledge graph
    val graph: KnowledgeGraph by lazy {
        KnowledgeGraph().also { g -> runCatching { f("graph.json").takeIf { it.exists() }?.let { g.load(it.readText()) } } }
    }
    fun saveGraph() { val j = graph.export(); io.execute { runCatching { f("graph.json").writeText(j) } } }

    // ------------------------------------------------------------------ triggers (rules)
    @Suppress("UNCHECKED_CAST")
    fun rules(): List<EventRule> = runCatching {
        (MiniJson.parse(app.prefs().getString("event_rules", "[]")!!) as List<Map<String, Any?>>).mapNotNull { EventRule.fromMap(it) }
    }.getOrDefault(emptyList())

    fun saveRules(list: List<EventRule>) { app.prefs().edit().putString("event_rules", toJson(list.map { it.toMap() })).apply(); changes.value++ }

    fun newRule(name: String, type: EventType, app_: String, contains: String, from: String, task: String, allowed: Set<ActionKind>) =
        EventRule(UUID.randomUUID().toString().take(8), name.ifBlank { type.label }, type, app_, contains, from, task, allowed = allowed)

    private val processor by lazy { EventProcessor({ rules() }, { app.autonomy }) }

    fun context(): ContextSnapshot {
        val b = app.battery()
        return ContextSnapshot(
            now = System.currentTimeMillis(),
            foregroundApp = HuzroAccessibilityService.instance?.currentPackage().orEmpty(),
            situation = app.situation, online = app.online(), batteryPct = b?.first, charging = b?.second,
            runningGoal = TaskQueue.current.value?.goal.orEmpty(),
            runningPriority = if (TaskQueue.current.value != null) Priority.NORMAL else null,
        )
    }

    private val externalTypes = setOf(EventType.MESSAGE, EventType.NOTIFICATION, EventType.VOICE_MESSAGE, EventType.INCOMING_CALL)

    private fun handle(e: AgentEvent) {
        val out = processor.process(e, context())
        outcomes.value = (listOf(out) + outcomes.value).take(60)
        if (out.decision != EventDecision.LOG && out.decision != EventDecision.IGNORE) {
            app.audit.record("event", out.goalId, "${e.type.label}: ${e.title.take(80)}", out.trace.joinToString(" → "), out.decision.name,
                ApprovalStatus.NOT_NEEDED, Risk.LOW, e.source)
        }
        val rule = out.rule
        when (out.decision) {
            EventDecision.RUN_TASK -> {
                if (rule == null || out.task.isBlank()) return
                markFired(rule)
                TaskQueue.submit(out.task, "trigger:${rule.name}", origin = if (e.type in externalTypes) Origin.EXTERNAL else Origin.USER, fastPath = false)
            }
            EventDecision.SUGGEST, EventDecision.ASK_APPROVAL -> {
                if (rule != null) markFired(rule)
                addSuggestion(Suggestion("ev-${e.id}", rule?.name ?: e.type.label, out.reason, out.task, out.priority, false), notify = true)
            }
            else -> Unit
        }
    }

    private fun markFired(r: EventRule) = saveRules(rules().map { if (it.id == r.id) it.copy(fired = it.fired + 1, lastFiredAt = System.currentTimeMillis()) else it })

    fun addSuggestion(s: Suggestion, notify: Boolean) {
        if (suggestions.value.any { it.id == s.id }) return
        suggestions.value = (listOf(s) + suggestions.value).take(20)
        if (notify) Notify.info(app, "Saran: ${s.title.take(60)}", (s.detail + if (s.task.isNotBlank()) "\nTugas: ${s.task.take(160)}" else "").take(300))
    }

    fun runSuggestion(id: String) {
        val s = suggestions.value.firstOrNull { it.id == id } ?: return
        dismissSuggestion(id)
        if (s.task.isNotBlank()) TaskQueue.submit(s.task, "saran")
    }
    fun dismissSuggestion(id: String) { suggestions.value = suggestions.value.filter { it.id != id } }

    // ------------------------------------------------------------------ event sources
    private val messagingPkgs = setOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.instagram.android", "jp.naver.line.android",
        "com.facebook.orca", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.discord", "org.thoughtcrime.securesms")
    private val lastNotif = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun onNotification(pkg: String, appLabel: String, key: String, title: String, text: String) {
        if (!::app.isInitialized) return
        val sig = "$title|$text"
        if (lastNotif.put(key, sig) == sig) return
        if (lastNotif.size > 400) lastNotif.clear()
        val isMsg = pkg in messagingPkgs
        if (isMsg && title.isNotBlank()) { graph.observeMessage(title.take(60), appLabel); saveGraph() }
        runCatching { if (isMsg) app.lifelog.add(MomentKind.MESSAGE, "$appLabel: $title", text, people = listOf(title).filter { it.isNotBlank() }, source = appLabel)?.also { app.markLifelog() } }
        bus.publish(if (isMsg) EventType.MESSAGE else EventType.NOTIFICATION, System.currentTimeMillis(), pkg, title, text,
            mapOf("from" to title, "app" to appLabel))
    }

    fun onTaskFinished(goal: String, ok: Boolean, msg: String) {
        if (!::app.isInitialized) return
        runCatching { graph.observeTask(goal.take(120), graph.peopleIn(goal)); saveGraph() }
        runCatching { if (goal.isNotBlank()) app.lifelog.add(MomentKind.TASK, goal.take(120), if (ok) msg.take(200) else "failed: ${msg.take(160)}", people = graph.peopleIn(goal), source = "agent")?.also { app.markLifelog() } }
        bus.publish(if (ok) EventType.TASK_COMPLETED else EventType.TASK_FAILED, System.currentTimeMillis(), "nuckelavee", goal.take(120), msg.take(300))
    }

    fun onCall(number: String) {
        if (!::app.isInitialized) return
        bus.publish(EventType.INCOMING_CALL, System.currentTimeMillis(), "phone", number, "", mapOf("from" to number))
        runCatching { app.lifelog.add(MomentKind.CALL, "Incoming call", people = listOf(number).filter { it.isNotBlank() }, source = "telepon")?.also { app.markLifelog() } }
    }

    fun onSystem(type: EventType, title: String, text: String = "") {
        if (!::app.isInitialized) return
        bus.publish(type, System.currentTimeMillis(), "system", title, text)
    }

    // ------------------------------------------------------------------ self-healing (called by the watchdog)
    fun healthTick(online: Boolean, a11y: Boolean) {
        if (online) recovery.ok(Component.NETWORK) else recovery.fail(Component.NETWORK, "offline")
        if (a11y) recovery.ok(Component.ACCESSIBILITY) else {
            val r = recovery.fail(Component.ACCESSIBILITY, "accessibility service is off")
            if (r == Remedy.RESTART_COMPONENT && A11yGuard.canWrite(app)) { runCatching { A11yGuard.ensure(app) }; recovery.restarted(Component.ACCESSIBILITY) }
        }
        if (app.prefs().getString("tg_token", "").orEmpty().isNotBlank()) {
            if (TelegramBot.connected.value) recovery.ok(Component.TELEGRAM) else {
                val r = recovery.fail(Component.TELEGRAM, "disconnected")
                if (r == Remedy.RESTART_COMPONENT && online) { TelegramBot.restart(app); recovery.restarted(Component.TELEGRAM) }
            }
        }
        if (VpsLink.enabled()) {
            if (VpsLink.connected.value) recovery.ok(Component.VPS) else {
                val r = recovery.fail(Component.VPS, "disconnected")
                if (r == Remedy.RESTART_COMPONENT && online) { VpsLink.reconnect(); recovery.restarted(Component.VPS) }
            }
        }
        if (ShizukuBridge.granted()) recovery.ok(Component.SHIZUKU)
        val perf = ProviderCatalog.perf.values
        if (perf.isNotEmpty()) { if (perf.any { it.ok > 0 && it.successRate > 0.4 }) recovery.ok(Component.MODEL) else recovery.fail(Component.MODEL, perf.last().lastError) }
        changes.value++
    }

    /** Proactive engine: called periodically; respects the autonomy mode. */
    fun proactiveTick() {
        if (!::app.isInitialized) return
        val ctx = context()
        val found = ProactiveEngine.scan(goalStore.all(), ctx.now, emptyList(), runCatching { TwinBrain.insights(app) }.getOrDefault(emptyList()))
        for (s in found) {
            if (suggestions.value.any { it.id == s.id } || s.id in seenSuggestions) continue
            seenSuggestions += s.id
            when (ProactiveEngine.act(s, app.autonomy, ctx)) {
                ProactiveAct.DO_IT -> if (s.task.isNotBlank()) TaskQueue.submit(s.task, "proaktif", fastPath = false)
                ProactiveAct.SUGGEST, ProactiveAct.ASK -> addSuggestion(s, notify = s.priority >= Priority.HIGH)
                ProactiveAct.HOLD -> Unit
            }
        }
    }
    private val seenSuggestions = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    // ------------------------------------------------------------------ goal engine
    val goalStore: GoalStore by lazy {
        GoalStore({ f("goals.json").takeIf { it.exists() }?.readText() }, { j -> io.execute { runCatching { f("goals.json").writeText(j) } } })
    }

    fun goalEngine(): GoalEngine = GoalEngine(goalStore, GoalPlanner(runCatching { ProviderCatalog.router(app) }.getOrNull()),
        execute = { g, t -> execSub(g, t) }, onChange = { changes.value++ })

    private suspend fun execSub(g: Goal, t: SubTask): SubOutcome {
        val instr = t.instruction + (if (t.feedback.isNotBlank()) "\nCatatan: ${t.feedback}" else "")
        TaskQueue.status.value = "Subtask ${t.id}: ${t.title}"
        return when (val o = AgentRunner(app).run(instr, g.origin, simple = FastPath.isSimple(instr)) { s -> TaskQueue.status.value = "${t.id}: $s" }) {
            is AgentRunner.Outcome.Clarify -> SubOutcome(SubOutcome.Kind.NEEDS_USER, o.question)
            is AgentRunner.Outcome.Error -> SubOutcome(SubOutcome.Kind.FAILED, o.message)
            is AgentRunner.Outcome.Done -> {
                val eff = o.steps.any { it.consequential }
                when (o.result.status) {
                    TaskStatus.COMPLETED -> SubOutcome(SubOutcome.Kind.DONE, o.result.message, o.result.verifiedSteps, eff)
                    TaskStatus.NEEDS_USER -> SubOutcome(SubOutcome.Kind.NEEDS_USER, o.result.message, o.result.verifiedSteps, eff)
                    TaskStatus.DENIED_BY_USER -> SubOutcome(SubOutcome.Kind.CANCELLED, o.result.message, o.result.verifiedSteps, eff)
                    TaskStatus.STOPPED -> SubOutcome(SubOutcome.Kind.PAUSED, o.result.message, o.result.verifiedSteps, eff)
                    TaskStatus.NEEDS_REPLAN -> SubOutcome(SubOutcome.Kind.FAILED, "uncertain: " + o.result.message, o.result.verifiedSteps, eff)
                    else -> SubOutcome(SubOutcome.Kind.FAILED, o.result.message, o.result.verifiedSteps, eff)
                }
            }
        }
    }

    /** Run a multi-step goal until done or the owner is needed. Returns (success, summary). */
    suspend fun runGoal(objective: String, source: String, origin: Origin, existingId: String? = null): Pair<Boolean, String> {
        val e = goalEngine()
        var g = existingId?.let { goalStore.get(it) } ?: e.create(objective, source, origin = origin)
        repeat(8) {
            g = e.run(g.id)
            when (g.state) {
                TaskState.COMPLETED -> return true to "Goal done (${g.tasks.size} subtasks): ${g.result.take(600)}"
                TaskState.WAITING -> {
                    val q = g.question.ifBlank { g.handoff?.text() ?: "Needs information to continue" }
                    val ans = UserAsk.ask(q) ?: return false to "Waiting for your answer (open Activity → Goals): ${q.take(200)}"
                    e.answer(g.id, ans)
                }
                TaskState.REQUIRES_APPROVAL -> {
                    val q = (g.handoff?.text() ?: "Needs approval to continue") + "\n\nReply YES to continue or NO to cancel."
                    val ans = UserAsk.ask(q) ?: return false to "Waiting for your approval (Activity → Goals)."
                    e.approve(g.id, Regex("(?i)^\\s*(ya|y|iya|ok|oke|lanjut|setuju|yes)\\b").containsMatchIn(ans))
                }
                TaskState.FAILED -> return false to (g.handoff?.text() ?: g.result)
                TaskState.CANCELLED -> return false to "Cancelled: ${g.result}"
                TaskState.PAUSED -> return false to "Paused. Resume from Activity → Goals."
                else -> return false to "Status: ${g.state.name}"
            }
        }
        return false to "Goal not finished after several rounds. Check Activity → Goals."
    }

    private fun recoverGoals() {
        val decisions = goalEngine().recover(app.online())
        for (d in decisions) when (d.action) {
            RecoveryAction.RESUME -> TaskQueue.submit("goal:${d.goalId}", "recovery", fastPath = false)
            RecoveryAction.WAIT_APPROVAL -> Notify.info(app, "A task stopped and is waiting for you", "Open Activity → Goals: ${d.reason}")
            else -> Unit
        }
        if (decisions.isNotEmpty()) AppLog.i("Goal recovery: " + decisions.joinToString { "${it.goalId}=${it.action}" })
    }

    // ------------------------------------------------------------------ skill registry
    @Suppress("UNCHECKED_CAST")
    fun skillMetas(): MutableMap<String, SkillMeta> = runCatching {
        (MiniJson.parse(f("skills_meta.json").takeIf { it.exists() }?.readText() ?: "[]") as List<Map<String, Any?>>)
            .mapNotNull { SkillMeta.fromMap(it) }.associateBy { it.name }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    private fun saveMetas(m: Map<String, SkillMeta>) { runCatching { f("skills_meta.json").writeText(toJson(m.values.map { it.toMap() })) }; changes.value++ }

    /** Full registry: every skill in skills.json + its metadata (version, permissions, reliability). */
    fun registry(): List<SkillMeta> {
        val metas = skillMetas()
        val installed = Skills.all(app).map { o ->
            metas[o.optString("name")] ?: SkillMeta(o.optString("name"), o.optString("description"),
                permissions = SkillForge.permissionsOf(jsonSteps(o)), origin = SkillOrigin.USER, stage = SkillStage.DEPLOYED)
        }
        val pending = metas.values.filter { it.stage == SkillStage.AWAITING_APPROVAL && installed.none { i -> i.name == it.name } }
        return installed + pending
    }

    private fun jsonSteps(o: JSONObject): List<Map<String, Any?>> = runCatching {
        val a = o.getJSONArray("steps"); (0 until a.length()).map { i -> a.getJSONObject(i).let { s -> s.keys().asSequence().associateWith { k -> s.get(k) } } }
    }.getOrDefault(emptyList())

    fun skillRan(name: String, ok: Boolean, note: String = "") {
        val m = skillMetas(); val cur = m[name] ?: SkillMeta(name, "", stage = SkillStage.DEPLOYED)
        m[name] = cur.ran(ok, System.currentTimeMillis(), note); saveMetas(m)
    }

    /** The agent proposes skills from tasks that proved successful -> sandbox -> validation -> safety -> AWAITING YOUR APPROVAL. */
    fun proposeSkill(goal: String, steps: List<Step>) = runCatching {
        if (!app.prefs().getBoolean("skill_propose", true)) return@runCatching
        val skill = SkillForge.fromProcedure(goal, steps) ?: return@runCatching
        val name = skill["name"].toString()
        if (Skills.find(app, name) != null) return@runCatching
        val metas = skillMetas()
        if (metas[name]?.stage == SkillStage.REJECTED) return@runCatching
        val meta = SkillForge.pipeline(skill, SkillOrigin.AGENT, "", System.currentTimeMillis(), { AppResolver.resolve(app, it) != null }, metas[name])
        metas[name] = meta; saveMetas(metas)
        runCatching { f("skill_drafts.json").let { fl -> val o = if (fl.exists()) JSONObject(fl.readText()) else JSONObject(); o.put(name, JSONObject(toJson(skill))); fl.writeText(o.toString()) } }
        if (meta.stage == SkillStage.AWAITING_APPROVAL) addSuggestion(Suggestion("skill-$name", "New skill proposed: $name",
            "Made from a successful task: ${goal.take(100)}. Review in Agents → Skills.", "", Priority.LOW, true), notify = false)
    }

    fun approveSkill(name: String, ok: Boolean): String {
        val metas = skillMetas(); val m = metas[name] ?: return "Skill not found"
        metas[name] = SkillForge.approve(m, ok, System.currentTimeMillis()); saveMetas(metas)
        if (!ok) return "Skill $name rejected"
        val draft = runCatching { JSONObject(f("skill_drafts.json").readText()).getJSONObject(name) }.getOrNull() ?: return "Draf skill hilang"
        val arr = JSONArray(Skills.raw(app)); arr.put(draft)
        return runCatching { Skills.save(app, arr.toString()); "Skill $name active" }.getOrElse { "Failed to install: ${it.message}" }
    }

    fun disableSkill(name: String, off: Boolean) {
        val metas = skillMetas(); val m = metas[name] ?: SkillMeta(name, "")
        metas[name] = m.copy(stage = if (off) SkillStage.DISABLED else SkillStage.DEPLOYED); saveMetas(metas)
    }
}
