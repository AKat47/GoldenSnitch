package com.akat47.goldensnitch.data

import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.engine.IntradaySignal
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime

/** Intraday plans end with the session: untriggered ones expire at 15:30. */
class PlanExpiryTest {

    private fun ist(s: String): Long = OffsetDateTime.parse("$s+05:30").toInstant().toEpochMilli()

    private fun sig(state: String) = IntradaySignal(
        ticker = "LALITHAA", name = "Lalithaa Jewellery", ltp = 296.5, changePct = 0.1, gapPct = 1.91, vwap = 292.55,
        vwapStatus = "above", ema9 = 295.0, ema21 = 293.0, ema50 = null, emaTrend = "bull", rsi = 69.6,
        atr = 1.79, atrPct = 0.6, volRatio = 2.8, volume = 1.25e6, rs = 0.55, orbHigh = 296.4, orbLow = 290.1,
        orbStatus = "breakout", score = 92, signalType = "STRONG", direction = "BULL", entryState = state,
        tradeSignal = if (state == "TRIGGER") "BUY" else null, volExceptional = false,
        entry = 297.4, sl = 295.61, t1 = 300.08, t2 = 300.98, rr = 1.5, candles = 74,
    )

    private val waiting = sig("WAITING_ENTRY")
    private val detected = sig("DETECTED")
    private val triggered = sig("TRIGGER")
    private fun scanAt(t: String) = IntradayScan(ist(t), 0.5, 248, 0, false, listOf(waiting, detected, triggered))

    @Test
    fun plansStandUntilTheClose() {
        val scan = scanAt("2026-12-17T11:42:00")   // Thursday
        assertEquals(ist("2026-12-17T15:30:00"), scan.closesAtMs)
        assertEquals(PlanStatus.ACTIVE, scan.planStatus(waiting, ist("2026-12-17T11:45:00")))
        assertEquals(PlanStatus.ACTIVE, scan.planStatus(triggered, ist("2026-12-17T15:29:59")))
    }

    @Test
    fun untriggeredPlansExpireAtTheClose() {
        val scan = scanAt("2026-12-17T11:42:00")
        val close = ist("2026-12-17T15:30:00")
        assertEquals(PlanStatus.EXPIRED, scan.planStatus(waiting, close))
        assertEquals(PlanStatus.EXPIRED, scan.planStatus(detected, close))
        assertEquals(PlanStatus.CLOSED, scan.planStatus(triggered, close))
        // and stay that way the next morning
        assertEquals(PlanStatus.EXPIRED, scan.planStatus(waiting, ist("2026-12-18T09:20:00")))
    }

    @Test
    fun lateScansAreReviewOnlyThenExpire() {
        val scan = scanAt("2026-12-17T14:50:00")
        assertEquals(PlanStatus.REVIEW_ONLY, scan.planStatus(waiting, ist("2026-12-17T15:00:00")))
        assertEquals(PlanStatus.EXPIRED, scan.planStatus(waiting, ist("2026-12-17T15:31:00")))
    }

    @Test
    fun weekendScansAreClosedFromTheStart() {
        val scan = scanAt("2026-12-19T10:00:00")   // Saturday
        assertEquals(PlanStatus.EXPIRED, scan.planStatus(waiting, ist("2026-12-19T10:01:00")))
    }

    @Test
    fun asOfShowsDateAndTimeInIst() {
        assertEquals("as of 17 Dec 11:42", Fmt.asOf(ist("2026-12-17T11:42:00")))
        assertEquals("as of 1 Jan 09:35", Fmt.asOf(ist("2027-01-01T09:35:00")))
    }
}
