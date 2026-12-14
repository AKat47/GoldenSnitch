package com.akat47.goldensnitch.data.angel

import com.akat47.goldensnitch.engine.Bar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Angel One login details, kept encrypted on the phone (see [CredentialStore]). */
data class AngelCreds(
    val clientCode: String,
    val pin: String,
    val apiKey: String,
    val totpSecret: String,
) {
    val complete: Boolean
        get() = clientCode.isNotBlank() && pin.isNotBlank() && apiKey.isNotBlank() && totpSecret.isNotBlank()
}

/** A logged-in SmartAPI session. [jwt] is the raw token, without "Bearer". */
data class AngelSession(val jwt: String, val feedToken: String, val refreshToken: String, val atMs: Long)

class AngelException(message: String, val code: String? = null, val authProblem: Boolean = false) : Exception(message)

/**
 * SmartAPI REST calls: TOTP login and 5-minute candle history.
 * Market data needs no static IP; only order endpoints are IP-checked.
 */
object AngelClient {

    private const val ROOT = "https://apiconnect.angelone.in"
    private const val LOGIN = "/rest/auth/angelbroking/user/v1/loginByPassword"
    private const val CANDLES = "/rest/secure/angelbroking/historical/v1/getCandleData"

    /** Angel's candle API allows about 3 calls a second. */
    private const val MIN_GAP_MS = 360L
    private val pace = Mutex()
    @Volatile private var lastCallMs = 0L

    private val IST = ZoneOffset.ofHoursMinutes(5, 30)
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** "yyyy-MM-dd HH:mm" in IST, the format getCandleData expects. */
    fun istStamp(epochMs: Long): String = STAMP.format(Instant.ofEpochMilli(epochMs).atOffset(IST))

    /** Logs in with client code + PIN + TOTP. Tries the neighbouring TOTP windows for clock drift. */
    suspend fun login(c: AngelCreds, nowMs: Long = System.currentTimeMillis()): AngelSession = withContext(Dispatchers.IO) {
        if (!c.complete) throw AngelException("Fill in all four Angel One fields first", authProblem = true)
        val secret = Totp.decodeBase32(c.totpSecret)
        if (secret.size < 10) throw AngelException("The TOTP secret doesn't look right — copy the text key shown under the QR code", authProblem = true)
        var lastMessage = "Angel One login failed"
        for (offset in intArrayOf(0, -1, 1)) {
            val body = JSONObject()
                .put("clientcode", c.clientCode.trim())
                .put("password", c.pin.trim())
                .put("totp", Totp.code(c.totpSecret, nowMs, offset))
            val (code, text) = post(LOGIN, body.toString(), c.apiKey, jwt = null)
            val json = runCatching { JSONObject(text) }.getOrNull()
            val data = json?.optJSONObject("data")
            val jwt = data?.optString("jwtToken").orEmpty().removePrefix("Bearer ").trim()
            if (code == 200 && json?.optBoolean("status") == true && jwt.isNotEmpty()) {
                return@withContext AngelSession(
                    jwt = jwt,
                    feedToken = data!!.optString("feedToken"),
                    refreshToken = data.optString("refreshToken"),
                    atMs = nowMs,
                )
            }
            lastMessage = json?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "Angel One login failed (HTTP $code)"
            val err = json?.optString("errorcode").orEmpty()
            // Only a wrong/expired OTP is worth retrying with the next window.
            if (!lastMessage.contains("totp", ignoreCase = true) && !lastMessage.contains("otp", ignoreCase = true)) {
                throw AngelException(lastMessage, err, authProblem = code in 400..499 || err.startsWith("AB"))
            }
        }
        throw AngelException(lastMessage, authProblem = true)
    }

    /**
     * 5-minute candles between two IST times. Paced to Angel's rate limit and
     * retried when throttled. Null when the call keeps failing.
     */
    suspend fun candles(
        session: AngelSession,
        apiKey: String,
        token: String,
        fromMs: Long,
        toMs: Long,
        interval: String = "FIVE_MINUTE",
    ): List<Bar>? = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("exchange", "NSE")
            .put("symboltoken", token)
            .put("interval", interval)
            .put("fromdate", istStamp(fromMs))
            .put("todate", istStamp(toMs))
            .toString()
        repeat(4) { attempt ->
            paced()
            try {
                val (code, text) = post(CANDLES, body, apiKey, session.jwt)
                val throttled = code == 403 || code == 429 || text.contains("exceeding access rate", ignoreCase = true)
                if (throttled) {
                    delay(1200L * (attempt + 1))
                    return@repeat
                }
                val json = runCatching { JSONObject(text) }.getOrNull()
                if (json != null && json.optBoolean("status")) {
                    return@withContext parseCandles(json.optJSONArray("data"))
                }
                val err = json?.optString("errorcode").orEmpty()
                if (code == 401 || err == "AG8001" || err == "AG8002") {
                    throw AngelException(json?.optString("message") ?: "Session expired", err, authProblem = true)
                }
                if (code in 500..599 || json == null) delay(600L * (attempt + 1)) else return@withContext emptyList()
            } catch (e: IOException) {
                delay(600L * (attempt + 1))
            }
        }
        null
    }

    /** Rows look like ["2026-12-12T09:15:00+05:30", open, high, low, close, volume]. */
    fun parseCandles(data: JSONArray?): List<Bar> {
        if (data == null) return emptyList()
        val out = ArrayList<Bar>(data.length())
        for (i in 0 until data.length()) {
            val r = data.optJSONArray(i) ?: continue
            if (r.length() < 5 || r.isNull(4)) continue
            val t = runCatching { OffsetDateTime.parse(r.getString(0)).toEpochSecond() }.getOrNull() ?: continue
            val close = r.optDouble(4)
            if (close.isNaN()) continue
            out += Bar(
                t = t,
                open = r.optDouble(1).takeUnless { it.isNaN() } ?: close,
                high = r.optDouble(2).takeUnless { it.isNaN() } ?: close,
                low = r.optDouble(3).takeUnless { it.isNaN() } ?: close,
                close = close,
                volume = if (r.length() > 5) r.optDouble(5).takeUnless { it.isNaN() } ?: 0.0 else 0.0,
            )
        }
        return out.sortedBy { it.t }
    }

    private suspend fun paced() = pace.withLock {
        val wait = lastCallMs + MIN_GAP_MS - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastCallMs = System.currentTimeMillis()
    }

    private fun post(path: String, body: String, apiKey: String, jwt: String?): Pair<Int, String> {
        val conn = URL(ROOT + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 12_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-UserType", "USER")
            conn.setRequestProperty("X-SourceID", "WEB")
            conn.setRequestProperty("X-ClientLocalIP", "127.0.0.1")
            conn.setRequestProperty("X-ClientPublicIP", "127.0.0.1")
            conn.setRequestProperty("X-MACAddress", "00:00:00:00:00:00")
            conn.setRequestProperty("X-PrivateKey", apiKey.trim())
            if (jwt != null) conn.setRequestProperty("Authorization", "Bearer $jwt")
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            conn.disconnect()
        }
    }
}
