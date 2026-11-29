package id.huzro.core

import kotlin.random.Random

/** Proof of voice ownership from the cloning engine. */
data class EnrollProof(val verified: Boolean, val similarity: Double, val reason: String)

/** Cloning engine (the user's own self-hosted server). synthesize output: PCM s16le mono 24 kHz. */
interface CloneEngine {
    suspend fun enroll(profileId: String, sample: ByteArray, challenge: ByteArray, phrase: String): EnrollProof
    suspend fun synthesize(profileId: String, text: String): ByteArray
    suspend fun delete(profileId: String)
}

class OwnerNotVerifiedException(reason: String) : Exception("Voice ownership not proven: $reason")
class VoiceNotPermittedException(msg: String) : Exception(msg)
class DisclosureRequiredException : Exception("The first utterance in a call must disclose the digital assistant")

/** Random phrase the voice owner must read LIVE; old recordings / other people's clips cannot be reused. */
object VoiceChallenge {
    private val words = listOf("lampu", "sungai", "kopi", "gunung", "pelangi", "jendela", "kereta", "bulan", "awan", "perahu",
        "kebun", "angin", "pintu", "batu", "hujan", "layar", "senja", "roti", "kapal", "bintang", "pasir", "tangga", "cermin", "daun")
    fun generate(random: Random = Random.Default, n: Int = 6): String = List(n) { words[random.nextInt(words.size)] }.joinToString(" ")
}

/**
 * Cloning system guard (section 35). Rules:
 * 1. Requires explicit consent + proof of voice ownership (live challenge phrase + speaker match).
 * 2. Use is limited per purpose; revoked -> the engine deletes the data.
 * 3. Text containing secrets / too long is rejected.
 * 4. Calls: the first utterance of every session must disclose the "digital assistant".
 * 5. Every synthesis is logged (without text content) in the ledger as an audit trail.
 */
class VoiceCloneService(
    private val store: VoiceProfileStore,
    private val engine: CloneEngine,
    private val ledger: EvidenceLedger,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxChars: Int = 600,
) {
    private val disclosed = mutableMapOf<String, Boolean>()

    suspend fun enroll(
        label: String, samplePath: String?, sample: ByteArray, challenge: ByteArray, phrase: String,
        consent: Boolean, uses: Set<VoiceUse>,
    ): VoiceProfile {
        if (!consent) throw ConsentRequiredException()
        require(phrase.isNotBlank()) { "Empty challenge phrase" }
        val p = store.enroll(label, samplePath, true, uses, ownerVerified = false)
        val proof = try { engine.enroll(p.id, sample, challenge, phrase) } catch (e: Exception) {
            store.delete(p.id); runCatching { engine.delete(p.id) }; throw e
        }
        if (!proof.verified) {
            store.delete(p.id); runCatching { engine.delete(p.id) }
            throw OwnerNotVerifiedException(proof.reason)
        }
        store.markVerified(p.id)
        ledger.record("voice/${p.id}/enroll", StepState.VERIFIED, "owner verified (similarity ${"%.2f".format(proof.similarity)})")
        return store.get(p.id)!!
    }

    suspend fun synthesize(profileId: String, text: String, use: VoiceUse, sessionId: String): ByteArray {
        if (!store.mayUseCloned(profileId, use)) throw VoiceNotPermittedException("Profile not allowed for $use, or not verified/revoked")
        if (text.isBlank() || text.length > maxChars) throw VoiceNotPermittedException("Text empty or too long")
        if (SecretFilter.containsSecret(text)) throw VoiceNotPermittedException("Text contains a secret; not spoken")
        if (use == VoiceUse.CALL_ASSISTANCE && disclosed[sessionId] != true) {
            if (!text.contains("asisten digital", ignoreCase = true)) throw DisclosureRequiredException()
            disclosed[sessionId] = true
        }
        val pcm = engine.synthesize(profileId, text)
        ledger.record("voice/$profileId/speak/${clock()}", StepState.OBSERVED, "use=$use chars=${text.length} bytes=${pcm.size}")
        return pcm
    }

    suspend fun revoke(profileId: String) {
        store.revoke(profileId)
        runCatching { engine.delete(profileId) } // the engine deletes the embedding and samples
        ledger.record("voice/$profileId/revoke", StepState.COMPLETED, "dicabut")
    }
}
