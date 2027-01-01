package com.akat47.goldensnitch.paper

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.engine.Bar
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Packs the paper book for analysis outside the app: one JSON file with every
 * trade, the alerts, the last scan, today's universe and the 5-minute candles
 * of each stock traded in the last five sessions (plus NIFTY), and a CSV of the
 * trades for a spreadsheet. Shared through the Android share sheet.
 */
object PaperExport {

    suspend fun build(context: Context): List<File> = withContext(Dispatchers.IO) {
        val store = Store.get(context)
        val now = System.currentTimeMillis()
        val trades = store.paper.value
        val dir = File(context.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val stamp = "${Ist.dateStr(now)}-${Ist.hhmm(now).replace(":", "")}"

        // Candles for stocks traded in the last ~5 sessions (Yahoo keeps 5 days of 5-minute data).
        val recent = trades.filter { now - it.placedMs < 7 * 86_400_000L }.map { it.ticker }.distinct()
        val candles = JSONObject()
        for (tk in recent) fetch { Yahoo.fiveMinWeek(tk)?.bars }?.let { candles.put(tk, JSONObject(compactBars(it))) }
        fetch { Yahoo.niftyWeek()?.bars }?.let { candles.put("NIFTY", JSONObject(compactBars(it))) }
        // 1-minute candles too: what the paper trades settle on now.
        val minute = JSONObject()
        for (tk in recent) fetch { Yahoo.oneMinWeek(tk)?.bars }?.let { minute.put(tk, JSONObject(compactBars(it))) }

        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val settings = store.settings.value
        val root = JSONObject().apply {
            put("app", "GoldenSnitch $version")
            put("exportedAt", now)
            put("exportedAtIst", "${Ist.dateStr(now)} ${Ist.hhmm(now)} IST")
            put("notes", JSONArray().apply {
                put("Times are epoch milliseconds; candle t is epoch seconds (bar start). Prices in INR.")
                put("Paper rules v${PaperSim.VERSION}: only candles starting after the alert count (1-minute candles). STRONG alert = stop order at entry until 14:45 (app 1.8 and older only); BUY/SELL NOW = Angel One live tick if liveFill, else next candle's open. Half at T1, then stop to the fill; rest at T2, stop or 15:15 square-off. Same-candle stop+target counts as stop.")
                put("Trades with rules = 2 (app 1.9+): only BUY/SELL NOW alerts trade; no buys with RSI above ${Intraday.MAX_BUY_RSI}; fills past the stop or T2 are SKIPPED; qty is cut at the fill so the loss at the stop stays at plannedRisk (planQty is the size before that); MAX_OPEN = left out because maxOpenTrades were open.")
                put("From app 1.10, maxExposure caps the stock value of all open and waiting trades together (0 = no cap; cash needed is about a fifth at 5x intraday margin). An order is cut to the room left (sizedQty = shares before the cut, maxValue = rupees reserved); MAX_EXPOSURE = left out because less than half of it fit.")
                put("netPnl is after approximate Angel One intraday charges.")
            })
            put("settings", JSONObject().apply {
                put("paperRisk", settings.paperRisk)
                put("maxOpenTrades", settings.paperMaxOpen)
                put("maxExposure", settings.paperMaxExposure)
                put("maxPositionValue", PaperTrade.MAX_POSITION_VALUE)
                put("liveMode", settings.liveMode)
                put("alertStrong", settings.alertStrong)
                put("alertTrigger", settings.alertTrigger)
            })
            put("paper", JSONArray().apply {
                trades.forEach { t ->
                    put(t.toJson().apply {
                        put("grossPnl", t.grossPnl); put("charges", t.charges); put("netPnl", t.netPnl)
                        put("plannedRisk", t.plannedRisk); put("rMultiple", t.rMultiple ?: JSONObject.NULL)
                        // the signal as a nested object, not a string
                        t.signal?.let { runCatching { put("signal", JSONObject(it)) } }
                    })
                }
            })
            put("alerts", JSONArray().apply { store.alerts.value.forEach { put(Store.alertJson(it)) } })
            store.intraday.value?.let { put("lastScan", Store.intradayJson(it)) }
            store.universe.value?.let { put("universe", Store.universeJson(it)) }
            put("candles", candles)
            put("candles1m", minute)
        }
        val json = File(dir, "goldensnitch-paper-$stamp.json").apply { writeText(root.toString()) }
        val csv = File(dir, "goldensnitch-paper-$stamp.csv").apply { writeText(csv(trades)) }
        listOf(json, csv)
    }

    /**
     * Backtest data: ~8 sessions of 5-minute candles for every stock in today's
     * universe, plus NIFTY, written straight to disk (it runs to ~15 MB).
     */
    suspend fun buildBacktest(context: Context, onProgress: (done: Int, total: Int) -> Unit): File = withContext(Dispatchers.IO) {
        val store = Store.get(context)
        val universe = store.universe.value ?: error("Build today's universe first (Intraday tab)")
        val now = System.currentTimeMillis()
        val to = now / 1000
        val from = to - 12 * 86_400L
        val dir = File(context.cacheDir, "exports").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, "goldensnitch-backtest-${Ist.dateStr(now)}.json")
        val writeLock = Mutex()
        val failed = java.util.Collections.synchronizedList(ArrayList<String>())
        var done = 0
        file.bufferedWriter().use { w ->
            w.write("{\"kind\":\"backtest\",\"app\":${JSONObject.quote(versionOf(context))},\"exportedAt\":$now")
            w.write(",\"from\":$from,\"to\":$to")
            w.write(",\"notes\":${JSONObject.quote("5-minute candles from Yahoo; t = epoch seconds of the bar start. Universe is today's, applied to every day.")}")
            w.write(",\"universe\":")
            w.write(Store.universeJson(universe).toString())
            val nifty = fetch { Yahoo.fiveMinBetween("^NSEI", from, to)?.bars }
            w.write(",\"nifty\":")
            w.write(if (nifty != null) compactBars(nifty) else "null")
            w.write(",\"stocks\":{")
            var first = true
            val sem = Semaphore(8)
            coroutineScope {
                universe.stocks.map { u ->
                    async {
                        sem.withPermit {
                            val bars = fetch { Yahoo.fiveMinBetween(u.ticker, from, to)?.bars }
                            writeLock.withLock {
                                if (bars.isNullOrEmpty()) failed += u.ticker
                                else {
                                    if (!first) w.write(",")
                                    first = false
                                    w.write(JSONObject.quote(u.ticker)); w.write(":"); w.write(compactBars(bars))
                                }
                                done++
                                onProgress(done, universe.stocks.size)
                            }
                        }
                    }
                }.awaitAll()
            }
            w.write("},\"failed\":"); w.write(JSONArray(failed.toList()).toString())
            w.write("}")
        }
        file
    }

    private fun versionOf(context: Context): String = "GoldenSnitch " + (runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?")

    /** {"t":[..],"o":[..],...} with prices to 2 decimals and whole volumes. */
    private fun compactBars(bars: List<Bar>): String = buildString(bars.size * 48) {
        fun arr(name: String, f: (Bar) -> Double, decimals: Boolean) {
            append('"').append(name).append("\":[")
            bars.forEachIndexed { i, b ->
                if (i > 0) append(',')
                val x = f(b)
                if (!x.isFinite()) append("null")
                else if (decimals) {
                    val c = Math.round(x * 100)
                    if (c < 0) append('-')
                    val a = Math.abs(c)
                    append(a / 100).append('.')
                    val r = a % 100
                    if (r < 10) append('0')
                    append(r)
                } else append(Math.round(x))
            }
            append(']')
        }
        append('{')
        append("\"t\":[").append(bars.joinToString(",") { it.t.toString() }).append("],")
        arr("o", { it.open }, true); append(',')
        arr("h", { it.high }, true); append(',')
        arr("l", { it.low }, true); append(',')
        arr("c", { it.close }, true); append(',')
        arr("v", { it.volume }, false)
        append('}')
    }

    /** Share sheet for [files] — pick the Claude app (or Files / Drive). */
    fun shareIntent(context: Context, files: List<File>): Intent {
        val uris = files.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) }
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            putExtra(Intent.EXTRA_SUBJECT, "GoldenSnitch paper trades")
            clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Export paper trades")
    }

    private suspend fun <T> fetch(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private val SIGNAL_COLUMNS = listOf(
        "volRatio", "vwapStatus", "vwap", "rs", "orbStatus", "emaTrend", "rsi", "gapPct",
        "atrPct", "changePct", "dayChangePct", "entryState", "niftyChange", "source",
    )

    private fun csv(trades: List<PaperTrade>): String = buildString {
        val head = listOf(
            "date", "ticker", "side", "qty", "score", "order", "placed", "placed_price", "entry", "sl", "t1", "t2",
            "state", "fill_time", "fill_price", "t1_time", "t1_price", "exit_time", "exit_price", "exit_reason",
            "gross_pnl", "charges", "net_pnl", "r_multiple", "planned_risk",
        ) + SIGNAL_COLUMNS + listOf("rules", "plan_qty")
        appendLine(head.joinToString(","))
        fun time(ms: Long?) = ms?.let { Ist.hhmm(it) } ?: ""
        fun num(x: Double?) = x?.takeIf { it.isFinite() }?.let { "%.2f".format(java.util.Locale.US, it) } ?: ""
        fun cell(v: Any?): String {
            val s = v?.toString() ?: ""
            return if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        }
        trades.sortedBy { it.placedMs }.forEach { t ->
            val sig = t.signal?.let { runCatching { JSONObject(it) }.getOrNull() }
            val row = listOf(
                t.date, t.ticker, t.side, t.qty, t.score, if (t.market) "market" else "stop", time(t.placedMs),
                num(t.placedPrice), num(t.entry), num(t.sl), num(t.t1), num(t.t2), t.state.name.lowercase(),
                time(t.fillMs), num(t.fillPrice), time(t.t1Ms), num(t.t1Price), time(t.exitMs), num(t.exitPrice),
                t.exitReason ?: "", num(t.grossPnl), num(t.charges), num(t.netPnl), num(t.rMultiple), num(t.plannedRisk),
            ) + SIGNAL_COLUMNS.map { k -> if (sig == null || !sig.has(k) || sig.isNull(k)) "" else sig.get(k) } + listOf(t.rules, t.planQty)
            appendLine(row.joinToString(",") { cell(it) })
        }
    }
}
