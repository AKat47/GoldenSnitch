package com.akat47.goldensnitch.data.angel

import android.content.Context
import android.util.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * NSE symbol → Angel One instrument token. Built from Angel's public scrip
 * master (a large JSON file, read as a stream so it never sits in memory)
 * and cached as a small CSV for a week.
 */
class ScripMaster(private val context: Context) {

    private val cache get() = File(context.filesDir, "angel_tokens.csv")

    suspend fun tokens(): Map<String, String> = withContext(Dispatchers.IO) {
        val f = cache
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < 7 * 86_400_000L
        if (fresh) readCache(f).takeIf { it.size > 500 }?.let { return@withContext it }
        val downloaded = runCatching { download() }.getOrNull()
        if (downloaded != null && downloaded.size > 500) {
            runCatching {
                val tmp = File(context.filesDir, "angel_tokens.csv.tmp")
                tmp.writeText(downloaded.entries.joinToString("\n") { "${it.key},${it.value}" })
                tmp.renameTo(f)
            }
            return@withContext downloaded
        }
        if (f.exists()) readCache(f) else emptyMap()
    }

    private fun readCache(f: File): Map<String, String> =
        f.readLines().mapNotNull { line ->
            val i = line.lastIndexOf(',')
            if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
        }.toMap()

    private fun download(): Map<String, String> {
        val conn = URL(URL_MASTER).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) GoldenSnitch/1.1")
            if (conn.responseCode != 200) error("scrip master HTTP ${conn.responseCode}")
            val out = HashMap<String, String>(4096)
            JsonReader(InputStreamReader(conn.inputStream.buffered(), Charsets.UTF_8)).use { r ->
                r.beginArray()
                while (r.hasNext()) {
                    var token: String? = null
                    var symbol: String? = null
                    var seg: String? = null
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "token" -> token = r.nextString()
                            "symbol" -> symbol = r.nextString()
                            "exch_seg" -> seg = r.nextString()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                    val s = symbol
                    if (seg == "NSE" && token != null && s != null && s.endsWith("-EQ")) {
                        out[s.removeSuffix("-EQ").trim().uppercase()] = token
                    }
                }
                r.endArray()
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val URL_MASTER = "https://margincalculator.angelbroking.com/OpenAPI_File/files/OpenAPIScripMaster.json"
    }
}
