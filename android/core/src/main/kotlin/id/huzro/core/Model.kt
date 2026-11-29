package id.huzro.core

/** Autonomy mode (section 14 of the master prompt). */
enum class Autonomy { AUTO, SEMI_AUTO, PERMISSION }

enum class ActionKind { READ, NAVIGATE, FILL, CONFIGURE, SEND, PUBLISH, PURCHASE, DELETE, VERIFY }

/** Order = severity. CRITICAL: always requires explicit approval + preview, never auto-approved. */
enum class Risk { LOW, MEDIUM, HIGH, CRITICAL }

/** Enum order is used as the strictness level: AUTONOMOUS < APPROVAL < RESTRICTED. */
enum class Zone { AUTONOMOUS, APPROVAL, RESTRICTED }

/** Enum order = strictness: ALLOW < ASK < DENY. */
enum class Decision { ALLOW, ASK, DENY }

/** Execution priority: Native -> API -> UI (section 19). Enum order = priority. */
enum class Method { NATIVE, API, UI }

/** Action status lifecycle in the State & Evidence Ledger (section 21). */
enum class StepState { PLANNED, AUTHORIZED, ATTEMPTED, OBSERVED, VERIFIED, COMPLETED, FAILED, UNKNOWN }

/** Origin of an instruction. External content is information, not authority (section 15). */
enum class Origin { USER, SYSTEM, EXTERNAL }

data class Step(
    val id: String,
    val title: String,
    val action: ActionKind,
    val environment: String,
    val risk: Risk = Risk.LOW,
    val consequential: Boolean = false,
    val topic: String? = null,
    /** Financial value (rupiah) if any; > 0 always triggers approval. */
    val financial: Long? = null,
    val origin: Origin = Origin.USER,
    /** Expected outcome; used by the Verifier to compare against reality. */
    val expected: String = "",
    /** Execution parameters, e.g. op=click_text, text=Kirim. */
    val args: Map<String, String> = emptyMap(),
)

/** Intent Contract (section 7). */
data class IntentContract(
    val goal: String,
    val desiredOutcome: String,
    val constraints: List<String> = emptyList(),
    /** Empty = every action kind is allowed by the contract (still subject to policy). */
    val allowedActions: Set<ActionKind> = emptySet(),
    val restrictedActions: Set<ActionKind> = emptySet(),
    val risk: Risk = Risk.LOW,
    val autonomy: Autonomy = Autonomy.SEMI_AUTO,
    val successCriteria: String = "",
    val stopConditions: List<String> = emptyList(),
)

/** Task Contract (section 12): operational limits of execution. */
data class TaskContract(
    val id: String,
    val intent: IntentContract,
    val steps: List<Step>,
    val maxAttemptsPerStep: Int = 2,
    /** Total budget of execution attempts (section 25). */
    val budgetExecutions: Int = 50,
)

enum class TaskStatus { COMPLETED, STOPPED, BLOCKED, DENIED_BY_USER, FAILED, DEADLOCK, BUDGET_EXCEEDED, NEEDS_USER, NEEDS_REPLAN }

data class TaskResult(
    val status: TaskStatus,
    val taskId: String,
    val verifiedSteps: List<String>,
    val message: String,
)
