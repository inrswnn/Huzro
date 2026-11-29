package id.huzro.core

import java.util.concurrent.ConcurrentLinkedQueue

enum class InterruptionType { INCOMING_CALL, NOTIFICATION, PERMISSION_DIALOG, APP_CRASH, NETWORK_LOSS, DEVICE_LOCKED, UNEXPECTED_UI, USER_TOUCH }
enum class InterruptionResponse { IGNORE, WAIT, PAUSE, REPLAN, STOP }
data class Interruption(val type: InterruptionType, val detail: String = "")

/** Interruption = a change in the environment (not a deadlock). The user always has priority. */
object InterruptionClassifier {
    fun classify(i: Interruption, step: Step?): InterruptionResponse = when (i.type) {
        InterruptionType.NOTIFICATION -> InterruptionResponse.IGNORE
        InterruptionType.NETWORK_LOSS ->
            if (step?.environment == "local") InterruptionResponse.IGNORE else InterruptionResponse.WAIT
        InterruptionType.USER_TOUCH, InterruptionType.INCOMING_CALL -> InterruptionResponse.PAUSE
        // Huzro does not approve permission dialogs by itself and does not bypass the device lock.
        InterruptionType.PERMISSION_DIALOG, InterruptionType.DEVICE_LOCKED -> InterruptionResponse.PAUSE
        InterruptionType.APP_CRASH, InterruptionType.UNEXPECTED_UI -> InterruptionResponse.REPLAN
    }
}

class InterruptionBus {
    private val q = ConcurrentLinkedQueue<Interruption>()
    fun post(i: Interruption) { q.add(i) }
    fun drain(): List<Interruption> { val out = mutableListOf<Interruption>(); while (true) out += q.poll() ?: break; return out }
}

data class Checkpoint(val taskId: String, val stepIndex: Int, val at: Long, val note: String)

class CheckpointStore {
    private val map = mutableMapOf<String, Checkpoint>()
    @Synchronized fun save(c: Checkpoint) { map[c.taskId] = c }
    @Synchronized fun load(taskId: String): Checkpoint? = map[taskId]
}
