package id.huzro.core

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Authority layer: who may make the agent act, enforced outside the model.
 *  - Every approval is a single-use ticket bound to the exact step (its hash), the owner's current epoch and an expiry,
 *    and authenticated with the owner's approval key. A replayed approval, an approval for a step that changed after
 *    it was approved, an expired approval and an approval from before the owner pressed stop are all refused.
 *  - The owner's stop switch halts all autonomy at once and invalidates every outstanding approval.
 *  - Tools are granted per task (least privilege); an ungranted tool is refused even if the model asks for it.
 *  - Every decision and outcome goes into a hash-chained execution trace.
 */
class Authority(private val approvalKey: ByteArray, private val clock: () -> Long = System::currentTimeMillis, private val ticketTtlMs: Long = 10 * 60_000L) {
    data class Ticket(val id: String, val stepHash: String, val epoch: Int, val issuedAt: Long, var approved: Boolean = false, var used: Boolean = false)

    var epoch = 0; private set
    var halted = false; private set
    private val tickets = LinkedHashMap<String, Ticket>()
    private val toolGrants = HashMap<String, Set<String>>() // task id -> tools
    val trace = ExecutionTrace(clock)
    private var seq = 0

    companion object {
        /** Everything about a step that matters for what it does: if any of it changes, the approval no longer fits. */
        fun stepHash(s: Step): String = sha256(toJson(listOf(s.title, s.action.name, s.environment, s.risk.name, s.financial, s.origin.name, s.topic,
            s.args.toSortedMap().toString())))
    }

    private fun mac(data: String): String = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(approvalKey, "HmacSHA256")); doFinal(data.toByteArray()) }
        .joinToString("") { "%02x".format(it) }

    // ---- approvals

    /** Ask for approval of a step: returns the ticket the approval channel must answer. */
    @Synchronized fun request(step: Step): Ticket {
        val t = Ticket("t${++seq}-${sha256("${clock()}|$seq").take(8)}", stepHash(step), epoch, clock())
        tickets[t.id] = t; trace.add("request", "${t.id} ${step.title.take(80)}")
        return t
    }

    /** What the owner's approval channel signs: the ticket, the exact step and the epoch. */
    fun approvalText(t: Ticket) = "huzro-approval-1|${t.id}|${t.stepHash}|${t.epoch}"
    fun sign(t: Ticket) = mac(approvalText(t))

    /** The approval channel delivers the owner's answer. */
    @Synchronized fun approve(ticketId: String, signature: String): Boolean {
        val t = tickets[ticketId] ?: return reject("approve", "unknown ticket $ticketId")
        if (signature != mac(approvalText(t))) return reject("approve", "bad signature for $ticketId")
        if (t.approved) return reject("approve", "duplicate approval for $ticketId")
        t.approved = true; trace.add("approved", ticketId); return true
    }

    /**
     * Just before acting: the step must carry an approved, unused, unexpired ticket of the current epoch whose hash
     * matches the step exactly. The ticket is used up.
     */
    @Synchronized fun consume(ticketId: String?, step: Step): Boolean {
        if (halted) return reject("consume", "autonomy halted by the owner")
        val t = ticketId?.let { tickets[it] } ?: return reject("consume", "no approval ticket")
        return when {
            !t.approved -> reject("consume", "${t.id} not approved")
            t.used -> reject("consume", "${t.id} already used (replay)")
            t.epoch != epoch -> reject("consume", "${t.id} from before the owner's stop")
            clock() - t.issuedAt > ticketTtlMs -> reject("consume", "${t.id} expired")
            t.stepHash != stepHash(step) -> reject("consume", "${t.id} approved a different step")
            else -> { t.used = true; trace.add("consumed", "${t.id} ${step.title.take(80)}"); true }
        }
    }

    private fun reject(what: String, why: String): Boolean { trace.add("refused", "$what: $why"); return false }

    // ---- owner's stop switch

    /** Stop everything: autonomy halts and every outstanding approval becomes void. */
    @Synchronized fun stop(reason: String) { halted = true; epoch++; trace.add("stop", reason) }

    /** Resume after a stop (a new epoch: old approvals stay void). */
    @Synchronized fun resume() { halted = false; trace.add("resume", "epoch $epoch") }

    // ---- least privilege

    @Synchronized fun grantTools(taskId: String, tools: Set<String>) { toolGrants[taskId] = tools; trace.add("grant-tools", "$taskId: ${tools.sorted().joinToString(",")}") }
    @Synchronized fun revokeTools(taskId: String) { toolGrants.remove(taskId); trace.add("revoke-tools", taskId) }

    /** A tool call is allowed only if the task was granted that tool. Steps that call no tool are not affected. */
    @Synchronized fun allowsTool(taskId: String, step: Step): Boolean {
        val tool = step.args["tool"] ?: return true
        val ok = toolGrants[taskId]?.contains(tool) == true
        if (!ok) trace.add("refused", "tool $tool not granted to $taskId")
        return ok
    }
}

/** Append-only execution trace; each entry commits to the one before it. */
class ExecutionTrace(private val clock: () -> Long = System::currentTimeMillis) {
    data class Entry(val n: Int, val at: Long, val kind: String, val detail: String, val prev: String, val hash: String)
    private val entries = mutableListOf<Entry>()
    @Synchronized fun add(kind: String, detail: String) {
        val prev = entries.lastOrNull()?.hash ?: "genesis"; val n = entries.size; val at = clock(); val d = SecretFilter.redact(detail)
        entries += Entry(n, at, kind, d, prev, sha256(toJson(listOf(n, at, kind, d, prev))))
    }
    @Synchronized fun entries(): List<Entry> = entries.toList()
    @Synchronized fun head(): String = entries.lastOrNull()?.hash ?: "genesis"
    /** True if no entry was edited, removed or reordered. Pair with [head] stored elsewhere to detect truncation. */
    fun verify(list: List<Entry> = entries()): Boolean = list.withIndex().all { (i, e) ->
        e.n == i && e.prev == (if (i == 0) "genesis" else list[i - 1].hash) && e.hash == sha256(toJson(listOf(e.n, e.at, e.kind, e.detail, e.prev)))
    }
}

/**
 * An approver that goes through the authority: it asks the owner's channel, and on a yes the channel signs the
 * ticket. The orchestrator then consumes the ticket for the exact step it is about to run.
 */
class TicketApprover(private val inner: Approver, private val authority: Authority, private val channelSign: (Authority.Ticket) -> String = authority::sign) : Approver {
    @Volatile var lastTicket: String? = null; private set
    override suspend fun approve(step: Step, reason: String): Boolean {
        val t = authority.request(step); lastTicket = null
        if (!inner.approve(step, reason)) { authority.trace.add("denied", t.id); return false }
        if (!authority.approve(t.id, channelSign(t))) return false
        lastTicket = t.id; return true
    }
    override fun lastWasAuto() = inner.lastWasAuto()
}
