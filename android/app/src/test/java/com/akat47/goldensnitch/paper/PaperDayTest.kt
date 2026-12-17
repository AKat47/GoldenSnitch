package com.akat47.goldensnitch.paper

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Paper tab's day summary. */
class PaperDayTest {

    private fun t(
        tk: String, state: PaperState, fill: Double? = null, exit: Double? = null, last: Double? = null,
        t1: Double? = null, qty: Int = 10, date: String = "2026-12-17",
    ) = PaperTrade(
        id = "$date:$tk", date = date, ticker = tk, name = tk, bull = true, qty = qty, placedMs = 0L,
        market = true, placedPrice = 100.0, entry = 100.0, sl = 98.0, t1 = 103.0, t2 = 104.0, score = 85,
        state = state, fillPrice = fill, t1Price = t1, exitPrice = exit, lastPrice = last,
        exitReason = if (state == PaperState.CLOSED) "T2" else null,
    )

    @Test
    fun sumsTodayOnly() {
        val trades = listOf(
            t("WIN", PaperState.CLOSED, fill = 100.0, exit = 104.0, t1 = 103.0),
            t("LOSS", PaperState.CLOSED, fill = 100.0, exit = 98.0),
            t("OPEN", PaperState.OPEN, fill = 200.0, last = 202.0),
            t("WAIT", PaperState.PENDING),
            t("GONE", PaperState.EXPIRED),
            t("OLD", PaperState.CLOSED, fill = 500.0, exit = 510.0, date = "2026-12-16"),
        )
        val d = PaperDay.of(trades, "2026-12-17")
        assertEquals(1, d.won)
        assertEquals(1, d.lost)
        assertEquals(1, d.open)
        assertEquals(1, d.waiting)
        assertEquals(1, d.cancelled)
        assertEquals(5, d.total)
        assertEquals(3, d.filled)
        assertEquals(10 * 100.0 + 10 * 100.0 + 10 * 200.0, d.invested, 1e-9)
        assertEquals(10 * 202.0, d.inMarket, 1e-9)
        assertEquals(trades[0].netPnl + trades[1].netPnl, d.closedPnl, 1e-9)
        assertEquals(trades[2].netPnl, d.openPnl, 1e-9)
        assertEquals(d.closedPnl + d.openPnl, d.net, 1e-9)
    }

    @Test
    fun emptyDay() {
        val d = PaperDay.of(emptyList(), "2026-12-17")
        assertEquals(0, d.total)
        assertEquals(0.0, d.invested, 0.0)
        assertEquals(0.0, d.net, 0.0)
    }
}
