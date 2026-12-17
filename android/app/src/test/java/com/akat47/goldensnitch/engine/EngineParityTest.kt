package com.akat47.goldensnitch.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixtures were produced by running the ORIGINAL web-app code
 * (api/scan.js, api/intraday-universe.js, api/intraday-scan.js) on synthetic
 * candles — see android/tools/gen-fixtures.js. The Kotlin port must match.
 */
class EngineParityTest {

    private fun fixture(name: String): JSONObject {
        val stream = javaClass.classLoader!!.getResourceAsStream("fixtures/$name.json")
            ?: error("missing fixture $name")
        return JSONObject(stream.bufferedReader().readText())
    }

    private fun num(o: JSONObject, k: String): Double? = if (o.isNull(k)) null else o.getDouble(k)
    private fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.getString(k)

    private fun near(msg: String, expected: Double?, actual: Double?) {
        if (expected == null) { assertNull(msg, actual); return }
        assertNotNull(msg, actual)
        assertEquals(msg, expected, actual!!, 1e-6)
    }

    private fun doubles(a: JSONArray) = DoubleArray(a.length()) { a.getDouble(it) }

    @Test
    fun goldenCrossMatchesWebApp() {
        val f = fixture("golden")
        val nowMs = f.getLong("nowMs")
        val cases = f.getJSONArray("cases")
        var compared = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val closes = doubles(c.getJSONArray("closes"))
            val datesJ = c.getJSONArray("dates")
            val dates = List(datesJ.length()) { datesJ.getString(it) }
            val got = GoldenCross.analyse("T$i", "T$i", closes, dates, nowMs)
            if (c.isNull("expected")) { assertNull("case $i", got); continue }
            val e = c.getJSONObject("expected")
            assertNotNull("case $i", got); got!!
            assertEquals("case $i isGolden", e.getBoolean("isGolden"), got.isGolden)
            near("case $i sma50", num(e, "cur50"), got.sma50)
            near("case $i sma200", num(e, "cur200"), got.sma200)
            near("case $i spread", num(e, "spread"), got.spreadPct)
            near("case $i ltp", num(e, "ltp"), got.ltp)
            near("case $i pctSince", num(e, "pctSince"), got.pctSince)
            assertEquals("case $i daysSince", if (e.isNull("daysSince")) null else e.getInt("daysSince"), got.daysSince)
            if (e.isNull("lastCross")) assertNull("case $i lastCross", got.lastCross)
            else {
                val lc = e.getJSONObject("lastCross")
                assertEquals("case $i cross date", lc.getString("date"), got.lastCross!!.date)
                assertEquals("case $i cross type", lc.getString("type") == "golden", got.lastCross!!.golden)
                near("case $i cross price", lc.getDouble("price"), got.lastCross!!.price)
            }
            compared++
        }
        assertTrue("compared $compared", compared > 40)
    }

    @Test
    fun intradayUniverseMatchesWebApp() {
        val cases = fixture("universe").getJSONArray("cases")
        var qualified = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val rowsJ = c.getJSONArray("rows")
            val rows = List(rowsJ.length()) { k ->
                val r = rowsJ.getJSONArray(k)
                Bar(k.toLong(), r.getDouble(2), r.getDouble(0), r.getDouble(1), r.getDouble(2), r.getDouble(3))
            }
            val got = Intraday.qualify("STK$i", "STK$i", rows)
            if (c.isNull("expected")) { assertNull("case $i", got); continue }
            val e = c.getJSONObject("expected")
            assertNotNull("case $i", got); got!!
            near("case $i prevClose", num(e, "prevClose"), got.prevClose)
            near("case $i atrPct", num(e, "atrPct"), got.atrPct)
            near("case $i atrAbs", num(e, "atrAbs"), got.atrAbs)
            near("case $i turnover", num(e, "avgTurnoverCr"), got.avgTurnoverCr)
            assertEquals("case $i avgDailyVol", e.getLong("avgDailyVol"), got.avgDailyVol)
            qualified++
        }
        assertTrue("qualified $qualified", qualified > 5)
    }

    @Test
    fun intradayScanMatchesWebApp() {
        val f = fixture("intraday")
        val nowMs = f.getLong("nowMs")
        val cases = f.getJSONArray("cases")
        var signals = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val rowsJ = c.getJSONArray("rows")
            val rows = List(rowsJ.length()) { k ->
                val r = rowsJ.getJSONArray(k)
                Bar(r.getLong(0), r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getDouble(4), r.getDouble(5))
            }
            val got = Intraday.scanSymbol(
                ticker = "SYM$i", name = "SYM$i", rows = rows,
                prevClose = num(c, "prevClose"),
                avgDailyVol = num(c, "avgDailyVol"),
                niftyChange = num(c, "niftyChange"),
                nowMs = nowMs,
                entryAtMarketOnTrigger = false,   // the web app's levels
            )
            if (c.isNull("expected")) { assertNull("case $i should not signal", got); continue }
            val e = c.getJSONObject("expected")
            assertNotNull("case $i should signal", got); got!!
            val p = "case $i"
            assertEquals("$p score", e.getInt("score"), got.score)
            assertEquals("$p signalType", e.getString("signalType"), got.signalType)
            assertEquals("$p direction", e.getString("direction"), got.direction)
            assertEquals("$p entryState", e.getString("entryState"), got.entryState)
            assertEquals("$p tradeSignal", str(e, "tradeSignal"), got.tradeSignal)
            assertEquals("$p emaTrend", e.getString("emaTrend"), got.emaTrend)
            assertEquals("$p orbStatus", e.getString("orbStatus"), got.orbStatus)
            assertEquals("$p vwapStatus", e.getString("vwapStatus"), got.vwapStatus)
            assertEquals("$p volExceptional", e.getBoolean("volExceptional"), got.volExceptional)
            assertEquals("$p candles", e.getInt("candles"), got.candles)
            for (k in listOf("ltp", "changePct", "gapPct", "atrPct", "volRatio", "entry", "sl", "t1", "t2", "rr")) {
                near("$p $k", e.getDouble(k), when (k) {
                    "ltp" -> got.ltp; "changePct" -> got.changePct; "gapPct" -> got.gapPct
                    "atrPct" -> got.atrPct; "volRatio" -> got.volRatio; "entry" -> got.entry
                    "sl" -> got.sl; "t1" -> got.t1; "t2" -> got.t2; else -> got.rr
                })
            }
            near("$p vwap", num(e, "vwap"), got.vwap)
            near("$p ema9", num(e, "ema9"), got.ema9)
            near("$p ema21", num(e, "ema21"), got.ema21)
            near("$p ema50", num(e, "ema50"), got.ema50)
            near("$p rsi", num(e, "rsi"), got.rsi)
            near("$p atr", num(e, "atr"), got.atr)
            near("$p rs", num(e, "rs"), got.rs)
            near("$p orbHigh", num(e, "orbHigh"), got.orbHigh)
            near("$p orbLow", num(e, "orbLow"), got.orbLow)
            near("$p volume", e.getDouble("volume"), got.volume)
            // The detail sheet's "why it scored" breakdown must add up to the score.
            assertEquals("$p factors", got.score, com.akat47.goldensnitch.ui.scoreFactors(got).sumOf { it.points })
            signals++
        }
        assertTrue("signals $signals", signals > 30)
    }

    @Test
    fun triggerLevelsStartFromCurrentPrice() {
        val f = fixture("intraday")
        val nowMs = f.getLong("nowMs")
        val cases = f.getJSONArray("cases")
        var triggers = 0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val rowsJ = c.getJSONArray("rows")
            val rows = List(rowsJ.length()) { k ->
                val r = rowsJ.getJSONArray(k)
                Bar(r.getLong(0), r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getDouble(4), r.getDouble(5))
            }
            val got = Intraday.scanSymbol(
                "SYM$i", "SYM$i", rows, num(c, "prevClose"), num(c, "avgDailyVol"), num(c, "niftyChange"), nowMs,
            ) ?: continue
            if (got.entryState == "TRIGGER") {
                triggers++
                assertEquals("case $i entry = ltp", got.ltp, got.entry, 0.0)
                if (got.isBull) assertTrue(got.sl < got.entry && got.t1 > got.entry && got.t2 > got.t1)
                else assertTrue(got.sl > got.entry && got.t1 < got.entry && got.t2 < got.t1)
                assertEquals("case $i rr", 2.0, got.rr, 0.02)
            } else {
                // Non-trigger states keep the web app's stop-order levels.
                val web = Intraday.scanSymbol(
                    "SYM$i", "SYM$i", rows, num(c, "prevClose"), num(c, "avgDailyVol"), num(c, "niftyChange"), nowMs,
                    entryAtMarketOnTrigger = false,
                )!!
                assertEquals("case $i entry", web.entry, got.entry, 0.0)
            }
        }
        assertTrue("triggers $triggers", triggers > 0)
    }

    @Test
    fun istHelpers() {
        // 2026-12-14 09:15 IST == 03:45 UTC
        val ms = java.time.Instant.parse("2026-12-14T03:45:00Z").toEpochMilli()
        assertEquals("2026-12-14", Ist.dateStr(ms))
        assertEquals(9 * 60 + 15, Ist.minsOf(ms))
        assertEquals("09:15", Ist.hhmm(ms))
        assertEquals(1, Ist.dayOfWeek(ms))
        // 23:00 UTC on the 13th is already the 14th in India
        val late = java.time.Instant.parse("2026-12-13T23:00:00Z").toEpochMilli()
        assertEquals("2026-12-14", Ist.dateStr(late))
    }

    @Test
    fun roundingMatchesToFixed() {
        assertEquals(1.01, roundTo(1.005 + 1e-9, 2), 0.0)
        assertEquals(1.0, roundTo(1.005, 2), 0.0)      // 1.005 is 1.00499… in binary, like JS
        assertEquals(-2.35, roundTo(-2.345678, 2), 0.0)
        assertEquals(12.3, roundTo(12.25, 1), 0.0)     // exact tie rounds away from zero
    }
}
