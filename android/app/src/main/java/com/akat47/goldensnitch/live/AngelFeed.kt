package com.akat47.goldensnitch.live

import com.akat47.goldensnitch.data.angel.AngelSession
import com.akat47.goldensnitch.data.angel.AngelWire
import com.akat47.goldensnitch.data.angel.Tick
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.Timer
import java.util.concurrent.TimeUnit
import kotlin.concurrent.fixedRateTimer

/**
 * One SmartAPI WebSocket 2.0 connection in Quote mode (price + day volume).
 * Reconnecting is the caller's job: [onClosed] fires exactly once per
 * connection, with authFailed = true when the server refused the session.
 */
class AngelFeed(
    private val session: AngelSession,
    private val apiKey: String,
    private val clientCode: String,
    private val tokens: List<String>,
    private val bearer: Boolean,
    private val onOpen: () -> Unit,
    private val onTick: (Tick) -> Unit,
    private val onClosed: (reason: String, authFailed: Boolean) -> Unit,
) {
    @Volatile private var socket: WebSocket? = null
    @Volatile private var finished = false

    /** Last time anything (a tick or a heartbeat reply) arrived. */
    @Volatile var lastMessageMs = 0L
        private set
    private var heartbeat: Timer? = null

    fun connect() {
        val auth = if (bearer) "Bearer ${session.jwt}" else session.jwt
        val request = Request.Builder()
            .url(AngelWire.URL)
            .header("Authorization", auth)
            .header("x-api-key", apiKey)
            .header("x-client-code", clientCode)
            .header("x-feed-token", session.feedToken)
            .build()
        socket = client.newWebSocket(request, listener)
    }

    fun close() {
        finished = true
        heartbeat?.cancel()
        socket?.close(1000, "bye")
        socket = null
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            tokens.chunked(CHUNK).forEachIndexed { i, chunk ->
                webSocket.send(
                    AngelWire.request(
                        AngelWire.ACTION_SUBSCRIBE, AngelWire.MODE_QUOTE, AngelWire.EXCHANGE_NSE_CM,
                        chunk, "gs" + i.toString().padStart(6, '0'),
                    )
                )
            }
            lastMessageMs = System.currentTimeMillis()
            heartbeat = fixedRateTimer("angel-heartbeat", daemon = true, initialDelay = 10_000, period = 10_000) {
                socket?.send(AngelWire.HEARTBEAT)
            }
            onOpen()
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            lastMessageMs = System.currentTimeMillis()
            AngelWire.parse(bytes.toByteArray())?.let(onTick)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            lastMessageMs = System.currentTimeMillis()
            // "pong", or a JSON error for a bad subscription — nothing to do either way.
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            finish("closed ($code)", authFailed = false)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            finish(
                if (code != null) "HTTP $code" else (t.message ?: t.javaClass.simpleName),
                authFailed = code == 401 || code == 403,
            )
        }
    }

    private fun finish(reason: String, authFailed: Boolean) {
        heartbeat?.cancel()
        socket = null
        if (finished) return
        finished = true
        onClosed(reason, authFailed)
    }

    companion object {
        private const val CHUNK = 200

        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .build()
        }
    }
}
