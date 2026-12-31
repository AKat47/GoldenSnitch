package com.akat47.goldensnitch.paper

import com.akat47.goldensnitch.engine.IntradaySignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** Which alerts become paper trades. */
class PaperPlaceTest {

    private val now = OffsetDateTime.parse("2026-12-31T10:00:40+05:30").toInstant().toEpochMilli()

    private fun sig(tk: String) = IntradaySignal(
        ticker = tk, name = tk, ltp = 500.0, changePct = 1.0, gapPct = 0.0, vwap = 498.0, vwapStatus = "above",
        ema9 = 499.0, ema21 = 498.0, ema50 = 497.0, emaTrend = "bull", rsi = 60.0, atr = 3.0, atrPct = 0.6,
        volRatio = 2.5, volume = 1000.0, rs = 1.2, orbHigh = 499.0, orbLow = 495.0, orbStatus = "breakout",
        score = 95, signalType = "STRONG", direction = "BULL", entryState = "TRIGGER", tradeSignal = "BUY",
        volExceptional = false, entry = 500.0, sl = 497.0, t1 = 504.5, t2 = 506.0, rr = 2.0, candles = 20,
    )

    private fun place(list: List<PaperTrade>, vararg tk: String, trigger: Boolean = true, max: Int = 5) =
        PaperTrader.place(list, tk.map { sig(it) to trigger }, now, 1000.0, max)

    @Test
    fun strongAlertsAreNotTraded() {
        assertTrue(place(emptyList(), "A", trigger = false).isEmpty())
        val t = place(emptyList(), "A").single()
        assertTrue(t.market)
        assertEquals(333, t.qty)
        assertEquals(PaperSim.RULES, t.rules)
    }

    @Test
    fun theSixthTradeIsRecordedButNotOpened() {
        val l = place(emptyList(), "A", "B", "C", "D", "E", "F")
        assertEquals(5, l.count { it.active })
        assertEquals("MAX_OPEN", l.last().exitReason)
        assertEquals(0.0, l.last().netPnl, 0.0)
        // a finished trade frees its place
        val freed = l.map { if (it.ticker == "A") it.copy(state = PaperState.CLOSED, fillPrice = 500.0, exitPrice = 506.0) else it }
        assertTrue(place(freed, "G").last().active)
        assertEquals(6, place(emptyList(), "A", "B", "C", "D", "E", "F", max = 0).count { it.active })
    }

    @Test
    fun oneTradePerStockPerDay() {
        val l = place(emptyList(), "A")
        val closed = l.map { it.copy(state = PaperState.CLOSED, fillPrice = 500.0, exitPrice = 497.0) }
        assertEquals(closed, place(closed, "A"))
    }
}
