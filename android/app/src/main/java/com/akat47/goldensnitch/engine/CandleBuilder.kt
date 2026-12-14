package com.akat47.goldensnitch.engine

import kotlin.math.max
import kotlin.math.min

/**
 * Builds 5-minute OHLCV candles for one instrument from live ticks.
 *
 * Volume comes from the exchange's running total for the day, so each
 * candle's volume is how much that total grew while the candle was open.
 * History from the REST API can be merged in at any time ([seed]); it wins
 * over live candles for the minutes it covers, and the forming candle's
 * volume is re-derived from the new day total so nothing is double counted.
 */
class CandleBuilder(private val intervalSec: Long = 300) {

    private val bars = ArrayList<Bar>()

    // Forming candle (formStart < 0 = none)
    private var formStart = -1L
    private var fo = 0.0
    private var fh = 0.0
    private var fl = 0.0
    private var fc = 0.0
    private var fv = 0.0

    // Running day volume at the last tick, and the day it belongs to
    private var lastCum: Long? = null
    private var cumDay: String? = null

    /** Completed candles, oldest first. */
    @Synchronized
    fun completed(): List<Bar> = ArrayList(bars)

    @Synchronized
    fun hasForming(): Boolean = formStart >= 0

    /** Start (epoch s) of the last completed candle, or null. */
    @Synchronized
    fun lastCompletedStart(): Long? = bars.lastOrNull()?.t

    /**
     * Merges REST candles. Only candles that had closed by [nowMs] are kept;
     * they replace any live candles for the same minutes.
     */
    @Synchronized
    fun seed(history: List<Bar>, nowMs: Long) {
        val done = history.filter { (it.t + intervalSec) * 1000 <= nowMs }.sortedBy { it.t }
        if (done.isEmpty()) return
        val lastHist = done.last().t
        val newerLive = bars.filter { it.t > lastHist }
        bars.clear()
        bars.addAll(done)
        bars.addAll(newerLive)
        if (formStart in 0..lastHist) formStart = -1L
        val cum = lastCum
        if (formStart >= 0 && cum != null && cumDay == dayOf(formStart)) {
            fv = max(0.0, (cum - completedVolumeOn(cumDay!!)).toDouble())
        }
    }

    /** Feeds one trade/quote tick. Ticks outside 09:15–15:30 IST are ignored. */
    @Synchronized
    fun onTick(timeMs: Long, price: Double, dayVolume: Long?) {
        if (price <= 0.0 || price.isNaN()) return
        val mins = Ist.minsOf(timeMs)
        if (mins < Intraday.MARKET_OPEN || mins >= Intraday.MARKET_CLOSE) return
        val sec = timeMs / 1000
        val bucket = sec - Math.floorMod(sec, intervalSec)

        if (formStart >= 0 && bucket > formStart) closeForming()
        if (formStart >= 0 && bucket < formStart) return          // late tick for an older candle
        if (bars.isNotEmpty() && bucket <= bars.last().t) return  // already covered by history

        val day = Ist.dateStr(timeMs)
        val dVol: Double = when {
            dayVolume == null -> 0.0
            lastCum == null || cumDay != day -> max(0L, dayVolume - completedVolumeOn(day)).toDouble()
            else -> max(0L, dayVolume - lastCum!!).toDouble()
        }
        if (dayVolume != null) {
            lastCum = dayVolume
            cumDay = day
        }

        if (formStart < 0) {
            formStart = bucket
            fo = price; fh = price; fl = price; fc = price; fv = dVol
        } else {
            fh = max(fh, price)
            fl = min(fl, price)
            fc = price
            fv += dVol
        }
    }

    /** Closes the forming candle once its 5 minutes are over. Returns true if one closed. */
    @Synchronized
    fun closeIfDue(nowMs: Long): Boolean {
        if (formStart < 0 || (formStart + intervalSec) * 1000 > nowMs) return false
        closeForming()
        return true
    }

    private fun closeForming() {
        bars += Bar(formStart, fo, fh, fl, fc, fv)
        formStart = -1L
        if (bars.size > MAX_BARS) bars.subList(0, bars.size - MAX_BARS).clear()
    }

    private fun completedVolumeOn(day: String): Long {
        var s = 0.0
        for (i in bars.indices.reversed()) {
            val d = dayOf(bars[i].t)
            if (d == day) s += bars[i].volume else if (d < day) break
        }
        return s.toLong()
    }

    private fun dayOf(epochSec: Long) = Ist.dateStr(epochSec * 1000)

    companion object {
        /** About 8 sessions of 5-minute candles. */
        const val MAX_BARS = 600
    }
}
