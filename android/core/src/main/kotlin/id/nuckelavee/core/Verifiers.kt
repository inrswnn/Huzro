package id.nuckelavee.core

/** Verifikasi berbasis bukti layar: 'expected' harus tampak. Tanpa expected -> tidak konklusif, bukan sukses. */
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
