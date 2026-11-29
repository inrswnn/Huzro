package id.huzro.core

data class LedgerEntry(
    val seq: Long,
    val actionId: String,
    val state: StepState,
    val at: Long,
    val evidence: String? = null,
)

/**
 * State & Evidence Ledger (section 21): the source of truth for execution, append-only.
 * "Huzro does not trust actions; Huzro trusts verified evidence."
 */
class EvidenceLedger(private val clock: () -> Long = System::currentTimeMillis) {
    private val entries = mutableListOf<LedgerEntry>()
    private var seq = 0L

    @Synchronized
    fun record(actionId: String, state: StepState, evidence: String? = null): LedgerEntry {
        val e = LedgerEntry(++seq, actionId, state, clock(), evidence)
        entries += e
        return e
    }

    /** Recovery after the process dies: loads the saved history (section 21). */
    @Synchronized fun restore(saved: List<LedgerEntry>) { entries.clear(); entries += saved; seq = saved.maxOfOrNull { it.seq } ?: 0L }

    @Synchronized fun history(): List<LedgerEntry> = entries.toList()

    @Synchronized
    fun stateOf(actionId: String): StepState? = entries.lastOrNull { it.actionId == actionId }?.state

    /**
     * Duplicate protection (section 22): could the action already have produced a real effect?
     * If so, verify reality first before retrying.
     */
    fun mayHaveSucceeded(actionId: String): Boolean =
        stateOf(actionId) in setOf(StepState.ATTEMPTED, StepState.UNKNOWN, StepState.OBSERVED)
}
