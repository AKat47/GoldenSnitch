package com.akat47.goldensnitch.data.angel

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 6238 time-based one-time passwords (what Angel One's TOTP login expects). */
object Totp {

    fun code(base32Secret: String, timeMs: Long, stepOffset: Int = 0, digits: Int = 6): String {
        val key = decodeBase32(base32Secret)
        require(key.isNotEmpty()) { "TOTP secret is empty or not base32" }
        val counter = timeMs / 1000 / 30 + stepOffset
        val msg = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
        val h = mac.doFinal(msg)
        val o = h[h.size - 1].toInt() and 0xf
        val bin = ((h[o].toInt() and 0x7f) shl 24) or
            ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or
            (h[o + 3].toInt() and 0xff)
        var mod = 1
        repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    fun decodeBase32(secret: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val clean = secret.uppercase().filter { !it.isWhitespace() && it != '=' && it != '-' }
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (ch in clean) {
            val v = alphabet.indexOf(ch)
            if (v < 0) continue
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}

/** One market-data packet from Angel One's WebSocket 2.0 feed. Prices are in rupees. */
data class Tick(
    val mode: Int,
    val exchangeType: Int,
    val token: String,
    val exchangeTimeMs: Long,
    val ltp: Double,
    val lastTradedQty: Long? = null,
    val avgPrice: Double? = null,
    /** Total traded volume for the day so far. */
    val dayVolume: Long? = null,
    val open: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val prevClose: Double? = null,
)

/**
 * Wire format of SmartAPI WebSocket 2.0 (smart-stream): JSON text requests,
 * little-endian binary responses. Offsets follow Angel One's official SDKs.
 */
object AngelWire {
    const val URL = "wss://smartapisocket.angelone.in/smart-stream"
    const val HEARTBEAT = "ping"

    const val ACTION_SUBSCRIBE = 1
    const val ACTION_UNSUBSCRIBE = 0

    const val MODE_LTP = 1
    const val MODE_QUOTE = 2

    const val EXCHANGE_NSE_CM = 1

    /** NIFTY 50 index on NSE. */
    const val NIFTY_TOKEN = "99926000"

    private const val LTP_PACKET = 51
    private const val QUOTE_PACKET = 123

    /** Parses one binary packet; null for anything that isn't a price packet. */
    fun parse(bytes: ByteArray): Tick? {
        if (bytes.size < LTP_PACKET) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val mode = bytes[0].toInt() and 0xff
        if (mode !in 1..4) return null
        val exchange = bytes[1].toInt() and 0xff
        var end = 2
        while (end < 27 && bytes[end].toInt() != 0) end++
        val token = String(bytes, 2, end - 2, Charsets.US_ASCII).trim()
        if (token.isEmpty()) return null
        val ts = b.getLong(35)
        val ltp = b.getLong(43) / 100.0
        if (mode < MODE_QUOTE || bytes.size < QUOTE_PACKET) {
            return Tick(mode, exchange, token, ts, ltp)
        }
        return Tick(
            mode = mode,
            exchangeType = exchange,
            token = token,
            exchangeTimeMs = ts,
            ltp = ltp,
            lastTradedQty = b.getLong(51),
            avgPrice = b.getLong(59) / 100.0,
            dayVolume = b.getLong(67),
            open = b.getLong(91) / 100.0,
            high = b.getLong(99) / 100.0,
            low = b.getLong(107) / 100.0,
            prevClose = b.getLong(115) / 100.0,
        )
    }

    /** Subscribe / unsubscribe request. Tokens are sent in one exchange group. */
    fun request(action: Int, mode: Int, exchangeType: Int, tokens: List<String>, correlationId: String): String {
        val list = tokens.joinToString(",") { "\"" + it.filter { c -> c.isLetterOrDigit() } + "\"" }
        val id = correlationId.filter { it.isLetterOrDigit() }.take(10)
        return "{\"correlationID\":\"$id\",\"action\":$action,\"params\":{\"mode\":$mode," +
            "\"tokenList\":[{\"exchangeType\":$exchangeType,\"tokens\":[$list]}]}}"
    }
}
