package com.akat47.goldensnitch.engine

import com.akat47.goldensnitch.Market
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.marketNow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Rules added after the LALITHAA signal of 15 Dec 2026 (score 92 at 15:25):
 *  - NSE's official open belongs to the opening range (feeds can miss the auction print);
 *  - a stock must close on the signal's side of VWAP for a few candles;
 *  - change is shown vs yesterday's close;
 *  - nothing new after the 14:45 cut-off.
 * The fixture is a LALITHAA-like day scored by the ORIGINAL web-app engine
 * (android/tools/gen-lalithaa-fixture.js).
 */
class SignalRulesTest {

    private val f: JSONObject by lazy {
        JSONObject(javaClass.classLoader!!.getResourceAsStream("fixtures/lalithaa_like.json")!!.bufferedReader().readText())
    }

    private val rows: List<Bar> by lazy {
        val a = f.getJSONArray("rows")
        List(a.length()) { k ->
            val r = a.getJSONArray(k)
            Bar(r.getLong(0), r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getDouble(4), r.getDouble(5))
        }
    }

    private fun scan(officialOpen: Double? = null, minCandlesOnSide: Int = 0, maxBuyRsi: Double = 80.0) = Intraday.scanSymbol(
        ticker = "LALITHAA", name = "Lalithaa Jewellery Mart Limited", rows = rows,
        prevClose = f.getDouble("prevClose"), avgDailyVol = 9000.0 * 75, niftyChange = f.getDouble("niftyChange"),
        nowMs = f.getLong("nowMs"), entryAtMarketOnTrigger = false,
        officialOpen = officialOpen, minCandlesOnSide = minCandlesOnSide, maxBuyRsi = maxBuyRsi,
    )

    @Test
    fun withoutNewRulesMatchesWebApp() {
        val e = f.getJSONObject("expected")
        val got = scan()
        assertNotNull(got); got!!
        assertEquals(e.getInt("score"), got.score)
        assertEquals("breakout", got.orbStatus)
        assertEquals(e.getString("orbStatus"), got.orbStatus)
        assertEquals(e.getString("entryState"), got.entryState)
        assertEquals(e.getDouble("orbHigh"), got.orbHigh!!, 1e-9)
    }

    @Test
    fun officialOpenRemovesTheFalseBreakout() {
        val base = scan()!!
        val official = f.getDouble("officialOpen")
        assertTrue("feed's opening range sits below the official open", base.orbHigh!! < official)
        val fixed = scan(officialOpen = official)
        if (fixed == null) {
            // Without the 20 ORB points it no longer reaches 70.
            assertTrue(base.score - 20 < 70)
        } else {
            assertEquals("inside", fixed.orbStatus)
            assertEquals(official, fixed.orbHigh!!, 1e-9)
            assertEquals(base.score - 20, fixed.score)
        }
    }

    @Test
    fun officialOpenDrivesGapAndSinceOpenChange() {
        // Keep the breakout out of the picture by checking the arithmetic on a lower official open.
        val got = scan(officialOpen = 296.0)!!
        assertEquals(((296.0 - 290.65) / 290.65 * 100).r2(), got.gapPct, 1e-9)
        assertEquals(((got.ltp - 296.0) / 296.0 * 100).r2(), got.changePct, 1e-9)
    }

    @Test
    fun twoCandlesAboveVwapIsNotEnough() {
        assertNotNull(scan(minCandlesOnSide = 2))
        assertNull(scan(minCandlesOnSide = 3))
        assertNull(scan(minCandlesOnSide = Intraday.MIN_CANDLES_ON_SIDE))
    }

    @Test
    fun buysAboveTheRsiLimitAreSkipped() {
        val base = scan()!!
        assertTrue(base.isBull)
        val rsi = base.rsi!!
        assertNotNull(scan(maxBuyRsi = rsi))
        assertNull(scan(maxBuyRsi = rsi - 0.1))
    }

    @Test
    fun dayChangeIsVsYesterdaysClose() {
        val got = scan()!!
        assertEquals(((296.5 - 290.65) / 290.65 * 100).r2(), got.dayChangePct!!, 1e-9)
        assertEquals(2.01, got.dayChangePct!!, 1e-9)
    }

    @Test
    fun niftyChangeUsesOfficialOpen() {
        val bars = listOf(Bar(0, 100.0, 101.0, 99.0, 100.5, 1.0), Bar(300, 100.5, 102.0, 100.0, 101.0, 1.0))
        assertEquals(1.0, Intraday.niftyChange(bars)!!, 1e-9)
        assertEquals((101.0 - 102.0) / 102.0 * 100, Intraday.niftyChange(bars, officialOpen = 102.0)!!, 1e-9)
    }

    private fun istMs(hh: Int, mm: Int) =
        java.time.Instant.parse("2026-12-15T00:00:00Z").toEpochMilli() - Ist.OFFSET_MS + (hh * 60 + mm) * 60_000L

    @Test
    fun cutOffMakesLateScansReviewOnly() {
        fun scanAt(hh: Int, mm: Int, noTrade: Boolean = false) = IntradayScan(istMs(hh, mm), null, 1, 0, noTrade, emptyList())
        assertFalse(scanAt(14, 45).reviewOnly)
        assertTrue(scanAt(14, 50).reviewOnly)
        assertTrue(scanAt(15, 25).reviewOnly)
        assertFalse(scanAt(9, 20, noTrade = true).reviewOnly)
        assertFalse(scanAt(11, 0).reviewOnly)
    }

    @Test
    fun marketPhases() {
        assertEquals(Market.NO_TRADE, marketNow(istMs(9, 20)))
        assertEquals(Market.OPEN, marketNow(istMs(14, 45)))
        assertEquals(Market.ENTRIES_CLOSED, marketNow(istMs(14, 46)))
        assertEquals(Market.ENTRIES_CLOSED, marketNow(istMs(15, 30)))
        assertEquals(Market.CLOSED, marketNow(istMs(15, 31)))
    }
}
