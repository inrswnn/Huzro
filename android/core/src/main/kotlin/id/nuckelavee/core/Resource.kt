package id.nuckelavee.core

data class ResourceBudget(
    val maxMillis: Long = 300_000,
    val maxExecutions: Int = 50,
    val maxModelCalls: Int = 30,
    val maxTokens: Long = 200_000,
    val minBatteryPct: Int = 10,
)

class ResourceUsage(val startedAt: Long) {
    @Volatile var executions = 0
    @Volatile var modelCalls = 0
    @Volatile var tokens = 0L
}

enum class BudgetVerdict { OK, DEGRADE, ASK, STOP }

/** Resource & Cost Governor (bagian 25): OK -> DEGRADE (>80%) -> ASK (baterai rendah) -> STOP (>100%). */
class ResourceGovernor(
    private val budget: ResourceBudget = ResourceBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val battery: () -> Pair<Int, Boolean>? = { null }, // (persen, sedang mengisi)
) {
    fun check(u: ResourceUsage): Pair<BudgetVerdict, String> {
        val elapsed = clock() - u.startedAt
        if (elapsed > budget.maxMillis) return BudgetVerdict.STOP to "Task time ran out"
        if (u.executions > budget.maxExecutions) return BudgetVerdict.STOP to "Anggaran eksekusi habis"
        if (u.modelCalls > budget.maxModelCalls) return BudgetVerdict.STOP to "Model call budget used up"
        if (u.tokens > budget.maxTokens) return BudgetVerdict.STOP to "Anggaran token habis"
        battery()?.let { (pct, charging) ->
            if (!charging && pct < budget.minBatteryPct) return BudgetVerdict.ASK to "Low battery ($pct%)"
        }
        val ratio = maxOf(
            elapsed.toDouble() / budget.maxMillis, u.executions.toDouble() / budget.maxExecutions,
            u.modelCalls.toDouble() / budget.maxModelCalls, u.tokens.toDouble() / budget.maxTokens,
        )
        if (ratio > 0.8) return BudgetVerdict.DEGRADE to "Sumber daya hampir habis"
        return BudgetVerdict.OK to ""
    }
}
