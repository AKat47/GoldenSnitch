package com.akat47.goldensnitch

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.akat47.goldensnitch.data.AlertItem
import com.akat47.goldensnitch.data.GoldenScan
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.data.PlanStatus
import com.akat47.goldensnitch.paper.PaperState
import com.akat47.goldensnitch.paper.PaperTrade
import com.akat47.goldensnitch.data.PriceHistory
import com.akat47.goldensnitch.data.Settings
import com.akat47.goldensnitch.data.UniverseCache
import com.akat47.goldensnitch.data.angel.AngelCreds
import com.akat47.goldensnitch.live.LiveState
import com.akat47.goldensnitch.live.LiveStatus
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.engine.CrossEvent
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.ui.AlertsScreen
import com.akat47.goldensnitch.ui.Detail
import com.akat47.goldensnitch.ui.DetailContent
import com.akat47.goldensnitch.ui.GoldenScreen
import com.akat47.goldensnitch.ui.GoldenSnitchTheme
import com.akat47.goldensnitch.ui.IntradayScreen
import com.akat47.goldensnitch.ui.NearingScreen
import com.akat47.goldensnitch.ui.PaperScreen
import com.akat47.goldensnitch.paper.Quote
import com.akat47.goldensnitch.ui.PaperDetailContent
import com.akat47.goldensnitch.ui.SettingsScreen
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sin

/**
 * Renders the real screens with sample data to PNGs in build/screenshots/
 * (published by CI) so the layout can be reviewed without a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h860dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    // Monday 2026-12-14, 11:45 IST
    private val now = 1_797_228_900_000L

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent {
            GoldenSnitchTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { content() }
            }
        }
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    @Test
    fun intraday() = shot("1-intraday") {
        AppScaffold(Tab.INTRADAY, unread = 2, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(now), job = null, now = now,
                autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun intradayAfterCutoff() = shot("10-intraday-after-cutoff") {
        // 15:25 IST the same day: past the 14:45 cut-off
        val late = now + 3 * 3_600_000L + 40 * 60_000L
        AppScaffold(Tab.INTRADAY, unread = 0, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(late), job = null, now = late,
                autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-night-xxhdpi")
    fun intradayDark() = shot("2-intraday-dark") {
        AppScaffold(Tab.INTRADAY, unread = 0, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(now), job = null, now = now,
                autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun intradayEmpty() = shot("3-intraday-first-run") {
        AppScaffold(Tab.INTRADAY, unread = 0, onTab = {}) { p ->
            IntradayScreen(
                universe = null, scan = null, job = null, now = now,
                autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun golden() = shot("4-golden") {
        AppScaffold(Tab.GOLDEN, unread = 0, onTab = {}) { p ->
            GoldenScreen(Samples.golden(now), job = null, now = now, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p)
        }
    }

    @Test
    fun nearing() = shot("19-nearing") {
        AppScaffold(Tab.NEARING, unread = 0, onTab = {}) { p ->
            NearingScreen(Samples.nearing(now), job = null, now = now, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p)
        }
    }

    @Test
    fun nearingDetail() = shot("20-nearing-detail") {
        val r = Samples.nearing(now).results.first { it.ticker == "HDFCLIFE" }
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            DetailContent(Detail.Cross(r, nearing = true), Samples.dailyHistory(r), loading = false, modifier = Modifier.padding(top = 16.dp))
        }
    }

    @Test
    fun scanning() = shot("5-golden-scanning") {
        AppScaffold(Tab.GOLDEN, unread = 0, onTab = {}) { p ->
            GoldenScreen(
                Samples.golden(now), job = JobState("Scanning NSE stocks…", com.akat47.goldensnitch.data.Progress(812, 2134, 197)),
                now = now, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun detail() = shot("6-detail") {
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            DetailContent(Detail.Signal(Samples.signals[0], asOfMs = now - 3 * 60_000L), Samples.history(Samples.signals[0]), loading = false)
        }
    }

    /** The lower half of the sheet: trade plan ladder and the score breakdown. */
    @Test
    fun detailLower() = shot("06b-detail-lower") {
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            DetailContent(
                Detail.Signal(Samples.signals[3], asOfMs = now - 3 * 60_000L), Samples.history(Samples.signals[3]), loading = false,
                modifier = Modifier.verticalScroll(androidx.compose.foundation.ScrollState(100_000)),
            )
        }
    }

    /** Next morning: yesterday's plans that never triggered show as expired. */
    @Test
    fun intradayNextMorning() = shot("14-intraday-next-morning") {
        val nextMorning = now + (21 * 60 + 20) * 60_000L   // Tue 09:05
        AppScaffold(Tab.INTRADAY, unread = 0, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(now), job = null, now = nextMorning,
                autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun detailExpired() = shot("15-detail-expired") {
        val s = Samples.signals.first { !it.isTrigger }
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            DetailContent(Detail.Signal(s, PlanStatus.EXPIRED, now - 3 * 60_000L), Samples.history(s), loading = false)
        }
    }

    @Test
    fun alerts() = shot("7-alerts") {
        AppScaffold(Tab.ALERTS, unread = 0, onTab = {}) { p ->
            AlertsScreen(
                Samples.alerts(now), notificationsAllowed = true, backgroundOn = true, now = now,
                onAllowNotifications = {}, onOpenSettings = {}, onOpen = {}, onClear = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun settings() = shot("8-settings") {
        AppScaffold(Tab.SETTINGS, unread = 0, onTab = {}) { p ->
            SettingsScreen(Settings(), notificationsAllowed = true, onChange = {}, onAllowNotifications = {}, onTest = {}, contentPadding = p)
        }
    }

    @Test
    fun intradayLive() = shot("9-intraday-live") {
        AppScaffold(Tab.INTRADAY, unread = 1, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(now).copy(source = IntradayScan.SOURCE_ANGEL),
                job = null, now = now, autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {},
                contentPadding = p, live = Samples.live(now),
            )
        }
    }

    @Test
    fun intradayAutoScan() = shot("12-intraday-autoscan") {
        AppScaffold(Tab.INTRADAY, unread = 0, onTab = {}) { p ->
            IntradayScreen(
                universe = Samples.universe(now), scan = Samples.intraday(now),
                job = null, now = now, autoScan = true, onBuildUniverse = {}, onScan = {}, onCancel = {}, onOpen = {},
                contentPadding = p, live = Samples.yahooLive(now),
            )
        }
    }

    @Test
    fun settingsAutoScan() = shot("13-settings-autoscan") {
        AppScaffold(Tab.SETTINGS, unread = 0, onTab = {}) { p ->
            SettingsScreen(
                Settings(), notificationsAllowed = true, onChange = {}, onAllowNotifications = {}, onTest = {},
                contentPadding = p, live = Samples.yahooLive(now),
            )
        }
    }

    @Test
    fun paper() = shot("16-paper") {
        AppScaffold(Tab.PAPER, unread = 0, onTab = {}) { p ->
            PaperScreen(
                trades = Samples.paper(now), now = now, enabled = true, risk = 1000,
                onRefresh = {}, onClear = {}, onOpenSettings = {}, contentPadding = p,
            )
        }
    }

    @Test
    fun paperDetailOpen() = shot("17-paper-detail-open") {
        val t = Samples.paper(now).first { it.ticker == "TMPV" }
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            PaperDetailContent(
                t, Quote(792.60, now - 20_000L, live = false), Samples.history(Samples.signals[0]), loading = false, nowMs = now,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }

    @Test
    fun paperDetailOpenLower() = shot("17b-paper-detail-lower") {
        val t = Samples.paper(now).first { it.ticker == "TMPV" }
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            PaperDetailContent(
                t, Quote(792.60, now - 20_000L, live = false), Samples.history(Samples.signals[0]), loading = false, nowMs = now,
                modifier = Modifier.verticalScroll(androidx.compose.foundation.ScrollState(100_000)),
            )
        }
    }

    @Test
    fun paperDetailWaiting() = shot("18-paper-detail-waiting") {
        val t = Samples.paper(now).first { it.ticker == "BEL" }
        Box(Modifier.fillMaxSize().background(com.akat47.goldensnitch.ui.LocalGs.current.card)) {
            PaperDetailContent(t, Quote(297.20, now - 15_000L, live = true), null, loading = false, nowMs = now, modifier = Modifier.padding(top = 16.dp))
        }
    }

    @Test
    fun settingsLive() = shot("10-settings-live") {
        AppScaffold(Tab.SETTINGS, unread = 0, onTab = {}) { p ->
            SettingsScreen(
                Settings(liveMode = true), notificationsAllowed = true, onChange = {}, onAllowNotifications = {}, onTest = {},
                contentPadding = p,
                angel = AngelCreds("A123456", "1234", "abcdEFGH", "JBSWY3DPEHPK3PXP"),
                angelCheck = "✓ Logged in as A123456",
                live = Samples.live(now),
            )
        }
    }

    @Test
    fun settingsAngelForm() = shot("11-settings-angel-form") {
        AppScaffold(Tab.SETTINGS, unread = 0, onTab = {}) { p ->
            SettingsScreen(Settings(), notificationsAllowed = true, onChange = {}, onAllowNotifications = {}, onTest = {}, contentPadding = p)
        }
    }
}

private object Samples {
    fun live(now: Long) = LiveStatus(
        state = LiveState.LIVE, message = "Streaming 412 stocks", stocks = 412,
        lastTickMs = now - 2_000L, lastScanMs = now - 2 * 60_000L, signals = 6,
    )

    fun paper(now: Long): List<PaperTrade> {
        val day = Ist.dateStr(now)
        val prev = Ist.dateStr(now - 3 * 86_400_000L)   // Friday
        fun t(tk: String, bull: Boolean, mins: Long, market: Boolean, e: Double, sl: Double, t1: Double, t2: Double, d: String = day, at: Long = now - mins * 60_000L) =
            PaperTrade("$d:$tk", d, tk, tk, bull, PaperTrade.sizeFor(e, sl, 1000.0), at, market, e, e, sl, t1, t2, 86)
        return listOf(
            t("TMPV", true, 95, true, 785.40, 779.25, 794.62, 797.70).copy(
                state = PaperState.OPEN, fillMs = now - 95 * 60_000L, fillPrice = 785.40,
                t1Ms = now - 40 * 60_000L, t1Price = 794.62, lastPrice = 792.10, lastMs = now - 5 * 60_000L,
            ),
            t("BEL", true, 30, false, 297.60, 294.10, 302.85, 304.60).copy(lastPrice = 297.15, lastMs = now - 5 * 60_000L),
            t("HDFCBANK", false, 120, true, 1712.35, 1721.40, 1698.75, 1694.20).copy(
                state = PaperState.CLOSED, fillMs = now - 120 * 60_000L, fillPrice = 1712.35, exitMs = now - 70 * 60_000L,
                exitPrice = 1721.40, exitReason = "STOP",
            ),
            t("PERSISTENT", true, 150, false, 5483.20, 5431.60, 5560.60, 5586.40).copy(
                state = PaperState.EXPIRED, exitMs = now - 10 * 60_000L, exitReason = "EXPIRED",
            ),
            t("LALITHAA", true, 0, true, 297.40, 295.61, 300.08, 300.98, d = prev, at = now - 3 * 86_400_000L).copy(
                state = PaperState.CLOSED, fillMs = now - 3 * 86_400_000L, fillPrice = 297.40,
                t1Ms = now - 3 * 86_400_000L + 3_600_000L, t1Price = 300.08,
                exitMs = now - 3 * 86_400_000L + 7_200_000L, exitPrice = 300.98, exitReason = "T2",
            ),
        )
    }

    fun yahooLive(now: Long) = LiveStatus(
        state = LiveState.LIVE, message = "Scanning 248 stocks every 5 minutes", stocks = 248,
        lastScanMs = now - 3 * 60_000L, signals = 6, source = LiveStatus.SOURCE_YAHOO,
    )

    fun sig(
        t: String, n: String, bull: Boolean, score: Int, state: String, ltp: Double, chg: Double,
        entry: Double, sl: Double, vol: Double, rs: Double, rsi: Double, orb: String,
    ): IntradaySignal {
        val risk = kotlin.math.abs(entry - sl)
        val dir = if (bull) 1 else -1
        return IntradaySignal(
            ticker = t, name = n, ltp = ltp, changePct = chg, gapPct = chg / 3, vwap = ltp * (1 - dir * 0.004),
            vwapStatus = if (bull) "above" else "below", ema9 = ltp * (1 - dir * 0.002), ema21 = ltp * (1 - dir * 0.005),
            ema50 = ltp * (1 - dir * 0.01), emaTrend = if (bull) "bull" else "bear", rsi = rsi, atr = risk,
            atrPct = risk / ltp * 100, volRatio = vol, volume = 182_000.0, rs = rs, orbHigh = ltp * 0.99, orbLow = ltp * 0.975,
            orbStatus = orb, score = score, signalType = if (score >= 80) "STRONG" else "WATCH",
            direction = if (bull) "BULL" else "BEAR", entryState = state,
            tradeSignal = if (state == "TRIGGER") (if (bull) "BUY" else "SELL") else null,
            volExceptional = vol >= 3, entry = entry, sl = sl, t1 = entry + dir * 1.5 * risk, t2 = entry + dir * 2 * risk,
            rr = 2.0, candles = 30, dayChangePct = chg + 0.6,
        )
    }

    val signals = listOf(
        sig("TMPV", "Tata Motors Passenger Vehicles Limited", true, 90, "TRIGGER", 785.40, 2.31, 785.40, 779.25, 3.4, 1.62, 64.2, "breakout"),
        sig("HDFCBANK", "HDFC Bank Limited", false, 82, "WAITING_ENTRY", 1712.35, -1.12, 1709.80, 1721.40, 2.2, -1.35, 41.0, "breakdown"),
        sig("PERSISTENT", "Persistent Systems Limited", true, 74, "DETECTED", 5480.00, 0.95, 5483.20, 5431.60, 1.7, 0.41, 61.8, "inside"),
        sig("BEL", "Bharat Electronics Limited", true, 85, "WAITING_ENTRY", 297.15, 1.84, 297.60, 294.10, 2.6, 1.10, 66.3, "breakout"),
    )

    fun universe(now: Long) = UniverseCache("2026-12-14", now - 2 * 3_600_000L - 37 * 60_000L, 2134, List(248) {
        com.akat47.goldensnitch.engine.UniverseStock("S$it", "Stock $it", 500.0, 2.1, 10.0, 45.0, 1_000_000)
    })

    fun intraday(now: Long) = IntradayScan(now - 3 * 60_000L, 0.38, 248, 2, false, signals)

    fun nearing(now: Long): GoldenScan {
        fun n(t: String, name: String, ltp: Double, s50: Double, s200: Double, s10: Double, sl50: Double, sl200: Double, cx: Int, to: Double = 40.0) =
            GoldenResult(t, name, false, s50, s200, (s50 - s200) / s200 * 100, CrossEvent("2026-07-02", false, s200), 165, null, ltp, "2026-12-14",
                spread10 = s10, slope50 = sl50, slope200 = sl200, turnoverCr = to, crossIn = cx)
        return GoldenScan(now - 18 * 3_600_000L, 2134, 11, listOf(
            n("HDFCLIFE", "HDFC Life Insurance Company Limited", 742.30, 701.55, 706.20, -2.31, 2.9, 0.4, 3),
            n("BEL", "Bharat Electronics Limited", 301.85, 287.40, 290.95, -2.90, 3.4, 0.2, 5),
            n("DMART", "Avenue Supermarts Limited", 4011.60, 3820.25, 3899.10, -3.55, 2.1, -0.3, 9),
            n("SUNPHARMA", "Sun Pharmaceutical Industries Limited", 1689.20, 1652.10, 1690.30, -3.10, 1.2, 0.1, 14),
            n("ZEEL", "Zee Entertainment Enterprises Limited", 129.40, 124.20, 128.35, -4.70, 1.9, -0.6, 18),
        ) + golden(now).results)
    }

    /** ~300 daily closes whose 50-day is catching up with the 200-day, ending at [r]'s price. */
    fun dailyHistory(r: GoldenResult): PriceHistory {
        val n = 300
        val closes = List(n) { i ->
            val x = i.toDouble() / n
            r.ltp * (1.12 - 0.42 * x + 0.36 * x * x * x) * (1 + 0.012 * sin(i / 4.0))
        }.let { c -> c.map { it * r.ltp / c.last() } }
        fun sma(p: Int) = List<Double?>(n) { i -> if (i < p - 1) null else closes.subList(i - p + 1, i + 1).average() }
        return PriceHistory(closes, "Feb 2026", "14 Dec", mapOf("50-day" to sma(50), "200-day" to sma(200)))
    }

    fun golden(now: Long): GoldenScan {
        fun g(t: String, n: String, golden: Boolean, days: Int?, pct: Double?, ltp: Double, s50: Double, s200: Double) =
            GoldenResult(t, n, golden, s50, s200, (s50 - s200) / s200 * 100,
                days?.let { CrossEvent("2026-12-${14 - it}", golden, ltp / (1 + (pct ?: 0.0) / 100)) }, days, pct, ltp, "2026-12-14")
        return GoldenScan(now - 18 * 3_600_000L, 2134, 11, listOf(
            g("TATAPOWER", "Tata Power Company Limited", true, 0, 0.8, 412.35, 398.20, 397.95),
            g("IRCTC", "Indian Railway Catering And Tourism Corporation Limited", true, 2, 3.1, 812.90, 774.10, 772.40),
            g("DLF", "DLF Limited", true, 4, -1.2, 845.15, 820.55, 818.90),
            g("COALINDIA", "Coal India Limited", true, 5, 2.4, 396.70, 389.30, 385.10),
            g("INFY", "Infosys Limited", true, 47, 9.8, 1888.25, 1790.00, 1702.45),
            g("ASIANPAINT", "Asian Paints Limited", false, 12, -4.6, 2310.40, 2402.10, 2455.80),
        ))
    }

    fun alerts(now: Long) = listOf(
        AlertItem(now - 4 * 60_000L, "intraday", "TMPV", "⚡ BUY TMPV now · 90/100",
            "Entry ₹785.40 · SL ₹779.25 · T1 ₹794.63 · Vol 3.4×"),
        AlertItem(now - 26 * 60_000L, "intraday", "HDFCBANK", "🔥 HDFCBANK ▼ strong momentum · 82/100",
            "₹1,712.35 (−1.12%) · Vol 2.2× · RS −1.35%\nEntry ₹1,709.80 · SL ₹1,721.40 · T1 ₹1,692.40"),
        AlertItem(now - 18 * 3_600_000L, "golden", null, "✦ 3 fresh golden crosses",
            "TATAPOWER · crossed today · +0.8%\nIRCTC · crossed 2 days ago · +3.1%\nDLF · crossed 4 days ago · −1.2%"),
    )

    /** A morning's 5-minute closes that trend into the signal's price. */
    fun history(s: IntradaySignal = signals[0]): PriceHistory {
        val n = 30
        val dir = if (s.isBull) 1 else -1
        val start = s.ltp * (1 - dir * 0.011)
        val closes = List(n) { i ->
            if (i == n - 1) s.ltp else start + (s.ltp - start) * i / (n - 1) + s.ltp * 0.0022 * sin(i / 2.6)
        }
        val vwap = List<Double?>(n) { i -> start + (s.ltp - start) * i / (n - 1) * 0.62 }
        val ema = List<Double?>(n) { i -> if (i < 8) null else closes[i] - dir * s.ltp * 0.0012 }
        return PriceHistory(closes, "09:15", "11:40", mapOf("VWAP" to vwap, "EMA 9" to ema))
    }
}
