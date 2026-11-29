package id.huzro.core

/** Result of an execution attempt. threw=true means the real effect is unknown (UNKNOWN). */
data class ExecResult(val attempted: Boolean, val detail: String? = null)

data class Observation(val snapshot: String)

/** conclusive=false: not enough evidence to say whether it happened. */
data class Verdict(val matched: Boolean, val evidence: String, val conclusive: Boolean = true)

interface Executor { suspend fun execute(step: Step, method: Method): ExecResult }

/** Reality Layer (section 27): observes the real environment after an action. */
interface Observer { suspend fun observe(step: Step): Observation }

interface Verifier { fun verify(step: Step, observation: Observation): Verdict }

/** Requests user approval (overlay/notification). */
interface Approver {
    suspend fun approve(step: Step, reason: String): Boolean
    /** true if the last approval was given automatically (from the approval rate), for audit. */
    fun lastWasAuto(): Boolean = false
}

/** User control: Stop / Pause / Take Over have the highest priority (section 24). */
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
