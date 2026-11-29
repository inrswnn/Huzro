package id.huzro.core

data class Boundary(
    val action: ActionKind? = null,
    val environment: String? = null,
    val topic: String? = null,
    val zone: Zone,
)

data class PolicyResult(val decision: Decision, val reason: String)

/**
 * Autonomy Governor + Risk & Permission Engine (sections 13-14).
 * Principle: the strictest policy wins. Technical capability is not authorisation.
 */
class PolicyEngine(private val boundaries: List<Boundary> = emptyList()) {

    private val sensitiveActions = setOf(
        ActionKind.SEND, ActionKind.PUBLISH, ActionKind.PURCHASE,
        ActionKind.DELETE, ActionKind.CONFIGURE,
    )

    fun decide(step: Step, autonomy: Autonomy): PolicyResult {
        var zone = Zone.AUTONOMOUS
        for (b in boundaries) if (matches(b, step)) zone = maxOf(zone, b.zone)
        if (zone == Zone.RESTRICTED) {
            return PolicyResult(Decision.DENY, "Forbidden zone: ${step.title}")
        }

        var decision = Decision.ALLOW
        var reason = "Allowed by policy"

        fun raise(d: Decision, why: String) {
            if (d > decision) { decision = d; reason = why }
        }

        if (zone == Zone.APPROVAL) raise(Decision.ASK, "Approval zone")
        if (step.origin == Origin.EXTERNAL) {
            raise(Decision.ASK, "Instruction comes from external content (information, not authority)")
        }
        if (step.action == ActionKind.PURCHASE || (step.financial ?: 0L) > 0L) {
            raise(Decision.ASK, "Financial commitments always need approval")
        }
        RiskClassifier.criticalReason(step)?.let { raise(Decision.ASK, "Critical action (${it.label}) always needs explicit approval") }
        if (step.risk == Risk.CRITICAL) raise(Decision.ASK, "Critical risk always needs explicit approval")

        val significant = step.consequential || step.risk >= Risk.MEDIUM || step.action in sensitiveActions
        when (autonomy) {
            Autonomy.AUTO ->
                if (step.risk >= Risk.HIGH) raise(Decision.ASK, "Risiko tinggi")
            Autonomy.SEMI_AUTO ->
                if (step.consequential || step.risk >= Risk.HIGH || step.action in sensitiveActions) {
                    raise(Decision.ASK, "Semi-auto mode: important actions need review")
                }
            Autonomy.PERMISSION ->
                if (significant) raise(Decision.ASK, "Ask mode: significant actions need approval")
        }
        return PolicyResult(decision, reason)
    }

    private fun matches(b: Boundary, s: Step): Boolean =
        (b.action == null || b.action == s.action) &&
            (b.environment == null || b.environment.equals(s.environment, true) || (b.environment.length >= 3 && s.environment.contains(b.environment, true))) &&
            (b.topic == null || b.topic == s.topic)
}
