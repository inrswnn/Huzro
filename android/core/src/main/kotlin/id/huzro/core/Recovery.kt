package id.huzro.core

/** Components monitored by the watchdog. */
enum class Component(val label: String) {
    ACCESSIBILITY("Accessibility service"), NETWORK("Internet"), MODEL("AI brain"), SHIZUKU("Shizuku"),
    TELEGRAM("Bot Telegram"), VPS("Koneksi VPS"), UI("App display"), TASK("Task execution"),
}

enum class Remedy(val label: String) {
    RETRY("Retry"), WAIT("Wait a moment"), CHANGE_STRATEGY("Change strategy"), RESTART_COMPONENT("Restart component"),
    RESTORE_CHECKPOINT("Restore from checkpoint"), ASK_HUMAN("Ask the owner for help"), NONE("Sehat"),
}

data class Health(val component: Component, val ok: Boolean, val failures: Int, val lastError: String, val since: Long, val restarts: Int)

/**
 * Self-Healing (section 12): detects repeated failures, loops, network/API drops and invalid UI,
 * then chooses tiered recovery: retry -> wait -> change strategy -> restart -> restore -> ask for help.
 */
class RecoverySystem(private val clock: () -> Long = System::currentTimeMillis) {
    private val state = LinkedHashMap<Component, Health>()
    private val loopSig = ArrayDeque<String>()

    @Synchronized
    fun ok(c: Component) { val h = state[c]; state[c] = Health(c, true, 0, "", clock(), h?.restarts ?: 0) }

    /** Record a failure and get the suggested recovery. */
    @Synchronized
    fun fail(c: Component, error: String): Remedy {
        val h = state[c]
        val n = (if (h?.ok == false) h.failures else 0) + 1
        val restarts = h?.restarts ?: 0
        state[c] = Health(c, false, n, error.take(200), if (h?.ok == false) h.since else clock(), restarts)
        return remedyFor(c, n, restarts)
    }

    @Synchronized fun restarted(c: Component) { state[c]?.let { state[c] = it.copy(restarts = it.restarts + 1) } }

    fun remedyFor(c: Component, failures: Int, restarts: Int): Remedy = when (c) {
        Component.NETWORK -> if (failures <= 1) Remedy.WAIT else if (failures < 6) Remedy.WAIT else Remedy.ASK_HUMAN
        Component.MODEL -> when { failures <= 1 -> Remedy.RETRY; failures <= 3 -> Remedy.WAIT; else -> Remedy.ASK_HUMAN }
        Component.ACCESSIBILITY, Component.SHIZUKU, Component.TELEGRAM, Component.VPS ->
            if (restarts < 3 && failures >= 1) Remedy.RESTART_COMPONENT else Remedy.ASK_HUMAN
        Component.UI -> when { failures <= 1 -> Remedy.RETRY; failures == 2 -> Remedy.CHANGE_STRATEGY; else -> Remedy.RESTORE_CHECKPOINT }
        Component.TASK -> when { failures <= 1 -> Remedy.RETRY; failures == 2 -> Remedy.CHANGE_STRATEGY; failures == 3 -> Remedy.RESTORE_CHECKPOINT; else -> Remedy.ASK_HUMAN }
    }

    /**
     * Infinite-loop detection: an action+screen signature repeating >= [repeat] times within the recent window.
     */
    @Synchronized
    fun loopDetected(signature: String, window: Int = 8, repeat: Int = 3): Boolean {
        loopSig.addLast(signature); while (loopSig.size > window) loopSig.removeFirst()
        return loopSig.count { it == signature } >= repeat
    }

    @Synchronized fun resetLoop() = loopSig.clear()
    @Synchronized fun report(): List<Health> = Component.values().map { state[it] ?: Health(it, true, 0, "", 0, 0) }
    @Synchronized fun unhealthy() = state.values.filter { !it.ok }
}

// ===================================================================== proactive
data class Suggestion(val id: String, val title: String, val detail: String, val task: String, val priority: Priority, val readOnly: Boolean)

enum class ProactiveAct { DO_IT, SUGGEST, ASK, HOLD }

/**
 * Proactive Intelligence (section 13): finds useful situations (important neglected goals, approaching deadlines,
 * imminent calendar events, recurring habits) and acts ACCORDING TO the autonomy mode. The owner always stays in control.
 */
object ProactiveEngine {
    fun scan(goals: List<Goal>, now: Long, calendarSoon: List<Pair<String, Long>> = emptyList(), routines: List<TwinInsight> = emptyList()): List<Suggestion> {
        val out = mutableListOf<Suggestion>()
        goals.filter { !it.state.terminal }.forEach { g ->
            val stalledH = (now - g.updatedAt) / 3_600_000
            g.deadline?.let { dl ->
                val leftMin = (dl - now) / 60_000
                if (leftMin in 0..(24 * 60)) out += Suggestion("dl-${g.id}", "Deadline approaching: ${g.objective.take(60)}",
                    "${if (leftMin >= 60) "${leftMin / 60} h" else "$leftMin min"} left, progress ${(g.progress * 100).toInt()}%", "", if (leftMin <= 60) Priority.URGENT else Priority.HIGH, false)
            }
            if ((g.state == TaskState.WAITING || g.state == TaskState.REQUIRES_APPROVAL) && stalledH >= 2)
                out += Suggestion("wait-${g.id}", "A task is waiting for you", g.question.ifBlank { g.handoff?.needed ?: g.objective }.take(140), "", Priority.HIGH, true)
            if (g.state == TaskState.PAUSED && stalledH >= 1)
                out += Suggestion("paused-${g.id}", "Task on hold: ${g.objective.take(60)}", "Paused ${stalledH} h ago", g.objective, g.priority, false)
        }
        calendarSoon.filter { (_, at) -> at - now in 0..(60 * 60_000L) }.forEach { (title, at) ->
            out += Suggestion("cal-${title.hashCode()}-$at", "Segera: $title", "Starts in ${(at - now) / 60_000} min", "", Priority.HIGH, true)
        }
        routines.filter { it.kind == InsightKind.ROUTINE && it.status == InsightStatus.ACCEPTED && !it.autoRun && it.evidence >= 3 }.take(3).forEach { r ->
            out += Suggestion("rt-${r.id}", "Kebiasaanmu: ${r.text.take(60)}", "Observed ${r.evidence}×. Run it automatically?", r.meta["task"].orEmpty(), Priority.LOW, false)
        }
        return out.distinctBy { it.id }.sortedByDescending { it.priority }
    }

    /** Respect the autonomy mode: Auto only does safe things on its own (read only); the rest are suggestions/questions. */
    fun act(s: Suggestion, autonomy: Autonomy, ctx: ContextSnapshot): ProactiveAct = when {
        !ContextAwareness.mayInterrupt(s.priority, ctx) -> ProactiveAct.HOLD
        s.task.isBlank() -> ProactiveAct.SUGGEST
        autonomy == Autonomy.AUTO && s.readOnly -> ProactiveAct.DO_IT
        autonomy == Autonomy.PERMISSION -> ProactiveAct.ASK
        else -> ProactiveAct.SUGGEST
    }
}

// ===================================================================== conditional schedules
/** Schedule conditions (section 19): "resume when the internet is back", "while charging", "notify when task X is done". */
enum class ConditionKind(val label: String) {
    NONE("No condition"), ONLINE("When internet is available"), CHARGING("While charging"), BATTERY_ABOVE("When battery is above"),
    IDLE("When the phone is idle"), AFTER_GOAL("After another task finishes"),
}

data class Condition(val kind: ConditionKind = ConditionKind.NONE, val value: String = "") {
    fun met(online: Boolean, charging: Boolean, battery: Int?, idleMin: Long, goalState: (String) -> TaskState?): Boolean = when (kind) {
        ConditionKind.NONE -> true
        ConditionKind.ONLINE -> online
        ConditionKind.CHARGING -> charging
        ConditionKind.BATTERY_ABOVE -> (battery ?: 0) > (value.toIntOrNull() ?: 50)
        ConditionKind.IDLE -> idleMin >= (value.toLongOrNull() ?: 5)
        ConditionKind.AFTER_GOAL -> goalState(value)?.terminal == true
    }

    fun describe() = when (kind) {
        ConditionKind.BATTERY_ABOVE -> "${kind.label} ${value.ifBlank { "50" }}%"
        ConditionKind.IDLE -> "${kind.label} ${value.ifBlank { "5" }} min"
        ConditionKind.AFTER_GOAL -> "${kind.label} (#$value)"
        else -> kind.label
    }

    companion object {
        private val online = Regex("(?i)(internet|online|sinyal|jaringan)\\s*(kembali|nyala|ada|tersedia|pulih|back|available)|\\b(when|while|once) (the )?(phone is )?(internet|online)|\\bsaat online\\b|^\\s*online\\s*$")
        private val charging = Regex("(?i)(saat|ketika|waktu|kalau)\\s*(di)?cas|mengisi daya|charging|dicharge|plugged in")
        private val idle = Regex("(?i)(saat|ketika|kalau)\\s*(hp )?(nganggur|tidak dipakai|idle|menganggur)|\\b(when|while) (the )?(phone is )?(idle|not in use)|\\bphone idle\\b")
        private val battery = Regex("(?i)(?:baterai|battery)\\s*(di ?atas|>|lebih dari|above|over|more than)\\s*(\\d{1,3})")

        /** Recognise conditions from the owner's sentence. */
        fun parse(text: String): Condition = when {
            online.containsMatchIn(text) -> Condition(ConditionKind.ONLINE)
            charging.containsMatchIn(text) -> Condition(ConditionKind.CHARGING)
            idle.containsMatchIn(text) -> Condition(ConditionKind.IDLE)
            battery.containsMatchIn(text) -> Condition(ConditionKind.BATTERY_ABOVE, battery.find(text)!!.groupValues[2])
            else -> Condition()
        }
    }
}
