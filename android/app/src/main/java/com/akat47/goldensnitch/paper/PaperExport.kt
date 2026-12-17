package com.akat47.goldensnitch.paper

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.engine.Bar
import com.akat47.goldensnitch.engine.Ist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        for (tk in recent) fetch { Yahoo.fiveMinWeek(tk)?.bars }?.let { candles.put(tk, barsJson(it)) }
        fetch { Yahoo.niftyWeek()?.bars }?.let { candles.put("NIFTY", barsJson(it)) }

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
                put("Paper rules: STRONG alert = stop order at entry until 14:45; BUY/SELL NOW = market fill at the alert price. Half at T1, then stop to the fill; rest at T2, stop or 15:15 square-off. Same-candle stop+target counts as stop.")
                put("netPnl is after approximate Angel One intraday charges.")
            })
            put("settings", JSONObject().apply {
                put("paperRisk", settings.paperRisk)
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
        }
        val json = File(dir, "goldensnitch-paper-$stamp.json").apply { writeText(root.toString()) }
        val csv = File(dir, "goldensnitch-paper-$stamp.csv").apply { writeText(csv(trades)) }
        listOf(json, csv)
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

    /** Column arrays keep the file small: t (epoch s), o, h, l, c, v. */
    private fun barsJson(bars: List<Bar>) = JSONObject().apply {
        put("t", JSONArray().apply { bars.forEach { put(it.t) } })
        put("o", JSONArray().apply { bars.forEach { put(it.open) } })
        put("h", JSONArray().apply { bars.forEach { put(it.high) } })
        put("l", JSONArray().apply { bars.forEach { put(it.low) } })
        put("c", JSONArray().apply { bars.forEach { put(it.close) } })
        put("v", JSONArray().apply { bars.forEach { put(it.volume) } })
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
        ) + SIGNAL_COLUMNS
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
            ) + SIGNAL_COLUMNS.map { k -> if (sig == null || !sig.has(k) || sig.isNull(k)) "" else sig.get(k) }
            appendLine(row.joinToString(",") { cell(it) })
        }
    }
}
