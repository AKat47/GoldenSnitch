package com.akat47.goldensnitch.paper

import com.akat47.goldensnitch.engine.Bar
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Plays a paper order forward over the day's 5-minute candles. Pure and
 * repeatable: the same candles always give the same result, so it can be
 * re-run at any time (even after the phone killed the app) to settle a trade.
 *
 * Rules (version [VERSION])
 *  - Only candles that start after the alert count: what happened earlier in
 *    the alert's own candle can't fill or stop the trade. Trades settle on
 *    1-minute candles (5-minute as a fallback).
 *  - BUY/SELL NOW alerts fill at the Angel One live price taken when the alert
 *    fired, or else at the open of the next candle. STRONG alerts wait as a
 *    stop order at the plan's entry; a candle through it fills at the entry
 *    (or its open if it gapped through). Unfilled at 14:45: expired.
 *  - Entry rules 2 ([RULES], from app 1.9): a fill already past the stop or T2
 *    is skipped, and a fill further from the stop than planned buys fewer
 *    shares, so the loss at the stop stays at the planned risk. It also never
 *    uses more than the order's share of the total-exposure cap.
 *  - Exits: half at T1, then the stop moves to the fill price; the rest at T2,
 *    the stop, or the 15:15 square-off. A candle that touches both the stop
 *    and a target counts as the stop (we can't tell which came first).
 *  - On the candle that fills a stop order only the stop is checked.
 */
object PaperSim {

    /** No new fills from 14:45 (the app's no-new-entries time). */
    const val FILL_CUTOFF = Intraday.NEW_ENTRY_CUTOFF

    /** Intraday positions are closed at 15:15. */
    const val SQUARE_OFF = 15 * 60 + 15

    /** Settlement rules version; trades settled under an older one are re-settled. */
    const val VERSION = 2

    /** Entry rules given to new orders. Orders placed under older rules are never changed. */
    const val RULES = 2

    /** Opens [t] at [price], or cancels it when the setup is already over at that price. */
    fun fill(t: PaperTrade, atMs: Long, price: Double): PaperTrade {
        val open = t.copy(state = PaperState.OPEN, fillMs = atMs, fillPrice = price)
        if (t.rules < 2) return open
        val toStop = if (t.bull) price - t.sl else t.sl - price
        val pastT2 = if (t.bull) price >= t.t2 else price <= t.t2
        if (toStop <= 0 || pastT2) return t.copy(state = PaperState.EXPIRED, exitMs = atMs, exitReason = "SKIPPED")
        // The tiny allowance stops floating point from dropping a share when the fill equals the plan.
        val byRisk = floor(t.plannedRisk / toStop + 1e-6).toInt()
        val byValue = floor(min(PaperTrade.MAX_POSITION_VALUE, t.maxValue ?: Double.MAX_VALUE) / price + 1e-6).toInt()
        return open.copy(qty = minOf(t.planQty, byRisk, byValue).coerceAtLeast(1))
    }

    fun replay(t: PaperTrade, dayBars: List<Bar>, nowMs: Long, barMs: Long = 60_000L): PaperTrade {
        val BAR_MS = barMs
        val bars = dayBars.filter { Ist.dateStr(it.t * 1000) == t.date }.sortedBy { it.t }
        val last = bars.lastOrNull { it.t * 1000 <= nowMs }
        val done = bars.filter { it.t * 1000 + BAR_MS <= nowMs }     // finished candles only
        val after = done.filter { it.t * 1000 >= t.placedMs }        // candles that start after the alert
        var r = t.copy(
            qty = if (t.rules >= 2) t.planQty else t.qty,
            state = PaperState.PENDING, fillMs = null, fillPrice = null, t1Ms = null, t1Price = null,
            exitMs = null, exitPrice = null, exitReason = null, sim = VERSION,
            lastPrice = last?.close ?: t.lastPrice, lastMs = last?.t?.times(1000) ?: t.lastMs,
        )
        val bull = t.bull
        fun mins(b: Bar) = Ist.minsOf(b.t * 1000)
        fun ms(b: Bar) = b.t * 1000

        // ── Entry ──
        var startIdx: Int
        if (t.market && t.liveFill) {
            r = fill(r, t.placedMs, t.placedPrice)
            if (r.state == PaperState.EXPIRED) return r
            startIdx = 0
        } else if (t.market) {
            val b = after.firstOrNull()
            if (b == null) {
                // No candle after the alert yet; if the day is over there never will be.
                val over = Ist.dateStr(nowMs) != t.date || Ist.minsOf(nowMs) >= Intraday.MARKET_CLOSE + 15
                return if (over) r.copy(state = PaperState.EXPIRED, exitMs = t.placedMs, exitReason = "EXPIRED") else r
            }
            r = fill(r, ms(b), b.open)
            if (r.state == PaperState.EXPIRED) return r
            startIdx = 0
        } else {
            val i = after.indexOfFirst { b ->
                mins(b) < FILL_CUTOFF && (if (bull) b.high >= t.entry else b.low <= t.entry)
            }
            if (i < 0) {
                val cutoffMs = Ist.atMins(t.placedMs, FILL_CUTOFF)
                val pastCutoff = nowMs >= cutoffMs && (done.any { mins(it) >= FILL_CUTOFF } || Ist.dateStr(nowMs) != t.date)
                return if (pastCutoff) r.copy(state = PaperState.EXPIRED, exitMs = cutoffMs, exitReason = "EXPIRED") else r
            }
            val b = after[i]
            val price = if (bull) max(t.entry, b.open) else min(t.entry, b.open)
            r = fill(r, ms(b), price)
            if (r.state == PaperState.EXPIRED) return r
            // On the fill candle, only the stop can be judged.
            if (if (bull) b.low <= t.sl else b.high >= t.sl) {
                return r.copy(state = PaperState.CLOSED, exitMs = ms(b) + BAR_MS, exitPrice = t.sl, exitReason = "STOP")
            }
            startIdx = i + 1
        }
        val fill = r.fillPrice!!

        // ── Exits ──
        var stop = t.sl
        var stopReason = "STOP"
        for (k in startIdx until after.size) {
            val b = after[k]
            if (mins(b) >= SQUARE_OFF) {
                return r.copy(state = PaperState.CLOSED, exitMs = ms(b), exitPrice = b.open, exitReason = "SQUARE_OFF")
            }
            val endMs = ms(b) + BAR_MS
            // stop first (conservative), including a gap through it
            val gapStop = if (bull) b.open <= stop else b.open >= stop
            val touchStop = if (bull) b.low <= stop else b.high >= stop
            if (gapStop || touchStop) {
                return r.copy(
                    state = PaperState.CLOSED, exitMs = if (gapStop) ms(b) else endMs,
                    exitPrice = if (gapStop) b.open else stop, exitReason = stopReason,
                )
            }
            if (r.t1Price == null) {
                val hitT1 = if (bull) b.high >= t.t1 else b.low <= t.t1
                if (hitT1) {
                    val p = if (bull) max(t.t1, b.open) else min(t.t1, b.open)
                    r = r.copy(t1Ms = endMs, t1Price = p)
                    stop = fill
                    stopReason = "BREAKEVEN"
                }
            }
            if (r.t1Price != null) {
                val hitT2 = if (bull) b.high >= t.t2 else b.low <= t.t2
                if (hitT2) {
                    val p = if (bull) max(t.t2, b.open) else min(t.t2, b.open)
                    return r.copy(state = PaperState.CLOSED, exitMs = endMs, exitPrice = p, exitReason = "T2")
                }
            }
        }
        // Still open. If the day is over and the square-off candle is missing, close at the last price.
        val dayOver = Ist.dateStr(nowMs) != t.date || Ist.minsOf(nowMs) >= Intraday.MARKET_CLOSE + 15
        if (dayOver) {
            val lastDone = after.lastOrNull() ?: done.lastOrNull()
            val p = lastDone?.close ?: r.lastPrice ?: fill
            return r.copy(state = PaperState.CLOSED, exitMs = lastDone?.let { ms(it) + BAR_MS } ?: nowMs, exitPrice = p, exitReason = "SQUARE_OFF")
        }
        return r
    }
}
