package com.akat47.goldensnitch.engine

import kotlin.math.floor

data class CrossEvent(
    val date: String,
    val golden: Boolean,
    val price: Double,
)

data class GoldenResult(
    val ticker: String,
    val name: String,
    val isGolden: Boolean,
    val sma50: Double,
    val sma200: Double,
    val spreadPct: Double,
    val lastCross: CrossEvent?,
    val daysSince: Int?,
    val pctSince: Double?,
    val ltp: Double,
    /** Date of the latest daily candle used. */
    val asOf: String,
    /** Gap between the averages (% of the 200-day) ten sessions ago. */
    val spread10: Double? = null,
    /** % change of the 50-day average over the last ten sessions. */
    val slope50: Double? = null,
    /** % change of the 200-day average over the last ten sessions. */
    val slope200: Double? = null,
    /** Average daily turnover over 20 sessions, ₹ crore. */
    val turnoverCr: Double? = null,
    /** Sessions until the 50-day would cross above the 200-day if the price held at today's close (≤ 40). */
    val crossIn: Int? = null,
) {
    val isFresh: Boolean get() = daysSince != null && daysSince <= 5

    /**
     * Below the 200-day but on its way up to it: the 50-day is rising, the gap
     * has narrowed over ten sessions, the stock trades ₹5 Cr+ a day and, if the
     * price holds, the cross comes within [NEARING_SESSIONS] sessions.
     */
    val isNearing: Boolean get() =
        !isGolden && crossIn != null && crossIn <= NEARING_SESSIONS &&
            (slope50 ?: 0.0) > 0 && spread10 != null && spreadPct > spread10 && (turnoverCr ?: 0.0) >= MIN_TURNOVER_CR

    val priceAbove200: Boolean get() = ltp > sma200
    val priceAbove50: Boolean get() = ltp > sma50

    companion object {
        const val NEARING_SESSIONS = 20
        const val MIN_TURNOVER_CR = 5.0
    }
}

/** 50/200-day SMA crossover analysis — port of analyseSymbol() in api/scan.js. */
object GoldenCross {

    fun analyse(
        ticker: String,
        name: String,
        closes: DoubleArray,
        dates: List<String>,
        nowMs: Long,
        volumes: DoubleArray? = null,
    ): GoldenResult? {
        if (closes.size < 201) return null
        val sma50 = Indicators.sma(closes, 50)
        val sma200 = Indicators.sma(closes, 200)
        val n = closes.size - 1

        val cur50 = sma50[n]
        val cur200 = sma200[n]
        if (cur50 == null || cur200 == null || !cur50.truthy() || !cur200.truthy()) return null
        val isGolden = cur50 > cur200

        var lastCross: CrossEvent? = null
        for (i in n downTo 1) {
            val a = sma50[i]
            val b = sma200[i]
            val pa = sma50[i - 1]
            val pb = sma200[i - 1]
            if (a == null || b == null || pa == null || pb == null) continue
            if (!a.truthy() || !b.truthy() || !pa.truthy() || !pb.truthy()) continue
            val wasBull = pa > pb
            val isBull = a > b
            if (wasBull != isBull) {
                lastCross = CrossEvent(dates[i], isBull, closes[i])
                break
            }
        }

        val daysSince = lastCross?.let {
            floor((nowMs - utcMidnightMs(it.date)) / 86_400_000.0).toInt()
        }
        val pctSince = lastCross?.let { (closes[n] - it.price) / it.price * 100 }

        val back = n - 10
        val p50 = sma50.getOrNull(back)
        val p200 = sma200.getOrNull(back)
        val spread10 = if (p50.truthy() && p200.truthy()) ((p50!! - p200!!) / p200 * 100).r2() else null
        val slope50 = if (p50.truthy()) ((cur50 - p50!!) / p50 * 100).r2() else null
        val slope200 = if (p200.truthy()) ((cur200 - p200!!) / p200 * 100).r2() else null
        val turnoverCr = volumes?.takeIf { it.size == closes.size && it.size >= 20 }?.let { v ->
            var t = 0.0
            for (i in n - 19..n) t += closes[i] * v[i]
            (t / 20 / 1e7).r1()
        }

        return GoldenResult(
            ticker = ticker,
            name = name,
            isGolden = isGolden,
            sma50 = cur50.r2(),
            sma200 = cur200.r2(),
            spreadPct = ((cur50 - cur200) / cur200 * 100).r2(),
            lastCross = lastCross,
            daysSince = daysSince,
            pctSince = pctSince?.r2(),
            ltp = closes[n],
            asOf = dates[n],
            spread10 = spread10,
            slope50 = slope50,
            slope200 = slope200,
            turnoverCr = turnoverCr,
            crossIn = if (isGolden) null else sessionsToCross(closes, 40),
        )
    }

    /**
     * If every coming session closed at today's price, after how many sessions
     * would the 50-day average rise above the 200-day? Known prices drop out of
     * each average in order, so this is exact under that assumption. Null if
     * not within [maxSessions].
     */
    fun sessionsToCross(closes: DoubleArray, maxSessions: Int = 40): Int? {
        val n = closes.size - 1
        if (n < 200) return null
        val p = closes[n]
        var sum50 = 0.0
        var sum200 = 0.0
        for (i in n - 49..n) sum50 += closes[i]
        for (i in n - 199..n) sum200 += closes[i]
        for (k in 1..maxSessions) {
            // the oldest close leaves each window, today's price joins it
            sum50 += p - closes[n - 50 + k]
            sum200 += p - closes[n - 200 + k]
            if (sum50 / 50 > sum200 / 200) return k
        }
        return null
    }
}
