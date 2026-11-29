package id.huzro.core

/** Verification based on screen evidence: 'expected' must be visible. Without expected -> inconclusive, not success. */
class ContainsVerifier : Verifier {
    override fun verify(step: Step, observation: Observation): Verdict {
        if (step.expected.isBlank()) {
            return if (step.action == ActionKind.READ && observation.snapshot.isNotBlank())
                Verdict(true, "Screen read (${observation.snapshot.length} characters)")
            else Verdict(false, "No observable 'expected' criteria", conclusive = false)
        }
        val ok = observation.snapshot.contains(step.expected, ignoreCase = true)
        return Verdict(ok, if (ok) "Visible: ${step.expected}" else "Not visible: ${step.expected}")
    }
}
