package com.akat47.goldensnitch

import com.akat47.goldensnitch.data.StockList
import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.engine.GoldenCross
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.engine.utcDateStr
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * Runs the real data path (NSE list + Yahoo candles → engines) against live
 * servers and writes a report to build/screenshots/live-report.txt, which CI
 * publishes. Never fails the build: network access from CI is best-effort.
 */
class LiveDataTest {

    private val tickers = listOf(
        "RELIANCE", "TCS", "HDFCBANK", "INFY", "ICICIBANK", "SBIN", "TMPV", "BHARTIARTL", "ITC", "LT",
        "AXISBANK", "KOTAKBANK", "BAJFINANCE", "MARUTI", "SUNPHARMA", "TITAN", "ADANIENT", "ADANIPORTS", "WIPRO",
        "HCLTECH", "TECHM", "NTPC", "ONGC", "COALINDIA", "TATASTEEL", "JSWSTEEL", "HINDALCO", "BEL", "HAL",
        "IRCTC", "DLF", "TRENT", "TATAPOWER", "VEDL", "BANKBARODA", "PNB", "M&M", "BAJAJ-AUTO",
    )

    @Test
    fun livePipelineReport() {
        val out = StringBuilder()
        fun log(s: String) { out.appendLine(s); println(s) }
        val now = System.currentTimeMillis()
        val today = Ist.dateStr(now)
        log("Live run ${today} ${Ist.hhmm(now)} IST · market ${marketNow(now)}")

        try {
            val list = StockList.parseNse(StockList.downloadNse())
            log("NSE EQUITY_L.csv: ${list.size} EQ stocks (first: ${list.firstOrNull()})")
            // Which tickers in the bundled fallback list no longer exist on NSE?
            val live = list.map { it.ticker }.toSet()
            val bundled = File("src/main/assets/nse_stocks.csv").readLines().drop(1)
                .mapNotNull { l -> l.substringBefore(',').trim().takeIf { it.isNotEmpty() } }
            val stale = bundled.filter { it !in live }
            log("Bundled list: ${bundled.size} tickers, ${stale.size} not on NSE: ${stale.joinToString(" ")}")
            File("build/screenshots").mkdirs()
            File("build/screenshots/stale-bundled.txt").writeText(
                stale.joinToString("\n") + "\n---\n" +
                    list.joinToString("\n") { "${it.ticker},${it.name}" }
            )
        } catch (e: Exception) {
            log("NSE list: FAILED ${e.javaClass.simpleName}: ${e.message} → app uses bundled list")
        }

        try {
            // Angel One scrip master: is the URL alive, and do the tokens look right?
            val conn = java.net.URL(com.akat47.goldensnitch.data.angel.ScripMaster.URL_MASTER).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 60_000
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val token = Regex("\"token\":\"(\\d+)\",\"symbol\":\"RELIANCE-EQ\"").find(text)?.groupValues?.get(1)
            val eq = Regex("\"symbol\":\"[^\"]+-EQ\"[^}]*\"exch_seg\":\"NSE\"").findAll(text).count()
            log("Angel scrip master: ${text.length / 1_000_000} MB · NSE -EQ symbols $eq · RELIANCE token $token")
        } catch (e: Exception) {
            log("Angel scrip master: FAILED ${e.javaClass.simpleName}: ${e.message}")
        }

        try {
            runBlocking {
                val nifty = Yahoo.niftyToday()
                val nChange = nifty?.let { Intraday.niftyChange(it.bars) }
                log("NIFTY 5m: ${nifty?.bars?.size ?: "FAILED"} bars · change ${nChange?.let { Fmt.pct(it) }}")
                var ok = 0; var qualified = 0; var golden = 0; var signals = 0
                for (t in tickers) {
                    val daily = Yahoo.daily(t, 420)
                    val five = Yahoo.fiveMin(t)
                    if (daily == null || five == null) { log("$t: fetch FAILED (daily=${daily != null}, 5m=${five != null})"); continue }
                    ok++
                    val completed = daily.bars.filter { Ist.dateStr(it.t * 1000) != today }
                    val u = Intraday.qualify(t, daily.name, completed.takeLast(45))
                    if (u != null) qualified++
                    val g = GoldenCross.analyse(
                        t, daily.name, DoubleArray(daily.bars.size) { daily.bars[it].close },
                        daily.bars.map { utcDateStr(it.t) }, now,
                    )
                    if (g?.isGolden == true) golden++
                    val s = Intraday.scanSymbol(
                        t, daily.name, Intraday.completedOnly(five.bars, now), u?.prevClose ?: completed.lastOrNull()?.close,
                        u?.avgDailyVol?.toDouble(), nChange, now,
                    )
                    if (s != null) signals++
                    val todayBars = five.bars.count { Ist.dateStr(it.t * 1000) == today }
                    val forming = five.bars.size - Intraday.completedOnly(five.bars, now).size
                    log(
                        "$t (${daily.name}): daily ${daily.bars.size} · 5m ${five.bars.size} (today $todayBars, forming $forming) · " +
                            "universe ${if (u != null) "✓ ATR ${u.atrPct}% ₹${u.avgTurnoverCr}Cr" else "✗"} · " +
                            "cross ${g?.let { (if (it.isGolden) "golden" else "death") + " ${it.daysSince}d" } ?: "n/a"} · " +
                            "signal ${s?.let { "${it.direction} ${it.score} ${it.entryState}" } ?: "-"}"
                    )
                }
                log("Summary: $ok/${tickers.size} fetched · $qualified in universe · $golden golden · $signals signals")

                // Official open check (LALITHAA, 15 Dec 2026: NSE open = high = 297.70, low 283.55, close 296.50).
                for (t in listOf("LALITHAA", "RELIANCE", "HDFCBANK")) {
                    val day = Yahoo.daily(t, 7)?.bars?.lastOrNull()
                    val five = Yahoo.fiveMin(t)?.bars.orEmpty()
                    val dayDate = day?.let { Ist.dateStr(it.t * 1000) }
                    val first = five.firstOrNull { Ist.dateStr(it.t * 1000) == dayDate }
                    val orb = five.filter { Ist.dateStr(it.t * 1000) == dayDate && Ist.minsOf(it.t * 1000) < Intraday.NO_TRADE_END }
                    log(
                        "Official open $t $dayDate: Yahoo daily O ${day?.open} H ${day?.high} L ${day?.low} C ${day?.close} · " +
                            "5m first open ${first?.open} · 5m opening-range high ${orb.maxOfOrNull { it.high }}"
                    )
                }
            }
        } catch (e: Exception) {
            log("Pipeline: FAILED ${e.javaClass.simpleName}: ${e.message}")
        }

        File("build/screenshots").mkdirs()
        File("build/screenshots/live-report.txt").writeText(out.toString())
    }
}
