package com.akat47.goldensnitch.engine

import kotlin.math.abs
import kotlin.math.max

/**
 * Technical indicators ported line-for-line from the GoldenSnitch web app
 * (api/scan.js, api/intraday-scan.js, api/intraday-universe.js) so the
 * phone produces the same numbers the website did.
 */
object Indicators {

    /** Simple moving average; null until [period] values are available. */
    fun sma(arr: DoubleArray, period: Int): Array<Double?> = Array(arr.size) { i ->
        if (i < period - 1) null
        else {
            var sum = 0.0
            for (j in i - period + 1..i) sum += arr[j]
            sum / period
        }
    }

    /** EMA seeded with the SMA of the first [period] values. */
    fun ema(arr: DoubleArray, period: Int): Array<Double?> {
        val k = 2.0 / (period + 1)
        val out = arrayOfNulls<Double>(arr.size)
        var prev: Double? = null
        for (i in arr.indices) {
            val p = prev
            if (p == null) {
                if (i < period - 1) continue
                var s = 0.0
                var c = 0
                for (j in i - period + 1..i) { s += arr[j]; c++ }
                val seed = s / c
                prev = seed
                out[i] = seed
            } else {
                val next = arr[i] * k + p * (1 - k)
                prev = next
                out[i] = next
            }
        }
        return out
    }

    /** Wilder RSI. */
    fun rsi(arr: DoubleArray, period: Int = 14): Array<Double?> {
        val out = arrayOfNulls<Double>(arr.size)
        if (arr.size <= period) return out
        var ag = 0.0
        var al = 0.0
        for (i in 1..period) {
            val d = arr[i] - arr[i - 1]
            if (d > 0) ag += d else al -= d
        }
        ag /= period
        al /= period
        out[period] = 100 - 100 / (1 + ag / (if (al == 0.0) 0.0001 else al))
        for (i in period + 1 until arr.size) {
            val d = arr[i] - arr[i - 1]
            val g = if (d > 0) d else 0.0
            val l = if (d < 0) -d else 0.0
            ag = (ag * (period - 1) + g) / period
            al = (al * (period - 1) + l) / period
            out[i] = 100 - 100 / (1 + ag / (if (al == 0.0) 0.0001 else al))
        }
        return out
    }

    /** Cumulative VWAP from the first element (resets each session when fed one day). */
    fun vwap(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray, volumes: DoubleArray): DoubleArray {
        var cumTV = 0.0
        var cumVol = 0.0
        return DoubleArray(closes.size) { i ->
            val tp = (highs[i] + lows[i] + closes[i]) / 3
            cumTV += tp * volumes[i]
            cumVol += volumes[i]
            if (cumVol > 0) cumTV / cumVol else closes[i]
        }
    }

    private fun trueRange(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray) =
        DoubleArray(closes.size) { i ->
            if (i == 0) highs[i] - lows[i]
            else max(highs[i] - lows[i], max(abs(highs[i] - closes[i - 1]), abs(lows[i] - closes[i - 1])))
        }

    /** Wilder ATR series; null until [period] candles. */
    fun atrSeries(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray, period: Int = 14): Array<Double?> {
        val tr = trueRange(highs, lows, closes)
        val out = arrayOfNulls<Double>(tr.size)
        var v = 0.0
        for (i in tr.indices) {
            if (i < period - 1) continue
            if (i == period - 1) {
                var s = 0.0
                for (j in 0 until period) s += tr[j]
                v = s / period
            } else {
                v = (v * (period - 1) + tr[i]) / period
            }
            out[i] = v
        }
        return out
    }

    /** Final ATR value, or null when there aren't enough candles. */
    fun atr(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray, period: Int = 14): Double? =
        atrSeries(highs, lows, closes, period).lastOrNull()
}
