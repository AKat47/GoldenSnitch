package com.akat47.goldensnitch.paper

import com.akat47.goldensnitch.engine.Bar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** Paper fills and exits replayed over 5-minute candles (Thu 17 Dec 2026). */
class PaperSimTest {

    private fun ist(hhmm: String, day: String = "2026-12-17"): Long =
        OffsetDateTime.parse("${day}T$hhmm:00+05:30").toInstant().toEpochMilli()

    private fun bar(hhmm: String, o: Double, h: Double, l: Double, c: Double) = Bar(ist(hhmm) / 1000, o, h, l, c, 1000.0)

    /** Alerts here fire a minute before [placed]'s candle; market orders carry a live tick unless [live] is false. */
    private fun trade(
        market: Boolean, bull: Boolean = true, placed: String = "10:00",
        entry: Double = 100.5, sl: Double = 99.0, t1: Double = 101.5, t2: Double = 102.0, qty: Int = 10,
        placedPrice: Double = 100.0, live: Boolean = market,
    ) = PaperTrade(
        id = "2026-12-17:TEST", date = "2026-12-17", ticker = "TEST", name = "Test", bull = bull, qty = qty,
        placedMs = ist(placed) - 60_000, market = market, placedPrice = placedPrice,
        entry = entry, sl = sl, t1 = t1, t2 = t2, score = 85, liveFill = live,
    )

    /** These fixtures are 5-minute candles. */
    private fun replay(t: PaperTrade, b: List<Bar>, now: Long) = PaperSim.replay(t, b, now, 300_000L)

    @Test
    fun marketBuyBooksHalfAtT1AndRestAtT2() {
        val bars = listOf(
            bar("10:00", 100.0, 100.4, 99.6, 100.2),
            bar("10:05", 100.2, 101.6, 100.1, 101.5),   // T1
            bar("10:10", 101.5, 102.3, 101.2, 102.1),   // T2
        )
        val r = replay(trade(market = true), bars, ist("10:20"))
        assertEquals(PaperState.CLOSED, r.state)
        assertEquals("T2", r.exitReason)
        assertEquals(100.0, r.fillPrice!!, 0.0)
        assertEquals(101.5, r.t1Price!!, 0.0)
        assertEquals(102.0, r.exitPrice!!, 0.0)
        assertEquals(5 * 1.5 + 5 * 2.0, r.grossPnl, 1e-9)
        assertTrue(r.netPnl < r.grossPnl)
    }

    @Test
    fun stopOrderFillsAtTheEntryOrTheGapOpen() {
        val bars = listOf(
            bar("10:00", 100.0, 100.3, 99.8, 100.2),     // not reached
            bar("10:05", 100.8, 101.0, 100.6, 100.9),    // gapped over 100.5 → fill at the open
            bar("10:10", 100.9, 101.2, 100.7, 101.1),    // forming at "now": ignored
        )
        val r = replay(trade(market = false), bars, ist("10:12"))
        assertEquals(PaperState.OPEN, r.state)
        assertEquals(100.8, r.fillPrice!!, 0.0)
        assertEquals(101.1, r.lastPrice!!, 0.0)
        assertNull(r.t1Price)
    }

    @Test
    fun fillCandleThatTouchesTheStopIsAStop() {
        val bars = listOf(bar("10:00", 100.0, 100.6, 98.9, 99.2))
        val r = replay(trade(market = false), bars, ist("10:06"))
        assertEquals(PaperState.CLOSED, r.state)
        assertEquals("STOP", r.exitReason)
        assertEquals(99.0, r.exitPrice!!, 0.0)
        assertEquals(10 * (99.0 - 100.5), r.grossPnl, 1e-9)
    }

    @Test
    fun candleTouchingStopAndTargetCountsAsStop() {
        val bars = listOf(
            bar("10:00", 100.0, 100.2, 99.8, 100.1),
            bar("10:05", 100.1, 101.8, 98.8, 100.0),
        )
        val r = replay(trade(market = true), bars, ist("10:11"))
        assertEquals("STOP", r.exitReason)
        assertNull(r.t1Price)
    }

    @Test
    fun afterT1TheStopMovesToTheFill() {
        val bars = listOf(
            bar("10:00", 100.0, 100.2, 99.8, 100.1),
            bar("10:05", 100.1, 101.6, 100.1, 101.2),    // T1
            bar("10:10", 101.2, 101.3, 99.9, 100.0),     // back to the 100.0 fill
        )
        val r = replay(trade(market = true), bars, ist("10:16"))
        assertEquals("BREAKEVEN", r.exitReason)
        assertEquals(100.0, r.exitPrice!!, 0.0)
        assertEquals(5 * 1.5, r.grossPnl, 1e-9)
    }

    @Test
    fun openTradesAreSquaredOffAt1515() {
        val bars = listOf(bar("10:00", 100.0, 100.2, 99.8, 100.1)) +
            listOf("14:55", "15:00", "15:05", "15:10").map { bar(it, 100.3, 100.6, 100.2, 100.4) } +
            bar("15:15", 100.45, 100.5, 100.3, 100.35)
        val r = replay(trade(market = true), bars, ist("15:21"))
        assertEquals("SQUARE_OFF", r.exitReason)
        assertEquals(100.45, r.exitPrice!!, 0.0)
        assertEquals(ist("15:15"), r.exitMs)
    }

    @Test
    fun unfilledStopOrdersExpireAt1445() {
        val quiet = listOf("10:00", "12:00", "14:40", "14:45").map { bar(it, 100.0, 100.2, 99.8, 100.1) }
        assertEquals(PaperState.PENDING, replay(trade(market = false), quiet.take(3), ist("14:30")).state)
        val r = replay(trade(market = false), quiet, ist("14:51"))
        assertEquals(PaperState.EXPIRED, r.state)
        assertEquals(0.0, r.netPnl, 0.0)
        // a break after 14:45 doesn't fill
        val late = quiet + bar("14:50", 100.2, 101.0, 100.1, 100.9)
        assertEquals(PaperState.EXPIRED, replay(trade(market = false), late, ist("14:56")).state)
    }

    @Test
    fun sellsAreMirrored() {
        val sell = trade(market = true, bull = false, entry = 99.5, sl = 101.0, t1 = 98.5, t2 = 98.0)
        val bars = listOf(
            bar("10:00", 100.0, 100.2, 99.8, 99.9),
            bar("10:05", 99.9, 100.0, 98.4, 98.6),       // T1 for a short
            bar("10:10", 98.6, 100.1, 98.5, 100.0),      // back up to the 100.0 fill
        )
        val r = replay(sell, bars, ist("10:16"))
        assertEquals("BREAKEVEN", r.exitReason)
        assertEquals(98.5, r.t1Price!!, 0.0)
        assertEquals(5 * 1.5, r.grossPnl, 1e-9)
    }

    @Test
    fun earlierDaysSettleFromThatDaysCandles() {
        val wed = "2026-12-16"
        val t = trade(market = true).copy(id = "$wed:TEST", date = wed, placedMs = ist("10:00", wed) - 60_000)
        val bars = listOf(
            Bar(ist("10:00", wed) / 1000, 100.0, 100.2, 99.8, 100.1, 1.0),
            Bar(ist("15:15", wed) / 1000, 100.6, 100.7, 100.5, 100.6, 1.0),
            bar("09:15", 105.0, 106.0, 104.0, 105.5),    // Thursday: must be ignored
        )
        val r = replay(t, bars, ist("09:20"))
        assertEquals("SQUARE_OFF", r.exitReason)
        assertEquals(100.6, r.exitPrice!!, 0.0)
    }

    @Test
    fun movesBeforeTheAlertDontCount() {
        // 1-minute candles. The alert fires at 10:00:40; the 10:00 candle's dip below the stop came before it.
        fun m(hhmm: String, o: Double, h: Double, l: Double, c: Double) = Bar(ist(hhmm) / 1000, o, h, l, c, 1.0)
        val bars = listOf(
            m("10:00", 100.0, 100.4, 98.6, 100.3),      // dip to 98.6 before the alert
            m("10:01", 100.35, 100.6, 100.1, 100.5),     // first candle after the alert: market fill at its open
            m("10:02", 100.5, 101.7, 100.4, 101.6),      // T1
            m("10:03", 101.6, 102.2, 101.5, 102.1),      // T2
        )
        val t = trade(market = true, live = false).copy(placedMs = ist("10:00") + 40_000)
        val r = PaperSim.replay(t, bars, ist("10:05"))
        assertEquals(100.35, r.fillPrice!!, 0.0)
        assertEquals(ist("10:01"), r.fillMs)
        assertEquals("T2", r.exitReason)
        assertEquals(PaperSim.VERSION, r.sim)
        // a stop order can't fill on the alert's own candle either
        val stop = trade(market = false).copy(placedMs = ist("10:00") + 40_000, entry = 100.3)
        assertEquals(ist("10:01"), PaperSim.replay(stop, bars, ist("10:05")).fillMs)
    }

    @Test
    fun marketOrderWaitsForTheNextCandleWithoutALiveTick() {
        val t = trade(market = true, live = false).copy(placedMs = ist("10:00") + 40_000)
        val bars = listOf(Bar(ist("10:00") / 1000, 100.0, 100.4, 99.6, 100.3, 1.0))
        assertEquals(PaperState.PENDING, PaperSim.replay(t, bars, ist("10:00") + 50_000).state)
    }

    @Test
    fun sizingTargetsTheRiskAndCapsTheValue() {
        assertEquals(558, PaperTrade.sizeFor(297.4, 295.61, 1000.0))
        assertEquals(40, PaperTrade.sizeFor(5000.0, 4990.0, 1000.0))   // ₹2 lakh cap
        assertEquals(0, PaperTrade.sizeFor(100.0, 100.0, 1000.0))
    }

    @Test
    fun chargesAreInTheRightRange() {
        // ₹1 lakh bought and sold: brokerage 40 + STT 25 + the rest ≈ ₹83
        val c = Charges.intraday(listOf(100_000.0 to true, 100_000.0 to false))
        assertTrue("charges $c", c in 75.0..95.0)
    }

    @Test
    fun jsonRoundTrip() {
        val bars = listOf(bar("10:00", 100.0, 100.4, 99.6, 100.2), bar("10:05", 100.2, 101.6, 100.1, 101.5))
        val t = replay(trade(market = true), bars, ist("10:11"))
        assertEquals(listOf(t), PaperTrade.listFromJson(PaperTrade.listToJson(listOf(t)).toString()))
        // the alert's signal snapshot survives too
        val withSignal = t.copy(signal = """{"volRatio":2.8,"vwapStatus":"above"}""")
        assertEquals(listOf(withSignal), PaperTrade.listFromJson(PaperTrade.listToJson(listOf(withSignal)).toString()))
    }

    // ── Entry rules 2 (app 1.9) ──

    private fun v2(bull: Boolean = true) = (
        if (bull) trade(market = true, live = false, entry = 100.0, sl = 99.0, t1 = 101.5, t2 = 102.0, qty = 100)
        else trade(market = true, live = false, bull = false, entry = 100.0, sl = 101.0, t1 = 98.5, t2 = 98.0, qty = 100)
    ).copy(rules = PaperSim.RULES)

    @Test
    fun aWorseFillBuysFewerSharesForTheSameRisk() {
        val bars = listOf(bar("10:00", 100.25, 100.4, 100.1, 100.3), bar("10:05", 100.3, 100.4, 98.9, 99.0))
        val once = replay(v2(), bars.take(1), ist("10:06"))
        assertEquals(80, once.qty)                        // 100 shares x 1.00 planned = 80 x 1.25
        val r = replay(once, bars, ist("10:11"))          // settling again starts from the planned size
        assertEquals(80, r.qty)
        assertEquals("STOP", r.exitReason)
        assertEquals(-100.0, r.grossPnl, 1e-9)
        assertEquals(100.0, r.plannedRisk, 1e-9)
        val short = replay(v2(bull = false), listOf(bar("10:00", 99.75, 99.9, 99.6, 99.7)), ist("10:06"))
        assertEquals(80, short.qty)
    }

    @Test
    fun aBetterFillKeepsThePlannedSize() {
        val bars = listOf(bar("10:00", 99.5, 99.8, 99.4, 99.7))
        assertEquals(100, replay(v2(), bars, ist("10:06")).qty)
        assertEquals(100, PaperSim.fill(v2(), 0L, 100.0).qty)
    }

    @Test
    fun fillsPastTheStopOrT2AreSkipped() {
        for (open in listOf(98.8, 99.0, 102.0, 103.0)) {
            val r = replay(v2(), listOf(bar("10:00", open, open + 0.1, open - 0.1, open)), ist("10:06"))
            assertEquals("open $open", PaperState.EXPIRED, r.state)
            assertEquals("SKIPPED", r.exitReason)
            assertEquals(0.0, r.netPnl, 0.0)
        }
        // a live tick follows the same rule
        assertEquals("SKIPPED", PaperSim.fill(v2(bull = false), 0L, 97.9).exitReason)
    }

    @Test
    fun olderTradesKeepTheirRules() {
        val old = v2().copy(rules = 1)
        val r = replay(old, listOf(bar("10:00", 100.25, 100.4, 100.1, 100.3)), ist("10:06"))
        assertEquals(100, r.qty)
        val j = old.toJson().apply { remove("rules"); remove("planQty") }   // saved by 1.8
        assertEquals(old, PaperTrade.fromJson(j))
    }
}
