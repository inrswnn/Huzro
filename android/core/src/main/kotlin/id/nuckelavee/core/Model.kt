package id.nuckelavee.core

/** Mode otonomi (bagian 14 master prompt). */
enum class Autonomy { AUTO, SEMI_AUTO, PERMISSION }

enum class ActionKind { READ, NAVIGATE, FILL, CONFIGURE, SEND, PUBLISH, PURCHASE, DELETE, VERIFY }

/** Urutan = keparahan. CRITICAL: selalu butuh persetujuan eksplisit + pratinjau, tidak pernah auto-approve. */
enum class Risk { LOW, MEDIUM, HIGH, CRITICAL }

/** Urutan enum dipakai sebagai tingkat keketatan: AUTONOMOUS < APPROVAL < RESTRICTED. */
enum class Zone { AUTONOMOUS, APPROVAL, RESTRICTED }

/** Urutan enum = keketatan: ALLOW < ASK < DENY. */
enum class Decision { ALLOW, ASK, DENY }

/** Prioritas eksekusi: Native -> API -> UI (bagian 19). Urutan enum = prioritas. */
enum class Method { NATIVE, API, UI }

/** Siklus status aksi di State & Evidence Ledger (bagian 21). */
enum class StepState { PLANNED, AUTHORIZED, ATTEMPTED, OBSERVED, VERIFIED, COMPLETED, FAILED, UNKNOWN }

/** Asal instruksi. Konten eksternal adalah informasi, bukan otoritas (bagian 15). */
enum class Origin { USER, SYSTEM, EXTERNAL }

data class Step(
    val id: String,
    val title: String,
    val action: ActionKind,
    val environment: String,
    val risk: Risk = Risk.LOW,
    val consequential: Boolean = false,
    val topic: String? = null,
    /** Nilai finansial (rupiah) bila ada; > 0 selalu memicu persetujuan. */
    val financial: Long? = null,
    val origin: Origin = Origin.USER,
    /** Hasil yang diharapkan; dipakai Verifier untuk membandingkan dengan realitas. */
    val expected: String = "",
    /** Parameter eksekusi, mis. op=click_text, text=Kirim. */
    val args: Map<String, String> = emptyMap(),
)

/** Intent Contract (bagian 7). */
data class IntentContract(
    val goal: String,
    val desiredOutcome: String,
    val constraints: List<String> = emptyList(),
    /** Kosong = semua jenis aksi diizinkan oleh kontrak (tetap lewat kebijakan). */
    val allowedActions: Set<ActionKind> = emptySet(),
    val restrictedActions: Set<ActionKind> = emptySet(),
    val risk: Risk = Risk.LOW,
    val autonomy: Autonomy = Autonomy.SEMI_AUTO,
    val successCriteria: String = "",
    val stopConditions: List<String> = emptyList(),
)

/** Task Contract (bagian 12): batas operasional eksekusi. */
data class TaskContract(
    val id: String,
    val intent: IntentContract,
    val steps: List<Step>,
    val maxAttemptsPerStep: Int = 2,
    /** Anggaran total percobaan eksekusi (bagian 25). */
    val budgetExecutions: Int = 50,
)

enum class TaskStatus { COMPLETED, STOPPED, BLOCKED, DENIED_BY_USER, FAILED, DEADLOCK, BUDGET_EXCEEDED, NEEDS_USER, NEEDS_REPLAN }

data class TaskResult(
    val status: TaskStatus,
    val taskId: String,
    val verifiedSteps: List<String>,
    val message: String,
)
