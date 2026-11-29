package id.huzro.core

/** Status tugas/goal (bagian 1). */
enum class TaskState { PENDING, PLANNING, WAITING, RUNNING, PAUSED, COMPLETED, FAILED, CANCELLED, REQUIRES_APPROVAL;
    val terminal get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

enum class Priority { LOW, NORMAL, HIGH, URGENT }

/** One subtask of a goal. */
data class SubTask(
    val id: String,
    val goalId: String,
    val title: String,
    val instruction: String,
    val dependsOn: List<String> = emptyList(),
    val priority: Priority = Priority.NORMAL,
    val state: TaskState = TaskState.PENDING,
    /** Kinds of action expected to be needed (permissions required). */
    val permissions: Set<ActionKind> = emptySet(),
    val risk: Risk = Risk.LOW,
    val retries: Int = 0,
    val maxRetries: Int = 2,
    val expected: String = "",
    val actual: String = "",
    val history: List<String> = emptyList(),
    /** Summary of the last verified progress, used to resume after an interruption. */
    val checkpoint: String = "",
    /** A real-effect action (send/pay/delete) has run -> after an interruption, do not blindly repeat it. */
    val mayHaveEffect: Boolean = false,
    /** Input for the next attempt (new strategy, the owner's answer). */
    val feedback: String = "",
    val updatedAt: Long = 0,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "goal" to goalId, "title" to title, "ins" to instruction, "deps" to dependsOn, "pri" to priority, "st" to state,
        "perm" to permissions.map { it.name }, "risk" to risk, "re" to retries, "max" to maxRetries, "exp" to expected, "act" to actual,
        "hist" to history.takeLast(20), "cp" to checkpoint, "fx" to mayHaveEffect, "fb" to feedback, "up" to updatedAt,
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): SubTask? = runCatching {
            fun s(k: String) = m[k]?.toString().orEmpty()
            fun n(k: String) = (m[k] as? Number)?.toLong() ?: 0L
            SubTask(
                s("id"), s("goal"), s("title"), s("ins"), (m["deps"] as? List<*>)?.map { it.toString() }.orEmpty(),
                runCatching { Priority.valueOf(s("pri")) }.getOrDefault(Priority.NORMAL),
                runCatching { TaskState.valueOf(s("st")) }.getOrDefault(TaskState.PENDING),
                (m["perm"] as? List<*>)?.mapNotNull { p -> runCatching { ActionKind.valueOf(p.toString()) }.getOrNull() }.orEmpty().toSet(),
                runCatching { Risk.valueOf(s("risk")) }.getOrDefault(Risk.LOW), n("re").toInt(), n("max").toInt().takeIf { it > 0 } ?: 2,
                s("exp"), s("act"), (m["hist"] as? List<*>)?.map { it.toString() }.orEmpty(), s("cp"), m["fx"] == true, s("fb"), n("up"),
            )
        }.getOrNull()
    }
}

/** Laporan human handoff (bagian 15). */
data class Handoff(
    val happened: String,
    val completed: List<String>,
    val failed: List<String>,
    val needed: String,
    val userAction: String,
) {
    fun text(): String = buildString {
        append("What happened: ").append(happened)
        if (completed.isNotEmpty()) append("\nAlready done: ").append(completed.joinToString("; "))
        if (failed.isNotEmpty()) append("\nGagal: ").append(failed.joinToString("; "))
        if (needed.isNotBlank()) append("\nWhat's needed: ").append(needed)
        if (userAction.isNotBlank()) append("\nWhat you need to do: ").append(userAction)
    }

    fun toMap() = mapOf("h" to happened, "c" to completed, "f" to failed, "n" to needed, "u" to userAction)

    companion object {
        fun fromMap(m: Map<String, Any?>?): Handoff? = m?.let {
            Handoff(it["h"]?.toString().orEmpty(), (it["c"] as? List<*>)?.map { x -> x.toString() }.orEmpty(),
                (it["f"] as? List<*>)?.map { x -> x.toString() }.orEmpty(), it["n"]?.toString().orEmpty(), it["u"]?.toString().orEmpty())
        }
    }
}

/** Goal (section 14): the main objective held throughout execution. */
data class Goal(
    val id: String,
    val objective: String,
    val source: String = "app",
    val priority: Priority = Priority.NORMAL,
    val deadline: Long? = null,
    val constraints: List<String> = emptyList(),
    val successCriteria: String = "",
    val state: TaskState = TaskState.PENDING,
    val tasks: List<SubTask> = emptyList(),
    val origin: Origin = Origin.USER,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val handoff: Handoff? = null,
    val result: String = "",
    /** Question currently waiting for the owner's answer. */
    val question: String = "",
) {
    val progress: Double get() = if (tasks.isEmpty()) 0.0 else tasks.count { it.state == TaskState.COMPLETED }.toDouble() / tasks.size

    fun task(id: String) = tasks.firstOrNull { it.id == id }
    fun withTask(t: SubTask) = copy(tasks = tasks.map { if (it.id == t.id) t else it })

    fun toMap(): Map<String, Any?> = mapOf(
        "id" to id, "obj" to objective, "src" to source, "pri" to priority, "dl" to deadline, "con" to constraints, "sc" to successCriteria,
        "st" to state, "tasks" to tasks.map { it.toMap() }, "org" to origin, "at" to createdAt, "up" to updatedAt,
        "ho" to handoff?.toMap(), "res" to result, "q" to question,
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(m: Map<String, Any?>): Goal? = runCatching {
            fun s(k: String) = m[k]?.toString().orEmpty()
            Goal(
                s("id"), s("obj"), s("src").ifBlank { "app" }, runCatching { Priority.valueOf(s("pri")) }.getOrDefault(Priority.NORMAL),
                (m["dl"] as? Number)?.toLong(), (m["con"] as? List<*>)?.map { it.toString() }.orEmpty(), s("sc"),
                runCatching { TaskState.valueOf(s("st")) }.getOrDefault(TaskState.PENDING),
                (m["tasks"] as? List<Map<String, Any?>>)?.mapNotNull { SubTask.fromMap(it) }.orEmpty(),
                runCatching { Origin.valueOf(s("org")) }.getOrDefault(Origin.USER),
                (m["at"] as? Number)?.toLong() ?: 0, (m["up"] as? Number)?.toLong() ?: 0,
                Handoff.fromMap(m["ho"] as? Map<String, Any?>), s("res"), s("q"),
            )
        }.getOrNull()
    }
}

/** Result of the agent executing one subtask (screen/tool). */
data class SubOutcome(val kind: Kind, val message: String, val verified: List<String> = emptyList(), val hadEffects: Boolean = false) {
    enum class Kind { DONE, FAILED, NEEDS_USER, NEEDS_APPROVAL, PAUSED, CANCELLED }
}

/** Restart-safe goal storage (section 2). I/O is injected so it can be tested. */
class GoalStore(private val read: () -> String?, private val write: (String) -> Unit, private val keep: Int = 150) {
    private val goals = LinkedHashMap<String, Goal>()
    private var counter = 0L

    init { load() }

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun load() {
        goals.clear()
        val raw = runCatching { read() }.getOrNull() ?: return
        val list = runCatching { MiniJson.parse(raw) as? List<Map<String, Any?>> }.getOrNull() ?: return
        list.mapNotNull { Goal.fromMap(it) }.forEach { goals[it.id] = it }
        counter = goals.keys.mapNotNull { it.removePrefix("g").toLongOrNull() }.maxOrNull() ?: 0
    }

    @Synchronized
    fun save() {
        // Keep unfinished goals + recent history (finished ones are pruned oldest first).
        val active = goals.values.filter { !it.state.terminal }
        val done = goals.values.filter { it.state.terminal }.sortedByDescending { it.updatedAt }.take(keep)
        val keepIds = (active + done).map { it.id }.toSet()
        goals.keys.retainAll(keepIds)
        runCatching { write(toJson(goals.values.map { it.toMap() })) }
    }

    @Synchronized fun nextId() = "g${++counter}"
    @Synchronized fun get(id: String) = goals[id]
    @Synchronized fun all(): List<Goal> = goals.values.sortedByDescending { it.createdAt }
    @Synchronized fun put(g: Goal) { goals[g.id] = g; save() }
    @Synchronized fun remove(id: String) { goals.remove(id); save() }
}

/** Planner: breaks a complex goal into subtasks + dependencies (section 1). */
class GoalPlanner(private val router: ModelRouter?) {
    companion object {
        private val multiStep = Regex("(?i)\\b(lalu|kemudian|setelah itu|setelahnya|terus|habis itu|abis itu|selanjutnya|and then|then|after that)\\b|;|\\n\\s*\\d+[.)]")
        /** Only clearly multi-stage goals are broken down, saving AI calls (free quota). */
        fun shouldDecompose(objective: String) = objective.length > 160 || multiStep.findAll(objective).count() >= 1

        const val SYSTEM = """You are a task planner for an agent that operates an Android phone.
Break the user's goal into 2-8 concrete, sequential subtasks. Each subtask must be doable on its own by the screen agent.
Reply with JSON ONLY:
{"success_criteria":"<when the goal counts as achieved>",
 "tasks":[{"id":"t1","title":"<short title>","instruction":"<complete command for the agent>","depends_on":[],"expected":"<checkable result>","actions":["READ|NAVIGATE|FILL|SEND|PURCHASE|DELETE|CONFIGURE|PUBLISH"]}]}
Rules: depends_on only contains ids of earlier subtasks. Don't add steps that weren't asked for. Don't split a task that is really one step. Keep message texts in the language the user wrote them in."""
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun plan(goal: Goal, clock: () -> Long = System::currentTimeMillis): Pair<List<SubTask>, String> {
        val single = listOf(SubTask("t1", goal.id, goal.objective.take(80), goal.objective, updatedAt = clock()))
        val r = router
        if (r == null || !shouldDecompose(goal.objective)) return single to goal.successCriteria
        val raw = runCatching {
            r.complete(ModelRequest(SYSTEM.trim(), task = ModelTask.REASONING, user = "Tujuan: ${goal.objective}" +
                (if (goal.constraints.isNotEmpty()) "\nBatasan: " + goal.constraints.joinToString("; ") else "")))
        }.getOrNull() ?: return single to goal.successCriteria
        return parse(raw, goal, clock()) ?: (single to goal.successCriteria)
    }

    @Suppress("UNCHECKED_CAST")
    fun parse(raw: String, goal: Goal, now: Long): Pair<List<SubTask>, String>? {
        val m = runCatching { MiniJson.obj(raw) }.getOrNull() ?: return null
        val list = (m["tasks"] as? List<Map<String, Any?>>)?.take(8) ?: return null
        val seen = mutableSetOf<String>()
        val tasks = list.mapIndexedNotNull { i, t ->
            val ins = t["instruction"]?.toString()?.trim().orEmpty()
            if (ins.isBlank()) return@mapIndexedNotNull null
            var id = t["id"]?.toString()?.trim().orEmpty().ifBlank { "t${i + 1}" }
            if (!seen.add(id)) id = "t${i + 1}_$i".also { seen.add(it) }
            val perms = (t["actions"] as? List<*>)?.mapNotNull { a -> runCatching { ActionKind.valueOf(a.toString().uppercase()) }.getOrNull() }.orEmpty().toSet()
            SubTask(id, goal.id, t["title"]?.toString()?.take(80).orEmpty().ifBlank { ins.take(60) }, ins,
                (t["depends_on"] as? List<*>)?.map { it.toString() }.orEmpty(), goal.priority, permissions = perms,
                risk = when { ActionKind.PURCHASE in perms -> Risk.CRITICAL; ActionKind.DELETE in perms -> Risk.HIGH
                    perms.any { it in setOf(ActionKind.SEND, ActionKind.PUBLISH, ActionKind.CONFIGURE) } -> Risk.MEDIUM; else -> Risk.LOW },
                expected = t["expected"]?.toString().orEmpty(), updatedAt = now)
        }
        if (tasks.isEmpty()) return null
        return sanitize(tasks) to (m["success_criteria"]?.toString().orEmpty().ifBlank { goal.successCriteria })
    }

    /** Drop dependencies on unknown ids / later subtasks, so the graph is guaranteed acyclic. */
    fun sanitize(tasks: List<SubTask>): List<SubTask> {
        val order = tasks.mapIndexed { i, t -> t.id to i }.toMap()
        return tasks.mapIndexed { i, t -> t.copy(dependsOn = t.dependsOn.filter { d -> (order[d] ?: Int.MAX_VALUE) < i }.distinct()) }
    }
}

/** Keputusan pemulihan setelah restart (bagian 2). */
enum class RecoveryAction { RESUME, WAIT_APPROVAL, RETRY_LATER, CANCEL, NONE }
data class RecoveryDecision(val goalId: String, val action: RecoveryAction, val reason: String)

/**
 * Autonomous Execution Engine (section 1): runs a goal from start to finish: plan, dependency order,
 * verification of every subtask, retry + change of strategy, stall detection, pause when a human is needed, and resume from a checkpoint.
 * One phone = one screen, so subtasks run sequentially by dependency and priority.
 */
class GoalEngine(
    val store: GoalStore,
    private val planner: GoalPlanner,
    private val execute: suspend (Goal, SubTask) -> SubOutcome,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onChange: (Goal) -> Unit = {},
) {
    private val transient = Regex("(?i)(internet|offline|jaringan|network|timeout|waktu habis|429|limit|kuota|gagal dihubungi|tidak ada penyedia|unavailable|503|502)")

    fun create(objective: String, source: String = "app", priority: Priority = Priority.NORMAL, deadline: Long? = null,
               constraints: List<String> = emptyList(), origin: Origin = Origin.USER): Goal {
        val now = clock()
        val g = Goal(store.nextId(), objective.trim(), source, priority, deadline, constraints, state = TaskState.PENDING, origin = origin,
            createdAt = now, updatedAt = now)
        save(g); return g
    }

    private fun save(g: Goal): Goal { val u = g.copy(updatedAt = clock()); store.put(u); onChange(u); return u }

    private fun log(t: SubTask, msg: String) = t.copy(history = (t.history + "${clock()}|$msg").takeLast(20), updatedAt = clock())

    /** Subtasks ready to run: all their dependencies are done. */
    fun ready(g: Goal): List<SubTask> = g.tasks.filter { t ->
        (t.state == TaskState.PENDING || t.state == TaskState.PAUSED || t.state == TaskState.WAITING && t.feedback.isNotBlank()) &&
            t.dependsOn.all { d -> g.task(d)?.state == TaskState.COMPLETED }
    }.sortedWith(compareByDescending<SubTask> { it.priority }.thenBy { g.tasks.indexOf(it) })

    suspend fun run(goalId: String): Goal {
        var g = store.get(goalId) ?: error("Goal $goalId not found")
        if (g.state.terminal) return g
        if (g.tasks.isEmpty()) {
            g = save(g.copy(state = TaskState.PLANNING))
            val (tasks, criteria) = planner.plan(g, clock)
            g = save(g.copy(tasks = tasks, successCriteria = criteria))
        }
        g = save(g.copy(state = TaskState.RUNNING, question = "", handoff = null))
        while (true) {
            g = store.get(goalId) ?: return g
            if (g.state == TaskState.CANCELLED) return g
            // A dependency failed -> its downstream subtasks cannot run.
            val failedIds = g.tasks.filter { it.state == TaskState.FAILED || it.state == TaskState.CANCELLED }.map { it.id }.toSet()
            g.tasks.filter { !it.state.terminal && it.dependsOn.any { d -> d in failedIds } }.forEach { b ->
                g = g.withTask(log(b.copy(state = TaskState.CANCELLED, actual = "Cancelled: a required subtask failed"), "blocked"))
            }
            val next = ready(g).firstOrNull()
            if (next == null) return finishOrWait(g)

            var t = log(next.copy(state = TaskState.RUNNING), "start#${next.retries}")
            g = save(g.copy(state = TaskState.RUNNING).withTask(t))
            val out = try { execute(g, t) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    store.get(goalId)?.let { cur -> cur.task(t.id)?.let { ct -> save(cur.copy(state = TaskState.PAUSED).withTask(log(ct.copy(state = TaskState.PAUSED), "interrupted"))) } }
                    throw e
                }
                SubOutcome(SubOutcome.Kind.FAILED, "Error: ${e.message ?: e.javaClass.simpleName}")
            }
            g = store.get(goalId) ?: return g
            t = g.task(t.id) ?: return g
            val cp = (out.verified.takeLast(6).joinToString("; ")).ifBlank { t.checkpoint }
            t = t.copy(checkpoint = cp, mayHaveEffect = t.mayHaveEffect || out.hadEffects)
            when (out.kind) {
                SubOutcome.Kind.DONE -> g = save(g.withTask(log(t.copy(state = TaskState.COMPLETED, actual = out.message, feedback = ""), "done")))
                SubOutcome.Kind.FAILED -> {
                    val prevFails = t.history.filter { it.substringAfter('|').startsWith("fail:") }.map { it.substringAfter("fail:") }
                    val stuck = prevFails.count { it == out.message.take(120) } >= 1 // failing for the same reason = the strategy has not changed
                    t = log(t, "fail:" + out.message.take(120))
                    if (Regex("(?i)tidak pasti|uncertain|unknown").containsMatchIn(out.message) && t.mayHaveEffect) {
                        // A real effect may already have happened: do not retry automatically (section 18), ask the owner.
                        g = save(g.copy(state = TaskState.REQUIRES_APPROVAL).withTask(t.copy(state = TaskState.REQUIRES_APPROVAL, actual = out.message)))
                        return save(g.copy(handoff = handoff(g, "Action \"${t.title}\" may have happened but isn't verified yet.",
                            "Check whether that action already succeeded", "Check the screen/app, then approve continuing (without repeating) or cancel.")))
                    }
                    val canRetry = t.retries < t.maxRetries && !stuck
                    g = if (canRetry) {
                        val strategy = if (transient.containsMatchIn(out.message)) "Temporary glitch (${out.message.take(100)}). Retry the same step after making sure the screen is ready."
                            else "The previous attempt failed: ${out.message.take(160)}. Use a DIFFERENT STRATEGY (e.g. via the search field, another menu, scrolling, or a device tool). " +
                                (if (t.checkpoint.isNotBlank()) "Already verified: ${t.checkpoint}. Don't repeat effectful steps that already succeeded." else "")
                        save(g.withTask(t.copy(state = TaskState.PENDING, retries = t.retries + 1, feedback = strategy)))
                    } else save(g.withTask(t.copy(state = TaskState.FAILED, actual = out.message + if (stuck) " (stuck: same cause repeating)" else "")))
                }
                SubOutcome.Kind.NEEDS_USER -> {
                    g = save(g.copy(state = TaskState.WAITING, question = out.message).withTask(log(t.copy(state = TaskState.WAITING, actual = out.message, feedback = ""), "ask")))
                    return save(g.copy(handoff = handoff(g, "Needs information from you to continue.", out.message, "Answer the question so the task continues from this point.")))
                }
                SubOutcome.Kind.NEEDS_APPROVAL -> {
                    g = save(g.copy(state = TaskState.REQUIRES_APPROVAL).withTask(log(t.copy(state = TaskState.REQUIRES_APPROVAL, actual = out.message), "approval")))
                    return save(g.copy(handoff = handoff(g, out.message, "Persetujuanmu", "Approve or reject, then the task continues.")))
                }
                SubOutcome.Kind.PAUSED -> return save(g.copy(state = TaskState.PAUSED).withTask(log(t.copy(state = TaskState.PAUSED), "paused")))
                SubOutcome.Kind.CANCELLED -> return save(g.copy(state = TaskState.CANCELLED, result = out.message).withTask(log(t.copy(state = TaskState.CANCELLED), "cancel")))
            }
        }
    }

    private fun finishOrWait(g0: Goal): Goal {
        val g = g0
        return when {
            g.tasks.isNotEmpty() && g.tasks.all { it.state == TaskState.COMPLETED } ->
                save(g.copy(state = TaskState.COMPLETED, result = g.tasks.last().actual.ifBlank { "Done" }, handoff = null, question = ""))
            g.tasks.any { it.state == TaskState.FAILED } -> {
                val f = g.tasks.first { it.state == TaskState.FAILED }
                save(g.copy(state = TaskState.FAILED, result = f.actual,
                    handoff = handoff(g, "Subtask \"${f.title}\" failed after ${f.retries + 1} attempts: ${f.actual.take(200)}", "",
                        "Check the related screen/account, then tap Retry or give an extra hint.")))
            }
            g.tasks.any { it.state == TaskState.REQUIRES_APPROVAL } -> save(g.copy(state = TaskState.REQUIRES_APPROVAL))
            g.tasks.any { it.state == TaskState.WAITING } -> save(g.copy(state = TaskState.WAITING))
            g.tasks.any { it.state == TaskState.PAUSED } -> save(g.copy(state = TaskState.PAUSED))
            else -> save(g.copy(state = TaskState.CANCELLED, result = "No subtask can run"))
        }
    }

    fun handoff(g: Goal, happened: String, needed: String, action: String) = Handoff(
        happened, g.tasks.filter { it.state == TaskState.COMPLETED }.map { it.title },
        g.tasks.filter { it.state == TaskState.FAILED }.map { "${it.title}: ${it.actual.take(100)}" }, needed, action,
    )

    /** The owner's answer -> the waiting subtask resumes from the existing state (does not restart from scratch). */
    fun answer(goalId: String, text: String): Goal? {
        val g = store.get(goalId) ?: return null
        val t = g.tasks.firstOrNull { it.state == TaskState.WAITING } ?: return null
        return save(g.copy(state = TaskState.PENDING, question = "", handoff = null)
            .withTask(log(t.copy(state = TaskState.PENDING, feedback = "Owner's answer to \"${g.question.take(160)}\": $text"), "answer")))
    }

    fun approve(goalId: String, ok: Boolean): Goal? {
        val g = store.get(goalId) ?: return null
        val t = g.tasks.firstOrNull { it.state == TaskState.REQUIRES_APPROVAL } ?: return null
        return if (ok) save(g.copy(state = TaskState.PENDING, handoff = null)
            .withTask(log(t.copy(state = TaskState.PENDING, feedback = "The owner approved continuing. Check the screen first: if the action already happened, don't repeat it."), "approved")))
        else save(g.copy(state = TaskState.CANCELLED, result = "Rejected by owner").withTask(log(t.copy(state = TaskState.CANCELLED), "denied")))
    }

    fun retry(goalId: String, hint: String = ""): Goal? {
        val g = store.get(goalId) ?: return null
        if (g.state == TaskState.COMPLETED) return g
        val tasks = g.tasks.map { if (it.state == TaskState.FAILED || it.state == TaskState.CANCELLED) it.copy(state = TaskState.PENDING, retries = 0,
            feedback = listOf(it.feedback, hint.takeIf { h -> h.isNotBlank() }?.let { h -> "Owner's hint: $h" }.orEmpty()).filter { x -> x.isNotBlank() }.joinToString(" ")) else it }
        return save(g.copy(state = TaskState.PENDING, tasks = tasks, handoff = null, result = ""))
    }

    fun cancel(goalId: String, why: String = "Cancelled by owner"): Goal? {
        val g = store.get(goalId) ?: return null
        return save(g.copy(state = TaskState.CANCELLED, result = why, tasks = g.tasks.map { if (it.state.terminal) it else it.copy(state = TaskState.CANCELLED) }))
    }

    /**
     * After an app/phone restart (section 2): decide the fate of every unfinished goal.
     * Actions that may already have had a real effect are NOT retried automatically; they wait for approval.
     */
    fun recover(online: Boolean = true): List<RecoveryDecision> {
        val now = clock()
        val out = mutableListOf<RecoveryDecision>()
        for (g0 in store.all().filter { !it.state.terminal }) {
            var g = g0
            if (g.deadline != null && g.deadline < now) {
                cancel(g.id, "Deadline passed while the phone was off"); out += RecoveryDecision(g.id, RecoveryAction.CANCEL, "deadline passed"); continue
            }
            val interrupted = g.tasks.filter { it.state == TaskState.RUNNING || it.state == TaskState.PLANNING }
            interrupted.forEach { t ->
                g = g.withTask(log(if (t.mayHaveEffect) t.copy(state = TaskState.REQUIRES_APPROVAL, actual = "Interrupted after an action with real effects — check the result before retrying")
                    else t.copy(state = TaskState.PENDING, feedback = "The task was interrupted (app/phone stopped). Continue from the current screen state." +
                        (if (t.checkpoint.isNotBlank()) " Already verified: ${t.checkpoint}." else "")), "recovered"))
            }
            val lastFail = g.tasks.flatMap { it.history }.lastOrNull { it.substringAfter('|').startsWith("fail:") }.orEmpty()
            val decision = when {
                g.tasks.any { it.state == TaskState.REQUIRES_APPROVAL } || g.state == TaskState.REQUIRES_APPROVAL ->
                    RecoveryDecision(g.id, RecoveryAction.WAIT_APPROVAL, "An effectful action may already have happened; needs approval")
                g.state == TaskState.WAITING -> RecoveryDecision(g.id, RecoveryAction.WAIT_APPROVAL, "Waiting for your answer")
                !online || transient.containsMatchIn(lastFail) -> RecoveryDecision(g.id, RecoveryAction.RETRY_LATER, "Waiting for internet/AI brain to recover")
                else -> RecoveryDecision(g.id, RecoveryAction.RESUME, "Resumed from checkpoint")
            }
            val newState = when (decision.action) {
                RecoveryAction.WAIT_APPROVAL -> if (g.state == TaskState.WAITING) TaskState.WAITING else TaskState.REQUIRES_APPROVAL
                RecoveryAction.RETRY_LATER -> TaskState.WAITING
                else -> TaskState.PENDING
            }
            save(g.copy(state = newState, handoff = if (decision.action == RecoveryAction.WAIT_APPROVAL && g.handoff == null)
                handoff(g, "Task interrupted because the app/phone stopped.", decision.reason, "Open Activity → approve continuing or cancel.") else g.handoff))
            out += decision
        }
        return out
    }
}
