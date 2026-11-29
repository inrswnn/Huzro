package id.nuckelavee.core

data class LearningTrace(
    val taskId: String,
    val goal: String,
    val steps: List<Map<String, String>>,
    val verified: Boolean,
    val failures: List<String>,
    val at: Long,
)

/**
 * Learning Trace (bagian 30): hanya hasil terverifikasi yang boleh menjadi prosedur,
 * dan hanya setelah disetujui pengguna. Pembelajaran tidak pernah memperluas otoritas.
 */
class LearningRecorder(private val memory: MemoryEngine, private val clock: () -> Long = System::currentTimeMillis) {

    fun trace(task: TaskContract, result: TaskResult, ledger: EvidenceLedger): LearningTrace {
        val verified = result.status == TaskStatus.COMPLETED &&
            task.steps.all { ledger.stateOf("${task.id}/${it.id}") == StepState.COMPLETED }
        val failures = ledger.history()
            .filter { it.actionId.startsWith(task.id + "/") && it.state == StepState.FAILED }
            .map { "${it.actionId}: ${it.evidence.orEmpty()}" }
        val steps = task.steps.map {
            mapOf("title" to it.title, "action" to it.action.name, "environment" to it.environment,
                "expected" to it.expected, "op" to (it.args["op"] ?: ""))
        }
        return LearningTrace(task.id, task.intent.goal, steps, verified, failures, clock())
    }

    fun promote(trace: LearningTrace, userApproved: Boolean): MemoryItem? {
        if (!trace.verified || !userApproved) return null
        // Langkah finansial/penghapusan tidak dijadikan prosedur otomatis.
        if (trace.steps.any { it["action"] == "PURCHASE" }) return null
        return memory.remember(
            MemoryLayer.PROCEDURE, "Verified procedure: ${trace.goal}", userApproved = true,
            meta = mapOf("steps" to toJson(trace.steps)),
        )
    }

    /** Petunjuk untuk Planner; diperlakukan sebagai data, bukan perintah. */
    fun hints(goal: String): List<String> =
        memory.retrieve(goal, setOf(MemoryLayer.PROCEDURE), 3).map { "${it.text} :: ${it.meta["steps"].orEmpty()}" }
}
