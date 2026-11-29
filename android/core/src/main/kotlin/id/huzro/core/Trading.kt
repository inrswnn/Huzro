package id.huzro.core

import kotlin.math.abs

enum class TradeSide { BUY, SELL }
enum class TradeMode { PAPER, REAL }
enum class TradeStatus { OPEN, CLOSED, CANCELLED }

/**
 * One trading idea/position in the journal. The journal does NOT execute orders; it only records, calculates and learns.
 * REAL positions are only recorded after the owner has personally approved and executed the order in their app.
 */
data class Trade(
    val id: String,
    val symbol: String,
    val market: String,
    val side: TradeSide,
    val mode: TradeMode,
    val strategy: String,
    val thesis: String,
    val entry: Double,
    val stop: Double,
    val target: Double?,
    val size: Double,
    val openedAt: Long,
    val status: TradeStatus = TradeStatus.OPEN,
    val exit: Double? = null,
    val closedAt: Long? = null,
    val lesson: String = "",
) {
    val riskPerUnit get() = abs(entry - stop)
    /** Planned reward:risk ratio. */
    val plannedRR get() = target?.let { if (riskPerUnit == 0.0) null else abs(it - entry) / riskPerUnit }
    /** Result in multiples of R (+2 = profit of twice the risk). */
    val resultR: Double? get() = exit?.let { x ->
        if (riskPerUnit == 0.0) null else (if (side == TradeSide.BUY) x - entry else entry - x) / riskPerUnit
    }
    val pnlPct: Double? get() = exit?.let { x -> (if (side == TradeSide.BUY) x - entry else entry - x) / entry * 100 }

    fun describe(): String {
        val r = resultR?.let { " → ${fmt(it)}R" } ?: ""
        val rr = plannedRR?.let { " RR 1:${fmt(it)}" } ?: ""
        return "#$id ${mode.name.lowercase()} ${side.name} $symbol @${fmt(entry)} SL ${fmt(stop)}" +
            (target?.let { " TP ${fmt(it)}" } ?: "") + rr + " [$strategy] ${status.name.lowercase()}" +
            (exit?.let { " exit ${fmt(it)}" } ?: "") + r
    }

    fun toMap() = mapOf("id" to id, "sym" to symbol, "mkt" to market, "side" to side.name, "mode" to mode.name, "str" to strategy,
        "th" to thesis, "en" to entry, "sl" to stop, "tp" to target, "sz" to size, "at" to openedAt, "st" to status.name,
        "ex" to exit, "cl" to closedAt, "ls" to lesson)

    companion object {
        fun fmt(d: Double): String = if (d == Math.floor(d) && abs(d) < 1e12) d.toLong().toString() else String.format(java.util.Locale.US, "%.2f", d)
        fun fromMap(m: Map<String, Any?>): Trade? = runCatching {
            Trade(m["id"].toString(), m["sym"].toString(), m["mkt"]?.toString().orEmpty(), TradeSide.valueOf(m["side"].toString()),
                TradeMode.valueOf(m["mode"].toString()), m["str"].toString(), m["th"]?.toString().orEmpty(),
                (m["en"] as Number).toDouble(), (m["sl"] as Number).toDouble(), (m["tp"] as? Number)?.toDouble(),
                (m["sz"] as? Number)?.toDouble() ?: 0.0, (m["at"] as Number).toLong(),
                TradeStatus.valueOf(m["st"].toString()), (m["ex"] as? Number)?.toDouble(), (m["cl"] as? Number)?.toLong(),
                m["ls"]?.toString().orEmpty())
        }.getOrNull()
    }
}

data class StrategyStats(val strategy: String, val mode: TradeMode, val trades: Int, val wins: Int, val losses: Int, val avgR: Double, val expectancyR: Double) {
    val winRate get() = if (trades == 0) 0.0 else wins * 100.0 / trades
    /** Learning conclusion that can be saved as a LEARNED memory. */
    fun lesson(minTrades: Int = 20): String {
        val base = "Strategi \"$strategy\" (${mode.name.lowercase()}): $trades trade, winrate ${Trade.fmt(winRate)}%, rata-rata ${Trade.fmt(avgR)}R, ekspektansi ${Trade.fmt(expectancyR)}R per trade."
        return base + when {
            trades < minTrades -> " Not enough data yet (needs $minTrades trades) — keep paper trading."
            expectancyR > 0.2 -> " Positive expectancy — may be proposed to the owner, still with small risk."
            expectancyR > 0 -> " Thin — fix the entry/exit rules before using real money."
            else -> " Negative expectancy — don't use it; change one rule, then retest."
        }
    }
}

class TradeRejected(msg: String) : Exception(msg)

/** Trading journal for learning one's own strategy through paper trades + statistical evaluation. */
class TradeJournal(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val trades = LinkedHashMap<String, Trade>()
    private var counter = 0

    init { load() }

    @Suppress("UNCHECKED_CAST")
    private fun load() {
        val list = runCatching { MiniJson.parse(read() ?: "[]") as? List<Map<String, Any?>> }.getOrNull() ?: return
        list.mapNotNull { Trade.fromMap(it) }.forEach { trades[it.id] = it; counter = maxOf(counter, it.id.toIntOrNull() ?: 0) }
    }
    private fun save() = write(toJson(trades.values.toList().takeLast(2000).map { it.toMap() }))

    /** Position size from risk: (capital x %risk) / stop distance. */
    fun positionSize(equity: Double, riskPct: Double, entry: Double, stop: Double): Double {
        val d = abs(entry - stop); if (d == 0.0 || equity <= 0 || riskPct <= 0) return 0.0
        return equity * riskPct / 100.0 / d
    }

    @Synchronized
    fun plan(symbol: String, side: TradeSide, entry: Double, stop: Double, target: Double?, strategy: String, thesis: String,
             market: String = "", mode: TradeMode = TradeMode.PAPER, size: Double = 0.0): Trade {
        if (symbol.isBlank()) throw TradeRejected("empty symbol")
        if (entry <= 0 || stop <= 0) throw TradeRejected("entry price & stop loss are required (stop loss is mandatory)")
        if (side == TradeSide.BUY && stop >= entry) throw TradeRejected("for BUY, the stop loss must be below entry")
        if (side == TradeSide.SELL && stop <= entry) throw TradeRejected("for SELL, the stop loss must be above entry")
        if (target != null) {
            if (side == TradeSide.BUY && target <= entry) throw TradeRejected("for BUY, the target must be above entry")
            if (side == TradeSide.SELL && target >= entry) throw TradeRejected("for SELL, the target must be below entry")
        }
        val t = Trade((++counter).toString(), symbol.trim().uppercase(), market.trim(), side, mode, strategy.trim().ifBlank { "unnamed" }.lowercase(),
            thesis.trim(), entry, stop, target, size, clock())
        trades[t.id] = t; save(); return t
    }

    @Synchronized
    fun close(id: String, exit: Double, lesson: String = ""): Trade {
        val t = trades[id] ?: throw TradeRejected("trade #$id not found")
        if (t.status != TradeStatus.OPEN) throw TradeRejected("trade #$id is already ${t.status.name.lowercase()}")
        if (exit <= 0) throw TradeRejected("invalid exit price")
        val c = t.copy(status = TradeStatus.CLOSED, exit = exit, closedAt = clock(), lesson = lesson.trim())
        trades[id] = c; save(); return c
    }

    @Synchronized
    fun cancel(id: String): Trade {
        val t = trades[id] ?: throw TradeRejected("trade #$id not found")
        val c = t.copy(status = TradeStatus.CANCELLED, closedAt = clock()); trades[id] = c; save(); return c
    }

    @Synchronized fun all(): List<Trade> = trades.values.toList()
    @Synchronized fun open(): List<Trade> = trades.values.filter { it.status == TradeStatus.OPEN }

    /** Statistics per strategy and mode; closed trades only. */
    @Synchronized
    fun stats(strategy: String? = null): List<StrategyStats> = trades.values
        .filter { it.status == TradeStatus.CLOSED && it.resultR != null && (strategy == null || it.strategy == strategy.lowercase().trim()) }
        .groupBy { it.strategy to it.mode }
        .map { (k, l) ->
            val rs = l.mapNotNull { it.resultR }
            val wins = rs.count { it > 0 }; val losses = rs.count { it <= 0 }
            val avgWin = rs.filter { it > 0 }.average().takeIf { !it.isNaN() } ?: 0.0
            val avgLoss = rs.filter { it <= 0 }.average().takeIf { !it.isNaN() } ?: 0.0
            val p = if (rs.isEmpty()) 0.0 else wins.toDouble() / rs.size
            StrategyStats(k.first, k.second, rs.size, wins, losses, rs.average(), p * avgWin + (1 - p) * avgLoss)
        }.sortedByDescending { it.expectancyR }

    /** Lessons from closed trades, recorded to memory so the agent understands the owner's strategy better. */
    @Synchronized
    fun lessons(): List<Pair<String, String>> = stats().map { "journal:${it.strategy}:${it.mode.name.lowercase()}" to it.lesson() }

    /** Write statistical conclusions to memory as LEARNED (fixed id -> updated, not duplicated). */
    fun learnInto(engine: MemoryEngine, now: Long = clock()) {
        for ((id, text) in lessons()) {
            val old = engine.get(id)
            engine.upsert(MemoryItem(id, MemoryLayer.LONG_TERM, text, old?.createdAt ?: now, null, null,
                mapOf("keys" to "trading strategi jurnal winrate"), MemoryType.SEMANTIC, "journal", 0.8, 0.7, Privacy.PERSONAL, now, Certainty.LEARNED))
        }
        all().filter { it.status == TradeStatus.CLOSED && it.lesson.isNotBlank() }.takeLast(50).forEach { t ->
            val id = "journal:lesson:${t.id}"
            if (engine.get(id) == null) engine.upsert(MemoryItem(id, MemoryLayer.LONG_TERM,
                "Trade lesson ${t.symbol} [${t.strategy}] (${Trade.fmt(t.resultR ?: 0.0)}R): ${t.lesson}", now, null, null,
                mapOf("keys" to "trading pelajaran ${t.symbol.lowercase()} ${t.strategy}"), MemoryType.EPISODIC, "journal", 0.7, 0.5,
                Privacy.PERSONAL, now, Certainty.OBSERVED))
        }
    }
}
