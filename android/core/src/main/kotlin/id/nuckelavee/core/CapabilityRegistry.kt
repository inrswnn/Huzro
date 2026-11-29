package id.nuckelavee.core

data class Capability(
    val id: String,
    val method: Method,
    val actions: Set<ActionKind>,
    /** Kosong = semua environment. */
    val environments: Set<String> = emptySet(),
    val available: Boolean = true,
    val reliability: Double = 1.0,
    /** Kosong = semua op; bila diisi, hanya langkah dengan args["op"] di himpunan ini. */
    val ops: Set<String> = emptySet(),
)

/** Capability Registry + Skill/Execution Router (bagian 16-19): Native -> API -> UI. */
class CapabilityRegistry(private val caps: List<Capability>) {
    fun pick(step: Step): Capability? = candidates(step).firstOrNull()

    /** Urutan fallback: Native -> API -> UI, lalu keandalan (Graceful Degradation). */
    fun candidates(step: Step): List<Capability> =
        caps.filter {
            it.available && step.action in it.actions &&
                (it.environments.isEmpty() || step.environment in it.environments) &&
                (it.ops.isEmpty() || step.args["op"] in it.ops)
        }.sortedWith(compareBy<Capability>({ it.method.ordinal }, { -it.reliability }))
}
