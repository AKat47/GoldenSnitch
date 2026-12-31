package com.akat47.goldensnitch.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A stock that passed the pre-market quality filter. */
data class UniverseStock(
    val ticker: String,
    val name: String,
    val prevClose: Double,
    val atrPct: Double,
    val atrAbs: Double,
    val avgTurnoverCr: Double,
    val avgDailyVol: Long,
)

/** One momentum signal (score ≥ 70). Field names follow the web app's JSON. */
data class IntradaySignal(
    val ticker: String,
    val name: String,
    val ltp: Double,
    val changePct: Double,
    val gapPct: Double,
    val vwap: Double?,
    val vwapStatus: String,          // above | below
    val ema9: Double?,
    val ema21: Double?,
    val ema50: Double?,
    val emaTrend: String,            // bull | weak-bull | bear | weak-bear
    val rsi: Double?,
    val atr: Double?,
    val atrPct: Double,
    val volRatio: Double,
    val volume: Double,
    val rs: Double?,
    val orbHigh: Double?,
    val orbLow: Double?,
    val orbStatus: String,           // breakout | breakdown | inside
    val score: Int,
    val signalType: String,          // STRONG | WATCH
    val direction: String,           // BULL | BEAR
    val entryState: String,          // DETECTED | WAITING_ENTRY | TRIGGER
    val tradeSignal: String?,        // BUY | SELL | null
    val volExceptional: Boolean,
    val entry: Double,
    val sl: Double,
    val t1: Double,
    val t2: Double,
    val rr: Double,
    val candles: Int,
    /** % change vs yesterday's close — what brokers show next to the price. */
    val dayChangePct: Double? = null,
) {
    val isStrong get() = signalType == "STRONG"
    val isBull get() = direction == "BULL"
    val isTrigger get() = entryState == "TRIGGER"
}

/**
 * Intraday momentum scanner v3 — a faithful port of api/intraday-universe.js
 * and scanSymbol() in api/intraday-scan.js.
 */
object Intraday {

    const val MARKET_OPEN = 9 * 60 + 15      // 09:15 IST
    const val NO_TRADE_END = 9 * 60 + 30     // 09:30 IST
    const val MARKET_CLOSE = 15 * 60 + 30    // 15:30 IST
    /** No new entries or alerts after 14:45 IST — brokers square off intraday positions from ~15:15. */
    const val NEW_ENTRY_CUTOFF = 14 * 60 + 45
    /** Candles a stock must close on the same side of VWAP before it counts as a signal (app default). */
    const val MIN_CANDLES_ON_SIDE = 3
    /**
     * Buys are skipped above this RSI (app default). In the 17-31 Dec 2026 paper
     * trades, buys above 65 averaged -0.42R and lost on every day.
     */
    const val MAX_BUY_RSI = 65.0

    /** Pre-market filter on ~65 days of daily candles. */
    fun qualify(ticker: String, name: String, rows: List<Bar>): UniverseStock? {
        if (rows.size < 20) return null
        val closes = DoubleArray(rows.size) { rows[it].close }
        val highs = DoubleArray(rows.size) { rows[it].high }
        val lows = DoubleArray(rows.size) { rows[it].low }
        val prevClose = closes.last()
        if (prevClose <= 100) return null

        val recent20 = rows.takeLast(20)
        var turnover = 0.0
        for (r in recent20) turnover += r.close * r.volume
        val avgTurnoverCr = turnover / 20 / 1e7
        if (avgTurnoverCr < 20) return null

        val atrVal = Indicators.atr(highs, lows, closes, 14)
        if (atrVal == null || !atrVal.truthy()) return null
        val atrPct = atrVal / prevClose * 100
        if (atrPct < 1.5 || atrPct > 8) return null

        var vol = 0.0
        for (r in recent20) vol += r.volume
        val avgDailyVol = vol / 20

        return UniverseStock(
            ticker = ticker,
            name = name,
            prevClose = prevClose.r2(),
            atrPct = atrPct.r2(),
            atrAbs = atrVal.r2(),
            avgTurnoverCr = avgTurnoverCr.r1(),
            avgDailyVol = Math.round(avgDailyVol),
        )
    }

    /** NIFTY % change since today's open, using the exchange's official open when known. */
    fun niftyChange(rows: List<Bar>, officialOpen: Double? = null): Double? {
        if (rows.isEmpty()) return null
        val first = rows.first()
        val open = if (officialOpen.truthy()) officialOpen!! else if (first.open.truthy()) first.open else first.close
        val current = rows.last().close
        return if (open.truthy()) (current - open) / open * 100 else 0.0
    }

    /**
     * Score one stock from ~2 days of 5-minute candles.
     * Returns null unless it clears every gate and scores ≥ 70.
     */
    fun scanSymbol(
        ticker: String,
        name: String,
        rows: List<Bar>,
        prevClose: Double?,
        avgDailyVol: Double?,
        niftyChange: Double?,
        nowMs: Long,
        minPrice: Double = 50.0,
        minAtrPct: Double = 0.5,
        entryAtMarketOnTrigger: Boolean = true,
        /**
         * NSE's official open price for today. Feeds often miss the opening
         * auction print, so the first candle's open (and the opening range)
         * can be wrong without it. Null keeps the web app's behaviour.
         */
        officialOpen: Double? = null,
        /** Require this many consecutive candles on the signal's side of VWAP (0 = web app behaviour). */
        minCandlesOnSide: Int = 0,
        /** Skip buys whose RSI is above this (80 = web app behaviour). */
        maxBuyRsi: Double = 80.0,
    ): IntradaySignal? {
        if (rows.size < 15) return null
        val today = Ist.dateStr(nowMs)

        val todayRows = rows.filter {
            Ist.dateStr(it.t * 1000) == today && Ist.minsOf(it.t * 1000) >= MARKET_OPEN
        }
        if (todayRows.size < 4) return null

        val tn = todayRows.size - 1
        val ltp = todayRows[tn].close
        if (ltp < (if (minPrice.truthy()) minPrice else 50.0)) return null

        // Indicators on all rows (yesterday warms up EMA-50 / RSI-14)
        val allCloses = DoubleArray(rows.size) { rows[it].close }
        val allHighs = DoubleArray(rows.size) { rows[it].high }
        val allLows = DoubleArray(rows.size) { rows[it].low }
        val n = rows.size - 1

        val ema9Arr = Indicators.ema(allCloses, 9)
        val ema21Arr = Indicators.ema(allCloses, 21)
        val ema50Arr = Indicators.ema(allCloses, 50)
        val rsiArr = Indicators.rsi(allCloses, 14)
        val atrArr = Indicators.atrSeries(allHighs, allLows, allCloses, 14)

        val curEMA9 = ema9Arr[n]
        val curEMA21 = ema21Arr[n]
        val curEMA50 = ema50Arr[n]
        val curRSI = rsiArr[n]
        val curATR = atrArr[n]

        if (curEMA9 == null || curEMA21 == null || !curEMA9.truthy() || !curEMA21.truthy()) return null

        val atrPct = if (curATR.truthy()) curATR!! / ltp * 100 else 0.0
        if (atrPct < (if (minAtrPct.truthy()) minAtrPct else 0.5)) return null

        // Today-only arrays (VWAP resets at the open)
        val tHighs = DoubleArray(todayRows.size) { todayRows[it].high }
        val tLows = DoubleArray(todayRows.size) { todayRows[it].low }
        val tCloses = DoubleArray(todayRows.size) { todayRows[it].close }
        val tVolumes = DoubleArray(todayRows.size) { todayRows[it].volume }
        val tOpens = DoubleArray(todayRows.size) { todayRows[it].open }

        val vwapArr = Indicators.vwap(tHighs, tLows, tCloses, tVolumes)
        val curVWAP = vwapArr[tn]

        // Volume: current candle vs average of up to 20 earlier candles today
        val volStart = max(0, tn - 20)
        val avgVol = if (tn > volStart) {
            var s = 0.0
            for (i in volStart until tn) s += tVolumes[i]
            s / (tn - volStart)
        } else {
            if (avgDailyVol.truthy()) avgDailyVol!! / 75 else 0.0
        }
        val volRatio = if (avgVol > 0) tVolumes[tn] / avgVol else 0.0

        // Opening range: candles before 09:30
        val orbCandles = todayRows.filter { Ist.minsOf(it.t * 1000) < NO_TRADE_END }
        var orbHigh: Double? = null
        var orbLow: Double? = null
        var orbBreakout = false
        var orbBreakdown = false
        val official = if (officialOpen.truthy()) officialOpen!! else null
        if (orbCandles.isNotEmpty()) {
            // The opening auction print belongs to the opening range even when the feed's candles miss it.
            val hi = if (official != null) max(orbCandles.maxOf { it.high }, official) else orbCandles.maxOf { it.high }
            val lo = if (official != null) min(orbCandles.minOf { it.low }, official) else orbCandles.minOf { it.low }
            orbHigh = hi
            orbLow = lo
            val volConfirmed = avgVol > 0 && tVolumes[tn] >= 2 * avgVol
            if (ltp > hi && volConfirmed) orbBreakout = true
            if (ltp < lo && volConfirmed) orbBreakdown = true
        }

        val todayOpen = official ?: if (tOpens[0].truthy()) tOpens[0] else tCloses[0]
        val gapPct = if (prevClose.truthy()) (todayOpen - prevClose!!) / prevClose * 100 else 0.0
        val changePct = if (todayOpen.truthy()) (ltp - todayOpen) / todayOpen * 100 else 0.0

        val rs: Double? = niftyChange?.let { changePct - it }

        val ema9g21 = curEMA9 > curEMA21
        val ema21g50: Boolean? = if (curEMA50.truthy()) curEMA21 > curEMA50!! else null
        val emaTrend = if (ema9g21) {
            if (ema21g50 == false) "weak-bull" else "bull"
        } else {
            if (ema21g50 == true) "weak-bear" else "bear"
        }

        val aboveVWAP = ltp > curVWAP
        val belowVWAP = ltp < curVWAP
        val isBull = aboveVWAP && ema9g21
        val isBear = belowVWAP && !ema9g21
        if (!isBull && !isBear) return null

        // Optional persistence check: a 1–2 candle poke above/below VWAP isn't a trend yet.
        if (minCandlesOnSide > 0) {
            var onSide = 0
            var i = tn
            while (i >= 0 && (if (isBull) tCloses[i] > vwapArr[i] else tCloses[i] < vwapArr[i])) { onSide++; i-- }
            if (onSide < minCandlesOnSide) return null
        }

        if (curRSI != null && (curRSI > 80 || curRSI < 20)) return null
        // Compared at the one decimal shown on screen.
        if (isBull && curRSI != null && curRSI.r1() > maxBuyRsi) return null

        // ── Scoring (0–100) ──
        var score = 0
        if (volRatio < 1.5) return null
        score += if (volRatio >= 2.0) 25 else 15
        val volExceptional = volRatio >= 3.0

        if (aboveVWAP && isBull) score += 20
        if (belowVWAP && isBear) score += 20

        if (rs != null) {
            if (isBull && rs > 1.0) score += 20
            else if (isBull && rs >= 0.0) score += 12
            else if (isBear && rs < -1.0) score += 20
            else if (isBear && rs <= 0.0) score += 12
        }

        if (isBull && orbBreakout) score += 20
        if (isBear && orbBreakdown) score += 20

        if (curEMA50.truthy()) {
            val e50 = curEMA50!!
            if (isBull && curEMA9 > curEMA21 && curEMA21 > e50) score += 10
            if (isBear && curEMA9 < curEMA21 && curEMA21 < e50) score += 10
        } else {
            if (isBull && curEMA9 > curEMA21) score += 5
            if (isBear && curEMA9 < curEMA21) score += 5
        }

        if (curRSI.truthy()) {
            val r = curRSI!!
            if (isBull && r >= 50 && r <= 70) score += 5
            if (isBear && r >= 30 && r <= 50) score += 5
        }

        if (score < 70) return null

        val signalType = if (score >= 80) "STRONG" else "WATCH"
        val direction = if (isBull) "BULL" else "BEAR"

        // ── Entry state machine ──
        val pbTol = 1.002
        val lookback = min(6, tn)
        val offset = n - tn

        fun nearSupport(i: Int): Boolean {
            val e9 = ema9Arr.getOrNull(offset + i)
            val vw = vwapArr[i]
            val r = todayRows[i]
            return if (isBull) {
                (e9 != null && r.low <= e9 * pbTol) || (r.low <= vw * pbTol)
            } else {
                (e9 != null && r.high >= e9 / pbTol) || (r.high >= vw / pbTol)
            }
        }

        var pulledBack = false
        for (i in (tn - lookback)..tn) {
            if (i >= 0 && nearSupport(i)) { pulledBack = true; break }
        }

        val prevCandle = todayRows.getOrNull(tn - 1)
        val cur = todayRows[tn]
        val brokeOut = if (prevCandle != null) {
            if (isBull) cur.high > prevCandle.high else cur.low < prevCandle.low
        } else false

        val entryState: String
        var tradeSignal: String? = null
        if (pulledBack && brokeOut) {
            entryState = "TRIGGER"
            tradeSignal = if (isBull) "BUY" else "SELL"
        } else if (pulledBack || nearSupport(tn)) {
            entryState = "WAITING_ENTRY"
        } else {
            entryState = "DETECTED"
        }

        // ── Risk (ATR-14 based) ──
        val atrVal = if (curATR.truthy()) curATR!! else ltp * 0.015
        val entry: Double
        val sl: Double
        val t1: Double
        val t2: Double
        // A TRIGGER means "act now", so its levels start from the current price.
        // Other states keep the web app's buy/sell-stop beyond the current candle.
        val atMarket = entryAtMarketOnTrigger && entryState == "TRIGGER"
        if (isBull) {
            val trigHigh = if (prevCandle != null) max(prevCandle.high, cur.high) else cur.high
            entry = if (atMarket) ltp.r2() else (trigHigh + 0.05).r2()
            sl = (entry - atrVal).r2()
            val risk = entry - sl
            t1 = (entry + 1.5 * risk).r2()
            t2 = (entry + 2.0 * risk).r2()
        } else {
            val trigLow = if (prevCandle != null) min(prevCandle.low, cur.low) else cur.low
            entry = if (atMarket) ltp.r2() else (trigLow - 0.05).r2()
            sl = (entry + atrVal).r2()
            val risk = sl - entry
            t1 = (entry - 1.5 * risk).r2()
            t2 = (entry - 2.0 * risk).r2()
        }
        val rr = (abs(t2 - entry) / abs(entry - sl)).r2()

        return IntradaySignal(
            ticker = ticker,
            name = name,
            ltp = ltp.r2(),
            changePct = changePct.r2(),
            gapPct = gapPct.r2(),
            vwap = if (curVWAP.truthy()) curVWAP.r2() else null,
            vwapStatus = if (aboveVWAP) "above" else "below",
            ema9 = curEMA9.r2(),
            ema21 = curEMA21.r2(),
            ema50 = if (curEMA50.truthy()) curEMA50!!.r2() else null,
            emaTrend = emaTrend,
            rsi = if (curRSI.truthy()) curRSI!!.r1() else null,
            atr = if (curATR.truthy()) curATR!!.r2() else null,
            atrPct = atrPct.r2(),
            volRatio = volRatio.r2(),
            volume = tVolumes[tn],
            rs = rs?.r2(),
            orbHigh = if (orbHigh.truthy()) orbHigh!!.r2() else null,
            orbLow = if (orbLow.truthy()) orbLow!!.r2() else null,
            orbStatus = if (orbBreakout) "breakout" else if (orbBreakdown) "breakdown" else "inside",
            score = score,
            signalType = signalType,
            direction = direction,
            entryState = entryState,
            tradeSignal = tradeSignal,
            volExceptional = volExceptional,
            entry = entry,
            sl = sl,
            t1 = t1,
            t2 = t2,
            rr = rr,
            candles = todayRows.size,
            dayChangePct = if (prevClose.truthy()) ((ltp - prevClose!!) / prevClose * 100).r2() else null,
        )
    }

    /**
     * Drops candles that hadn't closed by [nowMs]. Yahoo returns the candle
     * that is still forming; scoring it compares half a candle's volume with
     * full ones and makes triggers depend on when the scan happens to run.
     */
    fun completedOnly(rows: List<Bar>, nowMs: Long, intervalSec: Long = 300): List<Bar> =
        rows.filter { (it.t + intervalSec) * 1000 <= nowMs }

    /** Same ordering as the web app: score, then volume ratio. */
    val signalOrder: Comparator<IntradaySignal> =
        compareByDescending<IntradaySignal> { it.score }.thenByDescending { it.volRatio }
}
