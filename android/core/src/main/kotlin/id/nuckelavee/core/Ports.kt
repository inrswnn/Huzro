package id.nuckelavee.core

/** Hasil percobaan eksekusi. threw=true berarti efek nyata tidak diketahui (UNKNOWN). */
data class ExecResult(val attempted: Boolean, val detail: String? = null)

data class Observation(val snapshot: String)

/** conclusive=false: bukti tidak cukup untuk menyatakan sudah/belum terjadi. */
data class Verdict(val matched: Boolean, val evidence: String, val conclusive: Boolean = true)

interface Executor { suspend fun execute(step: Step, method: Method): ExecResult }

/** Reality Layer (bagian 27): mengamati lingkungan nyata setelah aksi. */
interface Observer { suspend fun observe(step: Step): Observation }

interface Verifier { fun verify(step: Step, observation: Observation): Verdict }

/** Meminta persetujuan pengguna (overlay/notifikasi). */
interface Approver {
    suspend fun approve(step: Step, reason: String): Boolean
    /** true bila persetujuan terakhir diberikan otomatis (dari approval rate), untuk audit. */
    fun lastWasAuto(): Boolean = false
}

/** Kontrol pengguna: Stop / Pause / Take Over punya prioritas tertinggi (bagian 24). */
class RunControl {
    @Volatile var stopRequested = false
    @Volatile var paused = false
    fun stop() { stopRequested = true }
    @Volatile var takeoverRequested = false
    fun requestTakeover() { takeoverRequested = true }
    fun reset() { stopRequested = false; paused = false; takeoverRequested = false }
    fun pause() { paused = true }
    fun resume() { paused = false }
}
