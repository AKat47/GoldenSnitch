package com.akat47.goldensnitch.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class StockRef(val ticker: String, val name: String)

/**
 * The NSE equity universe. Tries NSE's official EQUITY_L.csv (all EQ-series
 * stocks, ~2,000), caches it for a week, and falls back to a bundled list of
 * ~500 liquid names when NSE can't be reached.
 */
class StockList(private val context: Context) {

    private val cacheFile get() = File(context.filesDir, "nse_equity.csv")

    suspend fun load(): List<StockRef> = withContext(Dispatchers.IO) {
        val cached = cacheFile
        val fresh = cached.exists() && System.currentTimeMillis() - cached.lastModified() < 7 * 86_400_000L
        if (fresh) parseNse(cached.readText()).takeIf { it.size > 100 }?.let { return@withContext it }

        val downloaded = runCatching { downloadNse() }.getOrNull()
        if (downloaded != null) {
            val parsed = parseNse(downloaded)
            if (parsed.size > 100) {
                runCatching { cached.writeText(downloaded) }
                return@withContext parsed
            }
        }
        if (cached.exists()) parseNse(cached.readText()).takeIf { it.size > 100 }?.let { return@withContext it }
        bundled()
    }

    /** True when the list in use is the full NSE file rather than the bundled fallback. */
    fun hasFullList(): Boolean = cacheFile.exists()

    private fun bundled(): List<StockRef> =
        context.assets.open("nse_stocks.csv").bufferedReader().useLines { lines ->
            lines.drop(1).mapNotNull { line ->
                val i = line.indexOf(',')
                if (i <= 0) null else StockRef(line.substring(0, i).trim(), line.substring(i + 1).trim())
            }.toList()
        }

    companion object {
        /** Downloads NSE's official list of listed equities. */
        fun downloadNse(): String {
            val conn = URL("https://archives.nseindia.com/content/equities/EQUITY_L.csv")
                .openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 12_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                conn.setRequestProperty("Accept", "text/csv,text/plain,*/*")
                conn.setRequestProperty("Referer", "https://www.nseindia.com")
                if (conn.responseCode != 200) error("NSE ${conn.responseCode}")
                return conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }

        /** EQUITY_L.csv: SYMBOL,NAME OF COMPANY, SERIES,… — keep EQ series only. */
        fun parseNse(csv: String): List<StockRef> =
            csv.lineSequence().drop(1).mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val cols = line.split(',').map { it.trim().trim('"') }
                val ticker = cols.getOrNull(0).orEmpty()
                val name = cols.getOrNull(1).orEmpty()
                val series = cols.getOrNull(2).orEmpty()
                if (ticker.isNotEmpty() && name.isNotEmpty() && series == "EQ") StockRef(ticker, name) else null
            }.toList()
    }
}
