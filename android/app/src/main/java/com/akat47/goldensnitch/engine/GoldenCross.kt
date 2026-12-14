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
) {
    val isFresh: Boolean get() = daysSince != null && daysSince <= 5
}

/** 50/200-day SMA crossover analysis — port of analyseSymbol() in api/scan.js. */
object GoldenCross {

    fun analyse(
        ticker: String,
        name: String,
        closes: DoubleArray,
        dates: List<String>,
        nowMs: Long,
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
        )
    }
}
