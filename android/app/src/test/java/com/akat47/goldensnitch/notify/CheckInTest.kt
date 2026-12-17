package com.akat47.goldensnitch.notify

import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.engine.IntradaySignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

/** The daily "first scan done" push. */
class CheckInTest {

    private fun ist(s: String): Long = OffsetDateTime.parse("$s+05:30").toInstant().toEpochMilli()

    private fun sig(t: String, score: Int, state: String) = IntradaySignal(
        ticker = t, name = t, ltp = 100.0, changePct = 1.0, gapPct = 0.5, vwap = 99.0, vwapStatus = "above",
        ema9 = 99.5, ema21 = 99.0, ema50 = null, emaTrend = "bull", rsi = 60.0, atr = 1.0, atrPct = 1.0,
        volRatio = 2.0, volume = 1e6, rs = 0.5, orbHigh = 99.8, orbLow = 98.0, orbStatus = "breakout",
        score = score, signalType = if (score >= 80) "STRONG" else "WATCH", direction = "BULL",
        entryState = state, tradeSignal = if (state == "TRIGGER") "BUY" else null, volExceptional = false,
        entry = 100.2, sl = 99.0, t1 = 102.0, t2 = 103.0, rr = 1.5, candles = 5,
    )

    @Test
    fun dueOnlyForARealScanToday() {
        val now = ist("2026-12-17T09:36:00")
        assertTrue(AlertEngine.checkInDue(IntradayScan(ist("2026-12-17T09:35:40"), 0.4, 248, 2, false, emptyList()), now))
        // 09:15–09:30 window, after 14:45, nothing fetched, yesterday, weekend
        assertFalse(AlertEngine.checkInDue(IntradayScan(ist("2026-12-17T09:20:00"), null, 0, 0, true, emptyList()), now))
        assertFalse(AlertEngine.checkInDue(IntradayScan(ist("2026-12-17T14:50:00"), 0.4, 248, 0, false, emptyList()), ist("2026-12-17T14:51:00")))
        assertFalse(AlertEngine.checkInDue(IntradayScan(ist("2026-12-17T09:35:40"), null, 248, 248, false, emptyList()), now))
        assertFalse(AlertEngine.checkInDue(IntradayScan(ist("2026-12-16T14:40:00"), 0.4, 248, 0, false, emptyList()), now))
        assertFalse(AlertEngine.checkInDue(IntradayScan(ist("2026-12-19T10:00:00"), 0.4, 248, 0, false, emptyList()), ist("2026-12-19T10:01:00")))
    }

    @Test
    fun saysSoWhenNothingQualifies() {
        val (title, body) = AlertEngine.checkInText(IntradayScan(ist("2026-12-17T09:35:40"), 0.42, 248, 2, false, emptyList()))
        assertEquals("✓ First scan done · 09:35", title)
        assertTrue(body, body.startsWith("246 stocks checked · no stock qualifies yet · NIFTY +0.42%."))
    }

    @Test
    fun summarisesWhatItFound() {
        val signals = listOf(sig("A", 90, "TRIGGER"), sig("B", 84, "WAITING_ENTRY"), sig("C", 72, "DETECTED"))
        val (_, body) = AlertEngine.checkInText(IntradayScan(ist("2026-12-17T09:35:40"), null, 248, 0, false, signals))
        assertTrue(body, body.startsWith("248 stocks checked · 3 signals (2 strong, 1 triggered)."))
    }
}
