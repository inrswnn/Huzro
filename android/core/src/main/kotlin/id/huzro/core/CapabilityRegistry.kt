package id.huzro.core

data class Capability(
    val id: String,
    val method: Method,
    val actions: Set<ActionKind>,
    /** Empty = every environment. */
    val environments: Set<String> = emptySet(),
    val available: Boolean = true,
    val reliability: Double = 1.0,
    /** Empty = every op; if set, only steps whose args["op"] is in this set. */
    val ops: Set<String> = emptySet(),
)

/** Capability Registry + Skill/Execution Router (sections 16-19): Native -> API -> UI. */
class CapabilityRegistry(private val caps: List<Capability>) {
    fun pick(step: Step): Capability? = candidates(step).firstOrNull()

    /** Fallback order: Native -> API -> UI, then reliability (graceful degradation). */
    fun candidates(step: Step): List<Capability> =
        caps.filter {
            it.available && step.action in it.actions &&
                (it.environments.isEmpty() || step.environment in it.environments) &&
                (it.ops.isEmpty() || step.args["op"] in it.ops)
        }.sortedWith(compareBy<Capability>({ it.method.ordinal }, { -it.reliability }))
}
