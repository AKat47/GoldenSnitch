package com.akat47.goldensnitch.ui

import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.engine.IntradaySignal

/** One line of "why it scored N": what was measured and the points it earned out of [max]. */
data class ScoreFactor(val name: String, val value: String, val points: Int, val max: Int)

/**
 * The engine's scoring, re-derived from a signal's fields so the detail sheet
 * can show where each point came from. Mirrors [com.akat47.goldensnitch.engine.Intraday]
 * (volume 25, VWAP 20, relative strength 20, opening range 20, EMA trend 10, RSI 5);
 * a test checks the parts add up to the engine's score.
 */
fun scoreFactors(s: IntradaySignal): List<ScoreFactor> {
    val bull = s.isBull
    fun truthy(x: Double?) = x != null && x != 0.0

    val vol = if (s.volRatio >= 2.0) 25 else 15

    val vwap = if ((bull && s.vwapStatus == "above") || (!bull && s.vwapStatus == "below")) 20 else 0

    val rs = s.rs
    val rsPts = when {
        rs == null -> 0
        bull && rs > 1.0 -> 20
        bull && rs >= 0.0 -> 12
        !bull && rs < -1.0 -> 20
        !bull && rs <= 0.0 -> 12
        else -> 0
    }

    val orb = if ((bull && s.orbStatus == "breakout") || (!bull && s.orbStatus == "breakdown")) 20 else 0

    val e9 = s.ema9
    val e21 = s.ema21
    val e50 = s.ema50
    val ema = if (e9 == null || e21 == null) 0 else if (truthy(e50)) {
        if ((bull && e9 > e21 && e21 > e50!!) || (!bull && e9 < e21 && e21 < e50!!)) 10 else 0
    } else {
        if ((bull && e9 > e21) || (!bull && e9 < e21)) 5 else 0
    }

    val r = s.rsi
    val rsi = if (truthy(r) && ((bull && r!! in 50.0..70.0) || (!bull && r!! in 30.0..50.0))) 5 else 0

    return listOf(
        ScoreFactor("Volume", "${Fmt.ratio(s.volRatio)} usual", vol, 25),
        ScoreFactor("VWAP", (if (s.vwapStatus == "above") "Above " else "Below ") + (s.vwap?.let { Fmt.num(it) } ?: ""), vwap, 20),
        ScoreFactor("vs NIFTY", rs?.let { Fmt.pct(it) } ?: "—", rsPts, 20),
        ScoreFactor(
            "Opening range",
            when (s.orbStatus) {
                "breakout" -> "Broke above" + (s.orbHigh?.let { " ${Fmt.num(it)}" } ?: "")
                "breakdown" -> "Broke below" + (s.orbLow?.let { " ${Fmt.num(it)}" } ?: "")
                else -> "Inside"
            },
            orb, 20,
        ),
        ScoreFactor("EMA trend", s.emaTrend.replace('-', ' ').replaceFirstChar { it.uppercase() }, ema, 10),
        ScoreFactor("RSI", r?.let { Fmt.num(it, 1) } ?: "—", rsi, 5),
    )
}
