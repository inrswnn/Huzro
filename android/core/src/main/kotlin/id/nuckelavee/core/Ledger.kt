package id.nuckelavee.core

data class LedgerEntry(
    val seq: Long,
    val actionId: String,
    val state: StepState,
    val at: Long,
    val evidence: String? = null,
)

/**
 * State & Evidence Ledger (bagian 21): sumber kebenaran eksekusi, append-only.
 * "NUCKELAVEE tidak percaya pada aksi; NUCKELAVEE percaya pada bukti terverifikasi."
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

    /** Pemulihan setelah proses mati: memuat riwayat tersimpan (bagian 21). */
    @Synchronized fun restore(saved: List<LedgerEntry>) { entries.clear(); entries += saved; seq = saved.maxOfOrNull { it.seq } ?: 0L }

    @Synchronized fun history(): List<LedgerEntry> = entries.toList()

    @Synchronized
    fun stateOf(actionId: String): StepState? = entries.lastOrNull { it.actionId == actionId }?.state

    /**
     * Perlindungan duplikasi (bagian 22): apakah aksi mungkin sudah menghasilkan efek nyata?
     * Bila ya, verifikasi realitas dulu sebelum mencoba ulang.
     */
    fun mayHaveSucceeded(actionId: String): Boolean =
        stateOf(actionId) in setOf(StepState.ATTEMPTED, StepState.UNKNOWN, StepState.OBSERVED)
}
