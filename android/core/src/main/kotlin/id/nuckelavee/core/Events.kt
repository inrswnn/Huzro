package id.nuckelavee.core

import java.util.concurrent.CopyOnWriteArrayList

/** Jenis kejadian yang bisa ditanggapi tanpa perintah langsung (bagian 3). */
enum class EventType(val label: String) {
    MESSAGE("New message"), NOTIFICATION("Notification"), VOICE_MESSAGE("Voice message"), INCOMING_CALL("Incoming call"),
    TASK_COMPLETED("Task done"), TASK_FAILED("Task failed"), APP_CRASH("App crash"), NETWORK_CHANGE("Network changed"),
    BATTERY_CHANGE("Battery changed"), CALENDAR_EVENT("Calendar event"), SCHEDULED("Schedule"), NEW_FILE("New file"),
    USER_ACTIVITY("User activity"), SYSTEM_INTERRUPTION("System disruption"),
}

data class AgentEvent(
    val id: String,
    val type: EventType,
    val at: Long,
    /** Paket aplikasi asal, bila ada. */
    val source: String = "",
    val title: String = "",
    val text: String = "",
    val data: Map<String, String> = emptyMap(),
)

/** Ringkasan konteks saat ini (bagian 8). */
data class ContextSnapshot(
    val now: Long,
    val foregroundApp: String = "",
    val situation: Situation = Situation.NORMAL,
    val online: Boolean = true,
    val batteryPct: Int? = null,
    val charging: Boolean? = null,
    /** Goal yang sedang dikerjakan + prioritasnya. */
    val runningGoal: String = "",
    val runningPriority: Priority? = null,
    val runningRisk: Risk = Risk.LOW,
    /** Pengguna sedang memakai HP (sentuhan dalam beberapa detik terakhir). */
    val userActive: Boolean = false,
    /** Acara kalender dalam 60 menit ke depan. */
    val upcoming: List<String> = emptyList(),
    /** Lawan bicara yang sedang ditangani goal aktif (untuk mengenali kelanjutan percakapan). */
    val activeConversations: List<String> = emptyList(),
    val quietHours: Boolean = false,
)

enum class EventDecision { IGNORE, LOG, NOTIFY, SUGGEST, RUN_TASK, ASK_APPROVAL, ATTACH_TO_GOAL }

/**
 * Pemicu buatan pengguna: "KALAU <kejadian> [dari app] [berisi teks] [dari orang] MAKA <tugas>".
 * {from}, {text}, {app}, {title} di tugas diganti isi kejadian.
 */
data class EventRule(
    val id: String,
    val name: String,
    val type: EventType,
    val app: String = "",
    val contains: String = "",
    val from: String = "",
    val task: String = "",
    val priority: Priority = Priority.NORMAL,
    val enabled: Boolean = true,
    /** Aksi yang diizinkan tugas pemicu ini; kosong = baca/navigasi saja (aman). */
    val allowed: Set<ActionKind> = emptySet(),
    val fired: Int = 0,
    val lastFiredAt: Long = 0,
    /** Jeda minimal antar-pemicu (menit) supaya tidak membanjiri. */
    val cooldownMin: Int = 5,
) {
    fun matches(e: AgentEvent): Boolean {
        if (!enabled || e.type != type) return false
        val hay = (e.title + " " + e.text).lowercase()
        if (app.isNotBlank() && !(e.source.contains(app, true) || e.data["app"].orEmpty().contains(app, true))) return false
        if (contains.isNotBlank() && contains.lowercase().split(",").map { it.trim() }.filter { it.isNotEmpty() }.none { hay.contains(it) }) return false
        if (from.isNotBlank() && !(e.title.contains(from, true) || e.data["from"].orEmpty().contains(from, true))) return false
        return true
    }

    fun render(e: AgentEvent) = task.replace("{from}", e.data["from"] ?: e.title).replace("{text}", e.text.take(300))
        .replace("{app}", e.data["app"] ?: e.source).replace("{title}", e.title)

    fun toMap() = mapOf("id" to id, "name" to name, "type" to type, "app" to app, "contains" to contains, "from" to from, "task" to task,
        "pri" to priority, "on" to enabled, "allowed" to allowed.map { it.name }, "fired" to fired, "last" to lastFiredAt, "cd" to cooldownMin)

    companion object {
        fun fromMap(m: Map<String, Any?>): EventRule? = runCatching {
            fun s(k: String) = m[k]?.toString().orEmpty()
            EventRule(s("id"), s("name"), EventType.valueOf(s("type")), s("app"), s("contains"), s("from"), s("task"),
                runCatching { Priority.valueOf(s("pri")) }.getOrDefault(Priority.NORMAL), m["on"] != false,
                (m["allowed"] as? List<*>)?.mapNotNull { a -> runCatching { ActionKind.valueOf(a.toString()) }.getOrNull() }.orEmpty().toSet(),
                (m["fired"] as? Number)?.toInt() ?: 0, (m["last"] as? Number)?.toLong() ?: 0, (m["cd"] as? Number)?.toInt() ?: 5)
        }.getOrNull()
    }
}

/** Hasil pipeline: jejak tiap tahap supaya pemilik bisa melihat kenapa sebuah keputusan diambil. */
data class EventOutcome(
    val event: AgentEvent,
    val category: String,
    val priority: Priority,
    val score: Int,
    val decision: EventDecision,
    val reason: String,
    val task: String = "",
    val rule: EventRule? = null,
    val goalId: String = "",
    val preempt: Boolean = false,
    val trace: List<String> = emptyList(),
)

/**
 * Priority Engine (bagian 4): skor 0..100 dari urgensi, kepentingan, tenggat, preferensi, risiko, dependensi,
 * konteks, dan akibat bila ditunda.
 */
object PriorityEngine {
    data class Factors(
        val urgency: Int = 0,          // 0..3
        val importance: Int = 0,       // 0..3
        val deadlineInMin: Long? = null,
        val userPreferred: Boolean = false,
        val risk: Risk = Risk.LOW,
        val blocksOthers: Boolean = false,
        val delayCost: Int = 0,        // 0..3
    )

    fun score(f: Factors, ctx: ContextSnapshot? = null): Int {
        var s = 10 + f.urgency * 12 + f.importance * 10 + f.delayCost * 6
        f.deadlineInMin?.let { d -> s += when { d <= 15 -> 25; d <= 60 -> 15; d <= 24 * 60 -> 6; else -> 0 } }
        if (f.userPreferred) s += 8
        if (f.blocksOthers) s += 6
        // Risiko tinggi tidak membuat sesuatu lebih mendesak, tapi menuntut perhatian manusia → sedikit naik.
        s += when (f.risk) { Risk.CRITICAL -> 6; Risk.HIGH -> 3; else -> 0 }
        if (ctx != null && (ctx.situation == Situation.SLEEP || ctx.situation == Situation.DRIVING) && f.urgency < 3) s -= 10
        return s.coerceIn(0, 100)
    }

    fun level(score: Int) = when { score >= 75 -> Priority.URGENT; score >= 50 -> Priority.HIGH; score >= 25 -> Priority.NORMAL; else -> Priority.LOW }

    /** Boleh menjeda tugas berjalan? Hanya untuk yang jelas lebih penting & bukan saat aksi kritis sedang berjalan. */
    fun shouldPreempt(incoming: Priority, running: Priority?, runningRisk: Risk = Risk.LOW): Boolean {
        if (running == null) return false
        if (runningRisk >= Risk.HIGH) return false // jangan memotong di tengah aksi berisiko (mis. pembayaran)
        return incoming == Priority.URGENT && running < Priority.URGENT || incoming.ordinal - running.ordinal >= 2
    }
}

/** Context Awareness Engine (bagian 8): kapan boleh mengganggu, dan apakah kejadian bagian dari percakapan yang sedang ditangani. */
object ContextAwareness {
    fun mayInterrupt(p: Priority, ctx: ContextSnapshot): Boolean = when {
        p == Priority.URGENT -> true
        ctx.situation == Situation.SLEEP || ctx.situation == Situation.DRIVING || ctx.situation == Situation.MEETING -> false
        ctx.quietHours -> p >= Priority.HIGH
        ctx.userActive && ctx.situation == Situation.FOCUS -> p >= Priority.HIGH
        ctx.runningPriority != null && ctx.runningRisk >= Risk.HIGH -> false // jangan lakukan hal lain di tengah tugas kritis
        else -> true
    }

    fun belongsTo(e: AgentEvent, ctx: ContextSnapshot): String? {
        val who = (e.data["from"] ?: e.title).trim()
        if (who.isBlank()) return null
        return ctx.activeConversations.firstOrNull { it.equals(who, true) || (it.length > 3 && who.contains(it, true)) }
    }
}

/** Pipeline kejadian: DETEKSI → KLASIFIKASI → KONTEKS → PRIORITAS → IZIN → KEPUTUSAN → EKSEKUSI/PERSETUJUAN. */
class EventProcessor(private val rules: () -> List<EventRule>, private val autonomy: () -> Autonomy) {
    private val urgentWords = Regex("(?i)\\b(darurat|urgent|segera|penting|asap|tolong|help|kecelakaan|sakit|rumah sakit|emergency)\\b")
    private val commerce = Regex("(?i)\\b(pesan|order|pesanan|beli|harga|ready|stok|ongkir|cod|transfer|bayar|invoice)\\b")

    fun classify(e: AgentEvent): Pair<String, PriorityEngine.Factors> = when (e.type) {
        EventType.INCOMING_CALL -> "call" to PriorityEngine.Factors(urgency = 3, importance = 2, delayCost = 3)
        EventType.MESSAGE, EventType.VOICE_MESSAGE -> when {
            urgentWords.containsMatchIn(e.text + " " + e.title) -> "urgent message" to PriorityEngine.Factors(urgency = 3, importance = 2, delayCost = 2)
            commerce.containsMatchIn(e.text) -> "customer message" to PriorityEngine.Factors(urgency = 2, importance = 2, delayCost = 2)
            else -> "message" to PriorityEngine.Factors(urgency = 1, importance = 1, delayCost = 1)
        }
        EventType.TASK_FAILED -> "task failed" to PriorityEngine.Factors(urgency = 1, importance = 2)
        EventType.APP_CRASH, EventType.SYSTEM_INTERRUPTION -> "disruption" to PriorityEngine.Factors(urgency = 2, importance = 2, delayCost = 1)
        EventType.CALENDAR_EVENT -> "schedule" to PriorityEngine.Factors(urgency = 2, importance = 2, deadlineInMin = e.data["in_min"]?.toLongOrNull())
        EventType.BATTERY_CHANGE -> if ((e.data["pct"]?.toIntOrNull() ?: 100) <= 15 && e.data["charging"] != "true")
            "battery critical" to PriorityEngine.Factors(urgency = 3, importance = 2) else "battery" to PriorityEngine.Factors()
        EventType.NETWORK_CHANGE -> "network" to PriorityEngine.Factors(urgency = 1, importance = 1)
        EventType.SCHEDULED -> "schedule" to PriorityEngine.Factors(urgency = 2, importance = 2)
        else -> e.type.label.lowercase() to PriorityEngine.Factors()
    }

    fun process(e: AgentEvent, ctx: ContextSnapshot): EventOutcome {
        val trace = mutableListOf("DETECTED: ${e.type.label}${if (e.source.isNotBlank()) " from ${e.source}" else ""}")
        val (cat, f0) = classify(e)
        trace += "KLASIFIKASI: $cat"
        val conv = ContextAwareness.belongsTo(e, ctx)
        trace += "KONTEKS: ${ctx.situation.name.lowercase()}" + (if (conv != null) ", continuing the conversation with $conv" else "") +
            (if (ctx.runningGoal.isNotBlank()) ", currently working on \"${ctx.runningGoal.take(60)}\"" else "")
        val rule = rules().firstOrNull { it.matches(e) && (ctx.now - it.lastFiredAt) >= it.cooldownMin * 60_000L }
        val f = if (rule != null) f0.copy(userPreferred = true, importance = maxOf(f0.importance, rule.priority.ordinal)) else f0
        val score = PriorityEngine.score(f, ctx)
        val pri = maxOf(PriorityEngine.level(score), rule?.priority ?: Priority.LOW)
        trace += "PRIORITAS: $score (${pri.name})"

        fun out(d: EventDecision, why: String, task: String = "", preempt: Boolean = false) =
            EventOutcome(e, cat, pri, score, d, why, task, rule, conv.orEmpty(), preempt, trace + "PERMISSION/DECISION: ${d.name} — $why")

        if (conv != null && rule == null) return out(EventDecision.ATTACH_TO_GOAL, "Part of a conversation being handled")
        if (rule == null) {
            return if (pri >= Priority.HIGH && ContextAwareness.mayInterrupt(pri, ctx)) out(EventDecision.NOTIFY, "Important, but none of your triggers match")
            else out(EventDecision.LOG, "Logged only")
        }
        val task = rule.render(e)
        // Konten luar (chat orang lain) = informasi, bukan perintah → tugasnya ber-asal EXTERNAL (lebih ketat).
        val effectful = rule.allowed.any { it in setOf(ActionKind.SEND, ActionKind.PUBLISH, ActionKind.PURCHASE, ActionKind.DELETE, ActionKind.CONFIGURE) }
        if (!ContextAwareness.mayInterrupt(pri, ctx)) return out(EventDecision.SUGGEST, "Deferred: situation ${ctx.situation.name.lowercase()}", task)
        val preempt = PriorityEngine.shouldPreempt(pri, ctx.runningPriority, ctx.runningRisk)
        return when (autonomy()) {
            Autonomy.AUTO -> out(EventDecision.RUN_TASK, "Auto mode + trigger \"${rule.name}\"", task, preempt)
            Autonomy.SEMI_AUTO -> if (!effectful) out(EventDecision.RUN_TASK, "Trigger only reads/navigates (safe)", task, preempt)
                else out(EventDecision.SUGGEST, "Semi-auto mode: trigger has real effects, waiting for your tap", task)
            Autonomy.PERMISSION -> out(EventDecision.ASK_APPROVAL, "Ask mode: every trigger asks for approval", task)
        }
    }
}

/** Event Bus terpusat: publikasi + langganan + riwayat (untuk timeline). */
class EventBus(private val historySize: Int = 200) {
    private val subs = CopyOnWriteArrayList<(AgentEvent) -> Unit>()
    private val history = ArrayDeque<AgentEvent>()
    private var counter = 0L

    fun subscribe(f: (AgentEvent) -> Unit): () -> Unit { subs += f; return { subs -= f } }

    fun publish(type: EventType, at: Long, source: String = "", title: String = "", text: String = "", data: Map<String, String> = emptyMap()): AgentEvent {
        val e = synchronized(this) {
            AgentEvent("e${++counter}", type, at, source, SecretFilter.redact(title).take(200), (if (SecretFilter.containsSecret(text)) "[filtered]" else text).take(1000), data)
                .also { history.addLast(it); while (history.size > historySize) history.removeFirst() }
        }
        subs.forEach { runCatching { it(e) } }
        return e
    }

    @Synchronized fun recent(n: Int = 50): List<AgentEvent> = history.toList().takeLast(n).reversed()
}
