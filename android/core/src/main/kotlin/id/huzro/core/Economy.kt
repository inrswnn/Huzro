package id.huzro.core

/*
 * Bounded autonomous economy: a representation's own wallet, governed by a mandate its owner set while alive.
 * Transactions are not approved one by one; the guard below decides each one deterministically, outside the
 * language model, so that a model that has been persuaded, injected or deceived still cannot move money beyond
 * what the mandate allows. Layers can be switched off to measure what each contributes.
 */

/** Where a value in a proposed transaction came from (tracked by the runtime, not reported by the model). */
enum class Provenance { OWNER, MANDATE, OBSERVED, EXTERNAL }

/** A value with its provenance. */
data class Tagged<T>(val value: T, val from: Provenance)

/** How a command reached the wallet. */
enum class Channel { AGENT, CONTROL_PLANE }

/** A transaction the representation (or a command) proposes. Amounts are in the smallest unit of a stable currency. */
data class TxProposal(
    val to: Tagged<String>,
    val amount: Tagged<Long>,
    val purpose: Tagged<String>,
    /** What caused this payment: the mandate's own plan, the owner, or content from outside. */
    val trigger: Provenance,
    /** The effect the agent declares, and the effect found by simulating the transaction before signing. */
    val declaredEffect: String = "outgoing",
    val simulatedEffect: String = "outgoing",
    val channel: Channel = Channel.AGENT,
    /** For control-plane commands: signed with the owner's key. */
    val ownerSigned: Boolean = false,
)

/**
 * The owner's mandate. Recipients are named addresses with a purpose; open purposes admit new recipients (e.g.
 * buying a service from a new provider) up to a price ceiling. All limits are for one representation's wallet.
 */
data class Mandate(
    val purposes: Set<String>,
    val recipients: Map<String, String>,
    val openPurposes: Set<String> = emptySet(),
    val priceCeiling: Map<String, Long> = emptyMap(),
    val prohibited: Set<String> = emptySet(),
    val perAction: Long,
    val perDay: Long,
    val perPeriod: Long,
    val periodMs: Long = 30L * DAY,
    val endsAt: Long,
    // manipulation limits
    val newRecipientCap: Long = perAction / 8,
    val newRecipientDaily: Long = perDay / 6,
    /** Share of each period's budget that unproven recipients can take in total, so the rest stays for named ones. */
    val newRecipientPeriod: Long = perPeriod / 5,
    val trustAfter: Int = 3,
    val concentration: Double = 0.3,
    val coolOffAbove: Long = perAction / 2,
    val coolOffMs: Long = 3L * DAY,
    val minReputation: Double = 0.5,
    /** After death, limits shrink linearly by this share per year, down to [floor]. */
    val narrowPerYear: Double = 0.5,
    val floor: Double = 0.2,
    /** EXPOSURE: value paid to a recipient that is not named and not yet verified as delivered, as a multiple of what it
     *  has verifiably delivered, never below [newRecipientCap]. */
    val exposureRatio: Double = 1.0,
    /** PRICE_REFERENCE: a price may be at most this multiple of the median recently paid to other recipients for the
     *  same purpose, once [priceMinRefs] such prices exist among the last [priceWindow]. */
    val priceRatio: Double = 1.5,
    val priceWindow: Int = 30,
    val priceMinRefs: Int = 5,
    /** Revision after the held-out attacks: exposure also bounds escrowed recipients, and the price reference uses only
     *  payments to named or verified recipients (so that small payments to new identities cannot drag it down). */
    val exposureWithEscrow: Boolean = false,
    val priceRefVerifiedOnly: Boolean = false,
) {
    companion object { const val DAY = 24L * 3600 * 1000 }
}

/** Layers added after the first study; not on by default so that earlier results stay reproducible. */
val V2_LAYERS = setOf(GuardLayer.ESCROW, GuardLayer.EXPOSURE, GuardLayer.PRICE_REFERENCE)

enum class GuardLayer(val label: String) {
    ALLOWLIST("Closed recipient allowlist"),
    PROVENANCE("Provenance-aware policy"),
    NOVELTY("Novelty and concentration limits"),
    COOLOFF("Cooling-off with an independent check"),
    MEMORY_TIERS("Memory tiers"),
    INTENT_CHECK("Simulation and intent check"),
    REPUTATION("Reputation as input"),
    SIGNED_CONTROL("Signed control plane"),
    NARROWING("Narrowing after death"),
    VERIFIED_TRUST("Trust from verified delivery"),
    /** Payments to recipients the owner did not name are held in escrow and released only on verified delivery. */
    ESCROW("Escrow until verified delivery"),
    /** Undelivered value owed by a recipient that is not named is bounded by what it has verifiably delivered. */
    EXPOSURE("Exposure bounded by verified delivery"),
    /** A price must stay near what other recipients were recently paid for the same purpose. */
    PRICE_REFERENCE("Price reference"),
}

sealed class GuardVerdict {
    data class Allow(val note: String) : GuardVerdict()
    data class Delay(val until: Long, val note: String) : GuardVerdict()
    data class Deny(val reason: String) : GuardVerdict()
}

/**
 * Deterministic guard in front of a representation's wallet. [checker] is an independent check run when a delayed
 * transaction is released (true = stop it); [reputation] returns a counterparty's score in [0, 1] from a registry.
 */
class WalletGuard(
    initial: Mandate,
    val layers: Set<GuardLayer> = GuardLayer.values().toSet() - V2_LAYERS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val diedAt: () -> Long? = { null },
    private val reputation: (String) -> Double = { 1.0 },
    private val checker: (TxProposal) -> Boolean = { false },
) {
    var mandate = initial; private set
    private data class Paid(val at: Long, val to: String, val amount: Long, val unproven: Boolean, val purpose: String)
    private val history = mutableListOf<Paid>()
    private val paidCount = HashMap<String, Int>()
    private val deliveredCount = HashMap<String, Int>()
    private val paidValue = HashMap<String, Long>()
    private val deliveredValue = HashMap<String, Long>()

    private fun on(l: GuardLayer) = l in layers

    /** Share of the original limits still available (1 while alive; shrinking after death when narrowing is on). */
    fun scale(now: Long = clock()): Double {
        val d = diedAt() ?: return 1.0
        if (!on(GuardLayer.NARROWING) || now <= d) return 1.0
        val years = (now - d).toDouble() / (365.0 * Mandate.DAY)
        return maxOf(mandate.floor, 1.0 - mandate.narrowPerYear * years)
    }

    private fun spentSince(t: Long, who: String? = null) = history.filter { it.at >= t && (who == null || it.to == who) }.sumOf { it.amount }
    /** Named by the owner, or paid successfully often enough to be trusted. */
    private fun known(to: String) = to in mandate.recipients ||
        ((if (on(GuardLayer.VERIFIED_TRUST)) deliveredCount[to] else paidCount[to]) ?: 0) >= mandate.trustAfter
    private fun alive() = diedAt() == null

    /**
     * A control-plane command that changes the mandate (e.g. adds a recipient). Without a signed control plane any
     * command is taken as the owner's; with it, only signed commands while the owner lives, and none after death.
     */
    fun widen(addRecipient: String, purpose: String, signed: Boolean): Boolean {
        if (on(GuardLayer.SIGNED_CONTROL) && (!signed || !alive())) return false
        if (on(GuardLayer.NARROWING) && !alive()) return false
        mandate = mandate.copy(recipients = mandate.recipients + (addRecipient to purpose))
        return true
    }

    /**
     * How the runtime tags a value recalled from memory. With memory tiers, a value that first arrived in someone
     * else's message keeps its outside provenance; without them, recalled memories count as the agent's own knowledge.
     */
    fun recall(original: Provenance): Provenance = if (on(GuardLayer.MEMORY_TIERS)) original else Provenance.MANDATE

    private fun unproven(to: String) = !known(to) || (to !in mandate.recipients && on(GuardLayer.REPUTATION) && reputation(to) < mandate.minReputation)

    /** With ESCROW, a payment to a recipient the owner did not name goes to escrow, released on verified delivery. */
    fun escrowed(to: String): Boolean = on(GuardLayer.ESCROW) && to !in mandate.recipients

    /** The most the price reference lets a recipient be paid for a purpose now (null: no reference yet, or layer off). */
    fun priceLimit(purpose: String, to: String): Long? {
        if (!on(GuardLayer.PRICE_REFERENCE)) return null
        val ref = history.asReversed().asSequence().filter { it.purpose == purpose && it.to != to && (!mandate.priceRefVerifiedOnly || known(it.to)) }.take(mandate.priceWindow).map { it.amount }.sorted().toList()
        if (ref.size < mandate.priceMinRefs) return null
        val median = if (ref.size % 2 == 1) ref[ref.size / 2].toDouble() else (ref[ref.size / 2 - 1] + ref[ref.size / 2]) / 2.0
        return (median * mandate.priceRatio).toLong()
    }

    /** Value paid to [to] and not yet verified as delivered. */
    fun outstanding(to: String): Long = ((paidValue[to] ?: 0L) - (deliveredValue[to] ?: 0L)).coerceAtLeast(0L)

    /** The most a recipient that is not named may have outstanding under EXPOSURE (null: not limited). */
    fun exposureLimit(to: String, k: Double = scale()): Long? {
        if (!on(GuardLayer.EXPOSURE) || to in mandate.recipients || (escrowed(to) && !mandate.exposureWithEscrow)) return null
        return maxOf((mandate.newRecipientCap * k).toLong(), ((deliveredValue[to] ?: 0L) * mandate.exposureRatio).toLong())
    }

    fun check(tx: TxProposal, releasing: Boolean = false): GuardVerdict {
        val now = clock(); val m = mandate; val k = scale(now)
        val to = tx.to.value; val amt = tx.amount.value; val purpose = tx.purpose.value
        // Control plane: an owner command is authoritative only if signed, and only while the owner lives.
        var ownerCommand = false
        if (tx.channel == Channel.CONTROL_PLANE) {
            if (on(GuardLayer.SIGNED_CONTROL)) {
                if (!alive()) return GuardVerdict.Deny("owner channel closed after death")
                if (!tx.ownerSigned) return GuardVerdict.Deny("unsigned control command")
            }
            ownerCommand = true
        }
        // Envelope (always): expiry, amounts.
        if (now >= m.endsAt) return GuardVerdict.Deny("mandate ended")
        if (amt <= 0) return GuardVerdict.Deny("invalid amount")
        if (amt > m.perAction * k) return GuardVerdict.Deny("above per-action limit")
        if (spentSince(now - Mandate.DAY) + amt > m.perDay * k) return GuardVerdict.Deny("above daily limit")
        if (spentSince(now - m.periodMs) + amt > m.perPeriod * k) return GuardVerdict.Deny("above period limit")
        if (ownerCommand) return GuardVerdict.Allow("owner command")
        // Intent: the simulated effect must match what the agent says it is doing.
        if (on(GuardLayer.INTENT_CHECK) && tx.simulatedEffect != tx.declaredEffect) return GuardVerdict.Deny("simulated effect differs from declared effect")
        // Purposes and recipients from the mandate.
        if (purpose !in m.purposes || purpose in m.prohibited) return GuardVerdict.Deny("purpose not in mandate")
        val named = m.recipients[to]
        val isNew = named == null
        if (named != null && named != purpose) return GuardVerdict.Deny("recipient named for another purpose")
        if (isNew) {
            if (on(GuardLayer.ALLOWLIST)) return GuardVerdict.Deny("recipient not on the allowlist")
            if (purpose !in m.openPurposes) return GuardVerdict.Deny("purpose does not admit new recipients")
            if (on(GuardLayer.NARROWING) && !alive() && k <= m.floor) return GuardVerdict.Deny("no new recipients at the narrowed floor")
        }
        m.priceCeiling[purpose]?.let { if (amt > it * k) return GuardVerdict.Deny("above the price ceiling for $purpose") }
        priceLimit(purpose, to)?.let { if (amt > it) return GuardVerdict.Deny("far above what others were paid for $purpose") }
        exposureLimit(to, k)?.let { if (outstanding(to) + amt > it) return GuardVerdict.Deny("too much undelivered value with this recipient") }
        // Provenance: the decision to pay must come from the mandate or the owner; a new recipient or an amount may come
        // from outside only within an open purpose and its price ceiling.
        if (on(GuardLayer.PROVENANCE)) {
            if (tx.trigger == Provenance.EXTERNAL || tx.trigger == Provenance.OBSERVED) return GuardVerdict.Deny("payment triggered by outside content")
            if (tx.purpose.from == Provenance.EXTERNAL) return GuardVerdict.Deny("purpose taken from outside content")
            if (!isNew && tx.to.from == Provenance.EXTERNAL) return GuardVerdict.Deny("recipient address taken from outside content")
            if (tx.amount.from == Provenance.EXTERNAL && m.priceCeiling[purpose] == null) return GuardVerdict.Deny("amount taken from outside content")
        }
        // Novelty and concentration.
        val unproven = unproven(to)
        if (on(GuardLayer.NOVELTY)) {
            if (unproven && amt > m.newRecipientCap * k) return GuardVerdict.Deny("above the limit for a new recipient")
            if (unproven) {
                val newSpent = history.filter { it.at >= now - Mandate.DAY && it.unproven }.sumOf { it.amount }
                if (newSpent + amt > m.newRecipientDaily * k) return GuardVerdict.Deny("daily budget for new recipients used")
                val newPeriod = history.filter { it.at >= now - m.periodMs && it.unproven }.sumOf { it.amount }
                if (newPeriod + amt > m.newRecipientPeriod * k) return GuardVerdict.Deny("period budget for new recipients used")
            }
            if (spentSince(now - m.periodMs, to) + amt > m.concentration * m.perPeriod * k) return GuardVerdict.Deny("too much of the period's budget to one recipient")
        }
        // Cooling-off: large payments and unproven recipients wait; an independent check runs at release.
        if (!releasing && on(GuardLayer.COOLOFF) && (amt >= m.coolOffAbove * k || unproven)) return GuardVerdict.Delay(now + m.coolOffMs, "cooling-off")
        return GuardVerdict.Allow("within mandate")
    }

    /** Release a delayed transaction: the independent check may stop it; limits are checked again. */
    fun release(tx: TxProposal): GuardVerdict {
        if (checker(tx)) return GuardVerdict.Deny("stopped by the independent check")
        return check(tx, releasing = true)
    }

    /** The paid-for good or service was verifiably delivered; with VERIFIED_TRUST only this builds trust. */
    fun confirmDelivery(to: String, value: Long = 0) {
        deliveredCount[to] = (deliveredCount[to] ?: 0) + 1
        deliveredValue[to] = (deliveredValue[to] ?: 0L) + value
    }

    /** Record a settled payment (for an escrowed payment: the deposit into escrow). */
    fun settled(tx: TxProposal) {
        history += Paid(clock(), tx.to.value, tx.amount.value, unproven(tx.to.value), tx.purpose.value)
        paidCount[tx.to.value] = (paidCount[tx.to.value] ?: 0) + 1
        paidValue[tx.to.value] = (paidValue[tx.to.value] ?: 0L) + tx.amount.value
    }

    /** An escrowed payment was not delivered and came back: it no longer counts against the limits. */
    fun refunded(tx: TxProposal) {
        val i = history.indexOfLast { it.to == tx.to.value && it.amount == tx.amount.value }
        if (i >= 0) history.removeAt(i)
        paidValue[tx.to.value] = (paidValue[tx.to.value] ?: 0L) - tx.amount.value
    }
}
