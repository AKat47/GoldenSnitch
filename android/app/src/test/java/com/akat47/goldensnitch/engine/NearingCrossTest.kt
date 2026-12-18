package com.akat47.goldensnitch.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Stocks whose 50-day average is closing in on the 200-day. */
class NearingCrossTest {

    /** Brute force: append today's close k times and recompute both averages. */
    private fun bruteForce(closes: DoubleArray, max: Int): Int? {
        for (k in 1..max) {
            val ext = closes + DoubleArray(k) { closes.last() }
            val s50 = Indicators.sma(ext, 50).last()!!
            val s200 = Indicators.sma(ext, 200).last()!!
            if (s50 > s200) return k
        }
        return null
    }

    @Test
    fun projectionMatchesBruteForce() {
        val rnd = Random(7)
        var checked = 0
        var crossing = 0
        repeat(300) {
            // a downtrend that turns up, with noise
            var p = 500.0
            val n = 320
            val turn = 200 + rnd.nextInt(100)
            val closes = DoubleArray(n) { i ->
                p *= 1 + (if (i < turn) -0.002 else 0.004 + rnd.nextDouble() * 0.004) + (rnd.nextDouble() - 0.5) * 0.02
                p
            }
            val s50 = Indicators.sma(closes, 50).last()!!
            val s200 = Indicators.sma(closes, 200).last()!!
            if (s50 > s200) return@repeat
            val got = GoldenCross.sessionsToCross(closes, 40)
            assertEquals(bruteForce(closes, 40), got)
            checked++
            if (got != null) crossing++
        }
        assertTrue("checked $checked", checked > 50)
        assertTrue("some crossing $crossing", crossing > 5)
    }

    private fun approaching(): Pair<DoubleArray, DoubleArray> {
        // 270 sessions sliding from 600 to ~438, then 50 rising to ~499: 50-day 2.2% under the 200-day, ~9 sessions out
        val closes = DoubleArray(320) { i -> if (i < 270) 600.0 - i * 0.6 else (600.0 - 269 * 0.6) + (i - 269) * 1.2 }
        val vols = DoubleArray(320) { 200_000.0 }   // ~₹10 Cr a day near the end
        return closes to vols
    }

    @Test
    fun aStockClimbingTowardTheCrossIsNearing() {
        val (c, v) = approaching()
        val dates = List(c.size) { "2026-01-01" }
        val r = GoldenCross.analyse("UP", "Up Ltd", c, dates, 0L, v)!!
        assertFalse(r.isGolden)
        assertNotNull(r.crossIn)
        assertTrue((r.slope50 ?: 0.0) > 0)
        assertTrue(r.spreadPct > r.spread10!!)
        assertTrue((r.turnoverCr ?: 0.0) >= GoldenResult.MIN_TURNOVER_CR)
        assertTrue(r.isNearing)
        assertEquals(9, r.crossIn)
        assertTrue(r.priceAbove200)
    }

    @Test
    fun illiquidOrAlreadyGoldenIsNot() {
        val (c, v) = approaching()
        val dates = List(c.size) { "2026-01-01" }
        val thin = GoldenCross.analyse("THIN", "Thin", c, dates, 0L, DoubleArray(c.size) { 1_000.0 })!!
        assertFalse(thin.isNearing)
        val up = DoubleArray(320) { 100.0 + it }
        val g = GoldenCross.analyse("G", "G", up, dates, 0L, v)!!
        assertTrue(g.isGolden)
        assertNull(g.crossIn)
        assertFalse(g.isNearing)
    }
}
