package id.nuckelavee.core

import kotlin.test.*

class TradingTest {
    private var store: String? = null
    private fun journal() = TradeJournal({ store }, { store = it }, { 1000L })

    @Test fun rejectsTradesWithoutValidStop() {
        val j = journal()
        assertFailsWith<TradeRejected> { j.plan("BBCA", TradeSide.BUY, 9000.0, 9100.0, 9500.0, "breakout", "") }
        assertFailsWith<TradeRejected> { j.plan("EURUSD", TradeSide.SELL, 1.10, 1.09, null, "macro", "") }
        assertFailsWith<TradeRejected> { j.plan("BTC", TradeSide.BUY, 100.0, 0.0, null, "trend", "") }
    }

    @Test fun computesRAndStatsAndPersists() {
        val j = journal()
        val a = j.plan("BBCA", TradeSide.BUY, 1000.0, 900.0, 1200.0, "Breakout", "volume naik")
        assertEquals(2.0, a.plannedRR!!, 1e-9)
        j.close(a.id, 1200.0, "sesuai rencana")
        val b = j.plan("TLKM", TradeSide.BUY, 1000.0, 950.0, 1100.0, "breakout", "")
        j.close(b.id, 950.0)
        val c = j.plan("XAUUSD", TradeSide.SELL, 2000.0, 2010.0, 1980.0, "global macro", "DXY naik")
        j.close(c.id, 1990.0)
        val s = j.stats("breakout").single()
        assertEquals(2, s.trades); assertEquals(50.0, s.winRate, 1e-9)
        assertEquals(0.5, s.avgR, 1e-9); assertEquals(0.5, s.expectancyR, 1e-9)
        assertEquals(1.0, j.stats("global macro").single().avgR, 1e-9)
        val again = journal()
        assertEquals(3, again.all().size)
        assertEquals(4, again.plan("ASII", TradeSide.BUY, 10.0, 9.0, null, "x", "").id.toInt())
    }

    @Test fun positionSizeFromRisk() {
        assertEquals(500.0, journal().positionSize(10_000_000.0, 1.0, 9000.0, 8800.0), 1e-9)
    }

    @Test fun learnsIntoMemoryWithoutDuplicates() {
        val j = journal(); val e = MemoryEngine()
        j.close(j.plan("BBCA", TradeSide.BUY, 100.0, 90.0, 120.0, "trend", "").id, 120.0, "jangan masuk saat gap up")
        j.learnInto(e); j.learnInto(e)
        val s = e.get("journal:trend:paper")!!
        assertEquals(Certainty.LEARNED, s.certainty)
        assertTrue(s.text.contains("Not enough data yet"))
        assertEquals(2, e.all().size)
        assertTrue(e.retrieve("strategi trading trend", MemoryLayer.values().toSet()).isNotEmpty())
    }

    @Test fun cannotCloseTwice() {
        val j = journal(); val t = j.plan("BTC", TradeSide.BUY, 100.0, 90.0, null, "dca", "")
        j.close(t.id, 110.0)
        assertFailsWith<TradeRejected> { j.close(t.id, 120.0) }
    }
}
