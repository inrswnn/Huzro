package id.huzro.core

import java.security.MessageDigest

enum class ApprovalStatus(val label: String) {
    NOT_NEEDED("no permission needed (safe)"), USER_APPROVED("approved by owner"), USER_DENIED("rejected by owner"),
    AUTO_APPROVED("auto-approved (habit)"), TIMED_OUT("no answer"), POLICY_DENIED("blocked by policy"),
}

/** One evidence record of a meaningful action (section 17): WHAT, WHEN, WHY, OUTCOME, approval, context. */
data class AuditRecord(
    val id: Long,
    val at: Long,
    val taskId: String,
    val goalId: String,
    val action: String,
    val reason: String,
    val result: String,
    val approval: ApprovalStatus,
    val risk: Risk,
    val context: String = "",
    val ok: Boolean? = null,
) {
    fun toMap() = mapOf("id" to id, "at" to at, "t" to taskId, "g" to goalId, "a" to action, "r" to reason, "res" to result,
        "ap" to approval, "risk" to risk, "ctx" to context, "ok" to ok)

    companion object {
        fun fromMap(m: Map<String, Any?>): AuditRecord? = runCatching {
            AuditRecord((m["id"] as Number).toLong(), (m["at"] as Number).toLong(), m["t"].toString(), m["g"].toString(), m["a"].toString(),
                m["r"].toString(), m["res"].toString(), ApprovalStatus.valueOf(m["ap"].toString()),
                runCatching { Risk.valueOf(m["risk"].toString()) }.getOrDefault(Risk.LOW), m["ctx"]?.toString().orEmpty(), m["ok"] as? Boolean)
        }.getOrNull()
    }
}

/** Activity Timeline / audit (append-only, dibatasi ukurannya). */
class AuditLog(private val clock: () -> Long = System::currentTimeMillis, private val max: Int = 2000) {
    private val list = ArrayDeque<AuditRecord>()
    private var seq = 0L

    @Synchronized
    fun record(taskId: String, goalId: String, action: String, reason: String, result: String, approval: ApprovalStatus,
               risk: Risk = Risk.LOW, context: String = "", ok: Boolean? = null): AuditRecord {
        val r = AuditRecord(++seq, clock(), taskId, goalId, SecretFilter.redact(action).take(300), reason.take(300),
            SecretFilter.redact(result).take(500), approval, risk, SecretFilter.redact(context).take(300), ok)
        list.addLast(r); while (list.size > max) list.removeFirst()
        return r
    }

    @Synchronized fun recent(n: Int = 100, goalId: String? = null): List<AuditRecord> =
        list.filter { goalId == null || it.goalId == goalId }.takeLast(n).reversed()

    @Synchronized fun export(): String = toJson(list.map { it.toMap() })

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun load(json: String) {
        val l = runCatching { MiniJson.parse(json) as? List<Map<String, Any?>> }.getOrNull() ?: return
        list.clear(); l.mapNotNull { AuditRecord.fromMap(it) }.forEach { list.addLast(it) }
        seq = list.maxOfOrNull { it.id } ?: 0L
    }
}

/**
 * Transaction & Action Safety (section 18): idempotency keys for actions with real effects.
 * The same action (kind + target + content) that already SUCCEEDED within the time window must not silently repeat
 * because of a retry, a network drop or a restart; it must be confirmed by the owner.
 */
class IdempotencyGuard(private val windowMs: Long = 15 * 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
    enum class TxState { PENDING, DONE, UNKNOWN }
    data class Tx(val key: String, val state: TxState, val at: Long, val title: String)

    private val tx = LinkedHashMap<String, Tx>()

    companion object {
        fun keyOf(step: Step): String {
            val a = step.args
            val target = a["number"] ?: a["to"] ?: a["phone"] ?: a["ctx"] ?: a["x"]?.let { "${a["x"]},${a["y"]}" } ?: ""
            // Tapping "Send" carries no text; the step title holds the typed message ("- message: ...").
            val body = (a["text"] ?: a["tool"]?.let { _ -> a.filterKeys { it !in setOf("op", "ctx", "label") }.toSortedMap().toString() } ?: step.title)
                .trim().lowercase().replace(Regex("\\s+"), " ")
            val raw = "${step.action}|${step.environment}|${target.lowercase()}|$body"
            return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        }
        fun applies(step: Step) = step.consequential || step.action in setOf(ActionKind.SEND, ActionKind.PUBLISH, ActionKind.PURCHASE, ActionKind.DELETE)
    }

    /** null = safe to run; otherwise the reason it looks like a duplicate. */
    @Synchronized
    fun check(step: Step): String? {
        if (!applies(step)) return null
        prune()
        val t = tx[keyOf(step)] ?: return null
        val ago = (clock() - t.at) / 60_000
        return when (t.state) {
            TxState.DONE -> "The same action (\"${t.title.take(80)}\") already succeeded $ago min ago"
            TxState.UNKNOWN, TxState.PENDING -> "The same action was tried $ago min ago and its result is uncertain"
        }
    }

    @Synchronized fun begin(step: Step) { if (applies(step)) tx[keyOf(step)] = Tx(keyOf(step), TxState.PENDING, clock(), step.title) }
    @Synchronized fun complete(step: Step, ok: Boolean?) {
        if (!applies(step)) return
        val k = keyOf(step)
        when (ok) { true -> tx[k] = Tx(k, TxState.DONE, clock(), step.title); null -> tx[k] = Tx(k, TxState.UNKNOWN, clock(), step.title); false -> tx.remove(k) }
    }

    private fun prune() { val now = clock(); tx.values.removeAll { now - it.at > windowMs } }

    @Synchronized fun export(): String { prune(); return toJson(tx.values.map { mapOf("k" to it.key, "s" to it.state, "at" to it.at, "t" to it.title) }) }

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun load(json: String) {
        val l = runCatching { MiniJson.parse(json) as? List<Map<String, Any?>> }.getOrNull() ?: return
        tx.clear()
        l.forEach { m -> runCatching { tx[m["k"].toString()] = Tx(m["k"].toString(), TxState.valueOf(m["s"].toString()), (m["at"] as Number).toLong(), m["t"].toString()) } }
        prune()
    }
}
