package com.akat47.goldensnitch.data

import com.akat47.goldensnitch.engine.Bar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Price history from Yahoo Finance's public chart endpoint (no API key). */
object Yahoo {

    class Chart(val name: String, val bars: List<Bar>)

    private val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")

    /** Daily candles for the last [days] calendar days (NSE symbol without suffix). */
    suspend fun daily(symbol: String, days: Int): Chart? {
        val to = System.currentTimeMillis() / 1000
        val from = to - days * 86_400L
        return chart("$symbol.NS", "period1=$from&period2=$to&interval=1d")
    }

    /** 5-minute candles for the last two sessions. */
    suspend fun fiveMin(symbol: String): Chart? = chart("$symbol.NS", "interval=5m&range=2d")

    /** 5-minute candles for today only (used to top up a cached two-day series). */
    suspend fun fiveMinToday(symbol: String): Chart? = chart("$symbol.NS", "interval=5m&range=1d")

    /** Latest 1-minute close and its time: the nearest thing to a live price Yahoo offers. */
    suspend fun lastPrice(symbol: String): Pair<Double, Long>? =
        chart("$symbol.NS", "interval=1m&range=1d")?.bars?.lastOrNull()?.let { it.close to it.t * 1000 }

    /** One-minute candles for the last five sessions: what paper trades settle on. */
    suspend fun oneMinWeek(symbol: String): Chart? = chart("$symbol.NS", "interval=1m&range=5d")

    /** 5-minute candles between two times (epoch seconds), for backtest data. */
    suspend fun fiveMinBetween(symbol: String, fromS: Long, toS: Long): Chart? =
        chart(if (symbol.startsWith("^")) symbol else "$symbol.NS", "interval=5m&period1=$fromS&period2=$toS")

    /** NIFTY 50's 5-minute candles for the last five sessions. */
    suspend fun niftyWeek(): Chart? = chart("^NSEI", "interval=5m&range=5d")

    /** Five sessions of 5-minute candles: enough to settle a paper trade from an earlier day. */
    suspend fun fiveMinWeek(symbol: String): Chart? = chart("$symbol.NS", "interval=5m&range=5d")

    /** NIFTY 50 index 5-minute candles for today. */
    suspend fun niftyToday(): Chart? = chart("^NSEI", "interval=5m&range=1d")

    private suspend fun chart(ticker: String, query: String): Chart? = withContext(Dispatchers.IO) {
        val path = "/v8/finance/chart/" + URLEncoder.encode(ticker, "UTF-8") + "?" + query
        for (attempt in 0 until 3) {
            val host = hosts[attempt % hosts.size]
            try {
                val (code, body) = get("https://$host$path")
                when {
                    code == 200 -> return@withContext runCatching { parse(body, ticker) }.getOrNull()
                    code == 404 -> return@withContext null          // unknown symbol
                    code == 429 || code >= 500 -> delay(600L * (attempt + 1))
                    else -> return@withContext null
                }
            } catch (e: IOException) {
                delay(400L * (attempt + 1))
            }
        }
        null
    }

    private fun get(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 12_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) GoldenSnitch/1.1")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to body
        } finally {
            conn.disconnect()
        }
    }

    /** Parses a chart response, dropping candles with a missing close/high/low (like the web app). */
    fun parse(body: String, fallbackName: String): Chart? {
        val result = JSONObject(body).optJSONObject("chart")
            ?.optJSONArray("result")?.optJSONObject(0) ?: return null
        val meta = result.optJSONObject("meta")
        val name = meta?.optString("longName").orEmpty().ifBlank {
            meta?.optString("shortName").orEmpty()
        }.ifBlank { fallbackName.removeSuffix(".NS") }

        val ts = result.optJSONArray("timestamp") ?: return Chart(name, emptyList())
        val q = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0)
            ?: return Chart(name, emptyList())
        val open = q.optJSONArray("open")
        val high = q.optJSONArray("high")
        val low = q.optJSONArray("low")
        val close = q.optJSONArray("close")
        val volume = q.optJSONArray("volume")

        val bars = ArrayList<Bar>(ts.length())
        for (i in 0 until ts.length()) {
            val c = close.num(i) ?: continue
            val h = high.num(i) ?: continue
            val l = low.num(i) ?: continue
            val o = open.num(i) ?: c
            bars += Bar(ts.getLong(i), o, h, l, c, volume.num(i) ?: 0.0)
        }
        return Chart(name, bars)
    }

    private fun JSONArray?.num(i: Int): Double? {
        if (this == null || i >= length() || isNull(i)) return null
        val v = optDouble(i)
        return if (v.isNaN()) null else v
    }
}
