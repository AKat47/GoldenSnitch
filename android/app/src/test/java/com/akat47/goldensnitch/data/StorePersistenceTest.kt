package com.akat47.goldensnitch.data

import android.app.Application
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.UniverseStock
import com.akat47.goldensnitch.live.LiveScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Scans must survive the app being closed: saved to disk and read back intact. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorePersistenceTest {

    /** Each test has its own app and files dir, so start from a fresh Store. */
    @Before
    fun resetStore() {
        Store::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    private fun sig(ticker: String, rr: Double = 1.5, volRatio: Double = 2.8) = IntradaySignal(
        ticker = ticker, name = "$ticker Ltd", ltp = 296.5, changePct = 0.1, gapPct = 1.91, vwap = 292.55,
        vwapStatus = "above", ema9 = 295.0, ema21 = 293.0, ema50 = null, emaTrend = "bull", rsi = 69.6,
        atr = 1.79, atrPct = 0.6, volRatio = volRatio, volume = 1.25e6, rs = 0.55, orbHigh = 296.4,
        orbLow = 290.1, orbStatus = "breakout", score = 92, signalType = "STRONG", direction = "BULL",
        entryState = "WAITING_ENTRY", tradeSignal = null, volExceptional = false, entry = 297.4,
        sl = 295.61, t1 = 300.08, t2 = 300.98, rr = rr, candles = 74, dayChangePct = 2.01,
    )

    @Test
    fun savedScanIsOnDiskAndReadsBack() {
        val app = RuntimeEnvironment.getApplication()
        val store = Store.get(app)
        val scan = IntradayScan(1_765_872_000_000L, 0.55, 248, 2, false, listOf(sig("LALITHAA"), sig("RELIANCE")))
        store.saveIntraday(scan)

        val file = File(app.filesDir, "intraday.json")
        assertTrue("intraday.json written", file.exists())
        assertEquals(scan, Store.intradayFrom(file.readText()))
        assertEquals(scan, store.intraday.value)
    }

    @Test
    fun nanValuesNeitherCrashNorLoseTheScan() {
        val app = RuntimeEnvironment.getApplication()
        val store = Store.get(app)
        // entry == sl makes rr NaN; a zero average volume makes the ratio infinite
        val scan = IntradayScan(1_765_872_300_000L, null, 248, 0, false, listOf(sig("ODD", rr = Double.NaN, volRatio = Double.POSITIVE_INFINITY), sig("OK")))
        store.saveIntraday(scan)
        assertEquals(2, store.intraday.value?.signals?.size)

        val back = Store.intradayFrom(File(app.filesDir, "intraday.json").readText())
        assertEquals(2, back.signals.size)
        assertTrue(back.signals[0].rr.isNaN())
        assertTrue(back.signals[0].volRatio.isNaN())
        assertEquals(1.5, back.signals[1].rr, 0.0)
        assertEquals(scan.atMs, back.atMs)
    }

    @Test
    fun universeAndGoldenRoundTrip() {
        val u = UniverseCache(
            "2026-12-17", 1_765_940_000_000L, 2444,
            listOf(UniverseStock("TCS", "Tata Consultancy", 3200.0, 1.9, 60.8, 900.0, 2_500_000L)),
        )
        assertEquals(u, Store.universeFrom(Store.universeJson(u).toString()))
        val g = GoldenScan(
            1_765_940_000_000L, 2444, 3,
            listOf(
                GoldenResult("UP", "Up Ltd", false, 512.4, 520.1, -1.48, null, null, null, 560.0, "2026-12-17",
                    spread10 = -3.1, slope50 = 2.2, slope200 = -0.3, turnoverCr = 11.5, crossIn = 7),
                GoldenResult("OLD", "Old scan", true, 100.0, 90.0, 11.11, null, null, null, 101.0, "2026-12-17"),
            ),
        )
        assertEquals(g, Store.goldenFrom(Store.goldenJson(g).toString()))
    }

    @Test
    fun autoScanAloneStartsTheMarketHoursScanner() {
        val app = RuntimeEnvironment.getApplication()
        val store = Store.get(app)
        store.updateSettings { it.copy(autoScan = true, liveMode = false) }
        assertTrue(LiveScheduler.enabled(app))
        assertFalse(LiveScheduler.angelEnabled(app))
        store.updateSettings { it.copy(autoScan = false, liveMode = false) }
        assertFalse(LiveScheduler.enabled(app))
        store.updateSettings { it.copy(autoScan = true) }
        assertNotNull(store.settings.value)
    }
}
