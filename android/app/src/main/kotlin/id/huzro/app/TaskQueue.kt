package id.huzro.app

import id.huzro.core.EventKind
import id.huzro.core.EventSource
import id.huzro.core.Origin
import id.huzro.core.TaskStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Single task queue for every source: app, Telegram, VPS, routines, autopilot, skills.
 * One task runs at a time (the phone has only one screen).
 */
object TaskQueue {
    /** remoteId = task number on the VPS server (0 if not from the VPS). */
    data class Task(val id: Int, val goal: String, val source: String, val origin: Origin = Origin.USER, val fastPath: Boolean = true,
                    val remoteId: Long = 0)
    data class Done(val task: Task, val ok: Boolean, val message: String, val at: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val channel = Channel<Task>(Channel.UNLIMITED)
    private val waiting = mutableListOf<Task>()
    private val ids = AtomicInteger(0)
    private var consumer: Job? = null
    @Volatile private var currentJob: Job? = null

    val current = MutableStateFlow<Task?>(null)
    val status = MutableStateFlow("")
    val history = MutableStateFlow<List<Done>>(emptyList())
    /** Report receivers (Telegram, VPS). */
    val reporters = CopyOnWriteArrayList<(String) -> Unit>()
    /** Task lifecycle listener: (task, "running"|"done"|"failed"|"cancelled", message). */
    val lifecycle = CopyOnWriteArrayList<(Task, String, String) -> Unit>()

    private fun emit(t: Task, state: String, msg: String) = lifecycle.forEach { runCatching { it(t, state, msg) } }

    /** The only gateway for agent state for the overlay/Home. After done/failed, it returns to STANDBY automatically. */
    @Volatile private var phaseGen = 0
    fun setPhase(phase: String, detail: String = "") {
        val gen = ++phaseGen
        HuzroApp.instance.agentState.value = AgentState(phase, detail)
        if (phase == "COMPLETED" || phase == "ERROR" || phase == "STOPPED") scope.launch {
            delay(if (phase == "COMPLETED") 4500 else 6000)
            if (gen == phaseGen && current.value == null) HuzroApp.instance.agentState.value = AgentState("IDLE", "")
        }
    }

    /** true while the agent controls the screen; the recorder marks actions as AGENT. */
    @Volatile var agentRunning = false
        private set

    fun busy() = current.value != null || synchronized(waiting) { waiting.isNotEmpty() }
    fun queueSize() = synchronized(waiting) { waiting.size }

    fun start() {
        if (consumer != null) return
        consumer = scope.launch {
            for (t in channel) {
                synchronized(waiting) { waiting.remove(t) }
                current.value = t
                val job = launch { run(t) }
                currentJob = job
                job.join()
                current.value = null; currentJob = null; status.value = ""
                // Safeguard: whatever the path, never leave the orb "working/thinking" after a task ends.
                val ph = HuzroApp.instance.agentState.value.phase
                if (ph != "COMPLETED" && ph != "ERROR" && ph != "STOPPED" && ph != "IDLE") setPhase("IDLE")
            }
        }
    }

    /** "ajari: ..." (teach), "ingat: ..." (remember), "lupakan: ..." (forget) from the owner go straight to memory (not queued). null = not a lesson. */
    fun teach(text: String, origin: Origin = Origin.USER): String? {
        if (origin != Origin.USER) return null // other people's messages must not be able to teach the agent
        val l = id.huzro.core.Lessons.parse(text) ?: return null
        val app = HuzroApp.instance
        val msg = id.huzro.core.Lessons.apply(app.memory, l)
        app.saveMemory()
        TwinRecorder.log(EventKind.NOTE, EventSource.USER, "", "lesson", msg.take(300), mapOf("source" to "teach"))
        AppLog.i("$msg")
        return "$msg"
    }

    fun submit(goal: String, source: String, origin: Origin = Origin.USER, fastPath: Boolean = true, remoteId: Long = 0): Task {
        start()
        val t = Task(ids.incrementAndGet(), goal.trim(), source, origin, fastPath, remoteId)
        synchronized(waiting) { waiting += t }
        channel.trySend(t)
        AppLog.i("Task #${t.id} queued ($source): ${t.goal.take(120)}")
        return t
    }

    /** Stop the running task and clear the queue. */
    fun stop(): String {
        val dropped: List<Task>
        synchronized(waiting) { dropped = waiting.toList(); waiting.clear() }
        val n = dropped.size
        dropped.forEach { emit(it, "cancelled", "Queue cleared (STOP)") }
        while (channel.tryReceive().isSuccess) { /* buang */ }
        val app = HuzroApp.instance
        Autopilot.clear()
        app.control.stop()
        val had = currentJob != null
        if (had) setPhase("STOPPED", "Stopped") else setPhase("IDLE")
        scope.launch { delay(4000); currentJob?.cancel() } // give the loop time to stop cleanly
        AppLog.w("STOP: ${if (had) "task stopped" else "no task"}, $n queued cleared")
        return "${if (had) "Task stopped." else "No task running."} Queue cleared: $n"
    }

    fun report(msg: String) {
        AppLog.i(msg)
        reporters.forEach { runCatching { it(msg) } }
    }

    private fun finish(t: Task, ok: Boolean, msg: String) {
        if (HuzroApp.instance.agentState.value.phase != "STOPPED") setPhase(if (ok) "COMPLETED" else "ERROR", msg.take(200))
        emit(t, if (ok) "done" else "failed", msg.take(1500))
        runCatching { Engines.onTaskFinished(t.goal, ok, msg) }
        history.value = (listOf(Done(t, ok, msg, System.currentTimeMillis())) + history.value).take(30)
        TwinRecorder.log(EventKind.TASK, EventSource.AGENT, "", t.goal.take(200), (if (ok) "SUCCEEDED: " else "FAILED: ") + msg.take(300),
            mapOf("source" to t.source))
        report((if (ok) "Done" else "Failed") + " #${t.id} " + msg.take(1500))
    }

    private suspend fun run(t: Task) {
        val app = HuzroApp.instance
        val svc = HuzroAccessibilityService.instance
        agentRunning = true
        svc?.setKeepScreenOn(true)
        try {
            emit(t, "running", "")
            setPhase("THINKING", t.goal.take(120))
            report("Start #${t.id}: ${t.goal.take(300)}")
            teach(t.goal, t.origin)?.let { finish(t, !it.contains("Not saved") && !it.contains("No memory"), it); return }
            if (t.origin == Origin.USER) LifeSurface.handle(app, t.goal)?.let { finish(t, true, it); return }
            if (svc != null) {
                val w = svc.wakeAndUnlock()
                if (w != null) { finish(t, false, w); return }
            }
            if (t.goal.startsWith("skill:")) {
                val name = t.goal.removePrefix("skill:").substringBefore('|')
                val skill = Skills.find(app, name) ?: run { finish(t, false, "Skill '$name' not found"); return }
                if (Engines.skillMetas()[name]?.stage == id.huzro.core.SkillStage.DISABLED) { finish(t, false, "Skill '$name' is disabled in Agents → Skills"); return }
                val res = runCatching { SkillRunner(app).run(skill, t.goal.substringAfter('|', "")) }
                Engines.skillRan(name, res.isSuccess, res.exceptionOrNull()?.message.orEmpty())
                finish(t, res.isSuccess, res.getOrElse { it.message ?: "failed" }); return
            }
            if (t.fastPath) FastPath.handle(app, t.goal)?.let { finish(t, true, it); return }
            if (t.origin == Origin.USER && app.prefs().getBoolean("fast_lane", true)) QuickActions.handle(app, t.goal)?.let { finish(t, true, it); return }
            if (svc == null) { finish(t, false, "Huzro accessibility service is not active."); return }
            if (!ProviderCatalog.hasUsable(app)) { finish(t, false, "No AI brain active yet. Add one in Agents → AI brain (paste an API key, then Test)."); return }
            if (svc.currentPackage() == app.packageName) { svc.home(); svc.awaitSettle(maxMs = 900) } // start from a neutral screen

            // Multi-step goal ("...lalu...", "setelah itu...", i.e. "then") -> Goal Engine: plan, dependencies, retry, checkpoints, handoff.
            if (t.goal.startsWith("goal:")) {
                val (ok, msg) = Engines.runGoal("", t.source, t.origin, existingId = t.goal.removePrefix("goal:").trim())
                finish(t, ok, msg); return
            }
            if (t.origin == Origin.USER && app.prefs().getBoolean("goal_engine", true) && id.huzro.core.GoalPlanner.shouldDecompose(t.goal)) {
                val (ok, msg) = Engines.runGoal(t.goal, t.source, t.origin)
                finish(t, ok, msg); return
            }
            var goal = t.goal
            var asked = 0
            while (true) {
                val outcome = AgentRunner(app).run(goal, t.origin, simple = FastPath.isSimple(goal)) { s -> status.value = s }
                when (outcome) {
                    is AgentRunner.Outcome.Clarify -> {
                        if (asked++ >= 2) { finish(t, false, "Still need an answer: ${outcome.question}"); return }
                        report("#${t.id} ${outcome.question}")
                        val ans = UserAsk.ask(outcome.question)
                        if (ans.isNullOrBlank()) { finish(t, false, "Question unanswered: ${outcome.question}"); return }
                        goal = "$goal\nOwner's answer to \"${outcome.question}\": $ans"
                    }
                    is AgentRunner.Outcome.Error -> { finish(t, false, outcome.message); return }
                    is AgentRunner.Outcome.Done -> {
                        val ok = outcome.result.status == TaskStatus.COMPLETED
                        if (ok) { TwinBrain.recordProcedure(app, t.goal, outcome.steps); Engines.proposeSkill(t.goal, outcome.steps) }
                        if (outcome.result.status == TaskStatus.NEEDS_USER && asked < 2 && t.source != "autopilot") {
                            asked++
                            report("#${t.id} ${outcome.result.message}")
                            val ans = UserAsk.ask(outcome.result.message)
                            if (!ans.isNullOrBlank()) { goal = "$goal\nOwner's answer: $ans"; continue }
                        }
                        finish(t, ok, "${outcome.result.status}: ${outcome.result.message}")
                        return
                    }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) { finish(t, false, "Stopped"); throw e }
            AppLog.e("Task #${t.id} error", e); finish(t, false, "Error: ${e.message}")
        } finally {
            agentRunning = false
            if (!app.prefs().getBoolean("keep_screen_on", false)) HuzroAccessibilityService.instance?.setKeepScreenOn(false)
        }
    }
}
