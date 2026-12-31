package com.akat47.goldensnitch.live

import android.content.Context
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.data.ScanRepository
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.paper.PaperSim
import com.akat47.goldensnitch.paper.PaperTrader
import com.akat47.goldensnitch.data.angel.AngelClient
import com.akat47.goldensnitch.data.angel.AngelCreds
import com.akat47.goldensnitch.data.angel.AngelException
import com.akat47.goldensnitch.data.angel.AngelSession
import com.akat47.goldensnitch.data.angel.AngelWire
import com.akat47.goldensnitch.data.angel.CredentialStore
import com.akat47.goldensnitch.data.angel.ScripMaster
import com.akat47.goldensnitch.data.angel.Tick
import com.akat47.goldensnitch.engine.CandleBuilder
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.engine.UniverseStock
import com.akat47.goldensnitch.engine.r2
import com.akat47.goldensnitch.notify.AlertEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.min

enum class LiveState(val label: String) {
    OFF("Off"),
    STARTING("Starting"),
    PREPARING("Preparing"),
    CONNECTING("Connecting"),
    LIVE("Live"),
    RECONNECTING("Reconnecting"),
    STOPPED("Stopped"),
    ERROR("Error"),
}

data class LiveStatus(
    val state: LiveState = LiveState.OFF,
    val message: String = "",
    val stocks: Int = 0,
    val lastTickMs: Long = 0,
    val lastScanMs: Long = 0,
    val signals: Int = 0,
    /** Where prices come from: Angel One's live feed, or Yahoo polled every 5 minutes. */
    val source: String = SOURCE_ANGEL,
) {
    val active: Boolean get() = state in ACTIVE
    val isYahoo: Boolean get() = source == SOURCE_YAHOO

    companion object {
        const val SOURCE_ANGEL = "angel"
        const val SOURCE_YAHOO = "yahoo"
        private val ACTIVE = setOf(LiveState.STARTING, LiveState.PREPARING, LiveState.CONNECTING, LiveState.LIVE, LiveState.RECONNECTING)
    }
}

/** Live-feed status for the UI, notification and background worker. */
object LiveHub {
    private val _status = MutableStateFlow(LiveStatus())
    val status: StateFlow<LiveStatus> = _status.asStateFlow()

    internal fun set(s: LiveStatus) { _status.value = s }

    private val requests = Channel<Unit>(Channel.CONFLATED)

    /** Asks the Yahoo auto-scanner to scan now instead of at the next 5-minute mark. */
    fun requestScan(): Boolean = requests.trySend(Unit).isSuccess

    internal fun drainRequests() { while (requests.tryReceive().isSuccess) Unit }

    private val prices = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, Long>>()

    internal fun putPrice(ticker: String, price: Double, atMs: Long) { prices[ticker] = price to atMs }

    /** Latest Angel One tick for [ticker] (price, time), if one arrived in the last [maxAgeMs]. */
    fun livePrice(ticker: String, maxAgeMs: Long = 120_000L): Pair<Double, Long>? =
        prices[ticker]?.takeIf { System.currentTimeMillis() - it.second <= maxAgeMs }

    /** Waits up to [timeoutMs]; true if a scan was requested meanwhile. */
    internal suspend fun awaitRequest(timeoutMs: Long): Boolean =
        timeoutMs > 0 && withTimeoutOrNull(timeoutMs) { requests.receive() } != null
}

/**
 * The live scanner for one trading day:
 *  1. logs in to Angel One (TOTP), builds or reuses today's universe;
 *  2. loads ~5 days of 5-minute candles per stock from Angel's REST API so
 *     EMA-50 / RSI start warm;
 *  3. streams prices over SmartAPI WebSocket 2.0 and builds 5-minute candles;
 *  4. at every candle close (09:35 → 14:45) scores the universe with the
 *     same engine as the manual scan and sends alerts. It stops at the
 *     14:45 entry cut-off: later signals can't be traded intraday.
 * Scoring uses NSE's official open from the quote stream, since the opening
 * auction print is often missing from the candles.
 * After a disconnect that misses a candle, today's candles are reloaded from
 * the REST API before scanning resumes, so a gap never fakes a volume spike.
 */
class LiveEngine(private val context: Context) {

    private val store = Store.get(context)
    private val repo = ScanRepository(context)

    private val builders = HashMap<String, CandleBuilder>()
    private val nifty = CandleBuilder()
    private var stocks: Map<String, UniverseStock> = emptyMap()   // token → stock
    private var missing = 0
    /** token → official day open / previous close, from Quote-mode ticks. */
    private val officialOpen = java.util.concurrent.ConcurrentHashMap<String, Double>()
    private val officialPrevClose = java.util.concurrent.ConcurrentHashMap<String, Double>()
    private var stoppedAtCutoff = false

    @Volatile private var lastTickMs = 0L
    @Volatile private var ready = false
    private val sessionLock = Mutex()
    private lateinit var creds: AngelCreds
    @Volatile private var currentSession: AngelSession? = null
    private val session: AngelSession get() = currentSession!!

    @Volatile private var status = LiveStatus()
    @Synchronized private fun emit(s: LiveStatus) { status = s; LiveHub.set(s) }
    @Synchronized private fun update(f: (LiveStatus) -> LiveStatus) = emit(f(status))

    suspend fun run() = coroutineScope {
        val saved = CredentialStore.get(context).load()
        if (!store.settings.value.liveMode || saved == null || !saved.complete) {
            runYahoo(null)
            return@coroutineScope
        }
        creds = saved
        emit(LiveStatus(LiveState.STARTING, "Logging in to Angel One…"))
        if (!loginWithRetry()) {
            // Keep scanning with delayed prices rather than not at all.
            runYahoo("${status.message} · scanning with Yahoo prices instead")
            return@coroutineScope
        }

        // Universe (Yahoo daily candles — yesterday's data, so delay doesn't matter)
        val universe = store.universeForToday() ?: run {
            update { it.copy(state = LiveState.PREPARING, message = "Building today's universe…") }
            repo.buildUniverse { p -> update { it.copy(message = "Building today's universe… ${p.done}/${p.total}") } }
        }
        if (universe.stocks.isEmpty()) {
            emit(LiveStatus(LiveState.ERROR, "No stocks qualified for today's universe"))
            return@coroutineScope
        }

        update { it.copy(state = LiveState.PREPARING, message = "Loading Angel One symbol list…") }
        val tokens = ScripMaster(context).tokens()
        if (tokens.isEmpty()) {
            emit(LiveStatus(LiveState.ERROR, "Couldn't download Angel One's symbol list — check your connection"))
            return@coroutineScope
        }
        val picked = universe.stocks
            .sortedByDescending { it.avgTurnoverCr }
            .mapNotNull { u -> tokens[u.ticker.uppercase()]?.let { it to u } }
            .take(MAX_STOCKS)
        stocks = picked.toMap()
        missing = universe.stocks.size - picked.size
        picked.forEach { builders[it.first] = CandleBuilder() }
        update { it.copy(stocks = picked.size) }

        // History: ~5 calendar days so the indicators are warm at 09:15
        val now = System.currentTimeMillis()
        loadHistory(fromMs = sessionStartMs(now - 5 * DAY_MS), label = "Loading candle history")

        // Stream
        val feedJob = launch { runFeed() }
        if (Ist.minsOf(System.currentTimeMillis()) >= Intraday.MARKET_OPEN) {
            // Started mid-session: catch up on candles that closed while history was loading.
            loadHistory(fromMs = sessionStartMs(System.currentTimeMillis()), label = "Catching up on today's candles")
            if (status.state == LiveState.LIVE) update { it.copy(message = "Streaming ${stocks.size} stocks") }
        }
        ready = true

        // Candle-close loop
        try {
            while (isActive) {
                val nowMs = System.currentTimeMillis()
                val boundary = nowMs - Math.floorMod(nowMs, INTERVAL_MS) + INTERVAL_MS
                if (!Ist.isWeekday(boundary) || Ist.minsOf(boundary) > Intraday.MARKET_CLOSE ||
                    Ist.dateStr(boundary) != Ist.dateStr(now)
                ) break
                delay(boundary + SETTLE_MS - nowMs)
                builders.values.forEach { it.closeIfDue(boundary) }
                nifty.closeIfDue(boundary)
                val mins = Ist.minsOf(boundary)
                if (mins > Intraday.NEW_ENTRY_CUTOFF) {
                    stoppedAtCutoff = true
                    break
                }
                if (ready && mins >= FIRST_SCAN_MINS) {
                    scan(boundary)
                    PaperTrader.update(context)
                }
                update { it.copy(lastTickMs = lastTickMs) }
                if (mins >= HOLIDAY_CHECK_MINS && lastTickMs == 0L) {
                    emit(status.copy(state = LiveState.STOPPED, message = "No live prices today — market holiday?"))
                    feedJob.cancel()
                    return@coroutineScope
                }
            }
        } finally {
            feedJob.cancel()
        }
        paperUntilSquareOff()
        emit(
            status.copy(
                state = LiveState.STOPPED,
                message = if (stoppedAtCutoff) "No new entries after 14:45 · last scan ${Ist.hhmm(status.lastScanMs)}"
                else "Market closed · last scan ${Ist.hhmm(status.lastScanMs)}",
            )
        )
    }

    // ── Yahoo auto-scan (no Angel One) ────────────────────

    /**
     * Without Angel One: scans today's universe from Yahoo's 5-minute candles
     * shortly after every 5-minute mark (09:35 → 14:45), or straight away when
     * the app asks for a scan. Yahoo needs a few seconds to publish a candle.
     */
    private suspend fun runYahoo(note: String?) = coroutineScope {
        LiveHub.drainRequests()
        emit(LiveStatus(LiveState.PREPARING, note ?: "Getting ready…", source = LiveStatus.SOURCE_YAHOO))
        val universe = store.universeForToday() ?: run {
            update { it.copy(message = "Building today's universe…") }
            repo.buildUniverse { p -> update { it.copy(message = "Building today's universe… ${p.done}/${p.total}") } }
        }
        if (universe.stocks.isEmpty()) {
            emit(status.copy(state = LiveState.ERROR, message = "No stocks qualified for today's universe"))
            return@coroutineScope
        }
        val idle = "Scanning ${universe.stocks.size} stocks every 5 minutes"
        val last = store.intraday.value?.takeIf { Ist.dateStr(it.atMs) == Ist.dateStr(System.currentTimeMillis()) }
        update {
            it.copy(
                state = LiveState.LIVE, stocks = universe.stocks.size, message = note ?: idle,
                lastScanMs = last?.atMs ?: 0L, signals = last?.signals?.size ?: 0,
            )
        }
        var holidayChecked = false
        // Started mid-session with nothing recent: scan straight away.
        var scanNow = (last == null || System.currentTimeMillis() - last.atMs > INTERVAL_MS) &&
            Ist.minsOf(System.currentTimeMillis()) in FIRST_SCAN_MINS..Intraday.NEW_ENTRY_CUTOFF
        while (isActive) {
            if (!scanNow) {
                val nowMs = System.currentTimeMillis()
                val boundary = nowMs - Math.floorMod(nowMs, INTERVAL_MS) + INTERVAL_MS
                if (!Ist.isWeekday(nowMs) || Ist.dateStr(boundary) != Ist.dateStr(nowMs) ||
                    Ist.minsOf(boundary) > Intraday.NEW_ENTRY_CUTOFF
                ) {
                    stoppedAtCutoff = true
                    break
                }
                val requested = LiveHub.awaitRequest(boundary + YAHOO_SETTLE_MS - nowMs)
                if (!requested && Ist.minsOf(boundary) < FIRST_SCAN_MINS) continue
            }
            scanNow = false
            val mins = Ist.minsOf(System.currentTimeMillis())
            if (mins < Intraday.NO_TRADE_END) continue
            if (mins > Intraday.NEW_ENTRY_CUTOFF) {
                stoppedAtCutoff = true
                break
            }
            if (!holidayChecked) {
                val nifty = try { Yahoo.niftyToday() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                if (nifty != null) {
                    holidayChecked = true
                    val today = Ist.dateStr(System.currentTimeMillis())
                    if (nifty.bars.none { Ist.dateStr(it.t * 1000) == today }) {
                        emit(status.copy(state = LiveState.STOPPED, message = "No prices today — market holiday?"))
                        return@coroutineScope
                    }
                }
            }
            update { it.copy(message = "Scanning ${universe.stocks.size} stocks…") }
            val scan = try {
                repo.intradayScan(universe) { p -> update { it.copy(message = "Scanning… ${p.done}/${p.total}") } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (scan == null || scan.noTradeWindow) {
                update { it.copy(message = "Scan failed — trying again at the next 5-minute mark") }
                continue
            }
            AlertEngine.onIntraday(context, scan)
            PaperTrader.update(context)
            update { it.copy(lastScanMs = scan.atMs, signals = scan.signals.size, message = idle) }
        }
        paperUntilSquareOff()
        emit(
            status.copy(
                state = LiveState.STOPPED,
                message = if (stoppedAtCutoff) "No new entries after 14:45" + (if (status.lastScanMs > 0) " · last scan ${Ist.hhmm(status.lastScanMs)}" else "")
                else "Stopped",
            )
        )
    }

    /**
     * After the last scan (14:45), keep settling paper trades every 5 minutes
     * until they've all finished — pending orders expire at 14:45, open ones are
     * squared off at 15:15.
     */
    private suspend fun paperUntilSquareOff() {
        val today = Ist.dateStr(System.currentTimeMillis())
        while (currentCoroutineContext().isActive && PaperTrader.hasActive(context)) {
            val nowMs = System.currentTimeMillis()
            if (Ist.dateStr(nowMs) != today || Ist.minsOf(nowMs) > PaperSim.SQUARE_OFF + 15) break
            val n = Store.get(context).paper.value.count { it.active && it.date == today }
            if (n == 0) break
            update { it.copy(message = "Tracking $n paper trade${if (n == 1) "" else "s"} until the 15:15 square-off") }
            val boundary = nowMs - Math.floorMod(nowMs, INTERVAL_MS) + INTERVAL_MS
            delay(boundary + YAHOO_SETTLE_MS - nowMs)
            PaperTrader.update(context)
        }
    }

    // ── Login ─────────────────────────────────────────────

    private suspend fun loginWithRetry(): Boolean {
        repeat(3) { attempt ->
            try {
                currentSession = AngelClient.login(creds)
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: AngelException) {
                if (e.authProblem) {
                    emit(LiveStatus(LiveState.ERROR, "Angel One login failed: ${e.message}"))
                    return false
                }
                update { it.copy(message = "Login failed, retrying… (${e.message})") }
            } catch (e: Exception) {
                update { it.copy(message = "Can't reach Angel One, retrying…") }
            }
            delay(10_000L * (attempt + 1))
        }
        emit(LiveStatus(LiveState.ERROR, "Couldn't log in to Angel One — check your connection"))
        return false
    }

    private suspend fun relogin(): Boolean = sessionLock.withLock {
        try {
            currentSession = AngelClient.login(creds)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // ── History (REST) ────────────────────────────────────

    private suspend fun loadHistory(fromMs: Long, label: String) {
        val all = stocks.keys.toList() + AngelWire.NIFTY_TOKEN
        var done = 0
        for (token in all) {
            val toMs = System.currentTimeMillis()
            val bars = fetchCandles(token, fromMs, toMs)
            if (bars != null) (if (token == AngelWire.NIFTY_TOKEN) nifty else builders[token])?.seed(bars, toMs)
            done++
            if (done % 10 == 0 || done == all.size) {
                update { it.copy(state = if (it.state == LiveState.LIVE) LiveState.LIVE else LiveState.PREPARING, message = "$label… $done/${all.size}") }
            }
        }
    }

    private suspend fun fetchCandles(token: String, fromMs: Long, toMs: Long): List<com.akat47.goldensnitch.engine.Bar>? {
        repeat(2) { attempt ->
            try {
                return AngelClient.candles(session, creds.apiKey, token, fromMs, toMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AngelException) {
                if (!e.authProblem || attempt > 0 || !relogin()) return null
            } catch (e: Exception) {
                return null
            }
        }
        return null
    }

    // ── WebSocket ─────────────────────────────────────────

    private suspend fun runFeed() = coroutineScope {
        val tokens = stocks.keys.toList() + AngelWire.NIFTY_TOKEN
        var attempt = 0
        var bearer = true
        var authFailures = 0
        var droppedAt = 0L
        while (isActive) {
            val closed = CompletableDeferred<Pair<String, Boolean>>()
            val feed = AngelFeed(
                session = session, apiKey = creds.apiKey, clientCode = creds.clientCode.trim(),
                tokens = tokens, bearer = bearer,
                onOpen = {
                    attempt = 0
                    authFailures = 0
                    val gap = if (droppedAt > 0) System.currentTimeMillis() - droppedAt else 0L
                    update { it.copy(state = LiveState.LIVE, message = "Streaming ${stocks.size} stocks") }
                    if (gap > INTERVAL_MS && Ist.minsOf(System.currentTimeMillis()) >= Intraday.MARKET_OPEN) {
                        // Missed at least one candle: reload today's candles before trusting scans again.
                        ready = false
                        launch {
                            loadHistory(sessionStartMs(System.currentTimeMillis()), "Refilling missed candles")
                            ready = true
                            update { it.copy(message = "Streaming ${stocks.size} stocks") }
                        }
                    }
                },
                onTick = ::onTick,
                onClosed = { reason, auth -> closed.complete(reason to auth) },
            )
            update { it.copy(state = if (droppedAt == 0L) LiveState.CONNECTING else LiveState.RECONNECTING) }
            feed.connect()

            // Watchdog: a socket can go quiet without closing.
            val watchdog = launch {
                while (isActive) {
                    delay(15_000)
                    val m = Ist.minsOf(System.currentTimeMillis())
                    val silentFor = System.currentTimeMillis() - feed.lastMessageMs
                    if (feed.lastMessageMs > 0 && m in Intraday.MARKET_OPEN until Intraday.MARKET_CLOSE && silentFor > 60_000) {
                        feed.close()
                        closed.complete("no data for a minute" to false)
                    }
                    update { it.copy(lastTickMs = lastTickMs) }
                }
            }
            val (reason, authFailed) = try {
                closed.await()
            } finally {
                watchdog.cancel()
                feed.close()
            }
            droppedAt = System.currentTimeMillis()
            if (authFailed) {
                authFailures++
                if (authFailures == 1) {
                    bearer = !bearer                 // the two official SDKs send the token differently
                } else {
                    relogin()
                    bearer = true
                    authFailures = 0
                }
            }
            attempt++
            val wait = min(60_000L, 2_000L shl min(attempt, 5))
            update { it.copy(state = LiveState.RECONNECTING, message = "Connection lost ($reason) — retrying in ${wait / 1000}s") }
            delay(wait)
        }
    }

    private fun onTick(t: Tick) {
        val now = System.currentTimeMillis()
        lastTickMs = now
        var ts = t.exchangeTimeMs
        if (ts in 1 until 100_000_000_000L) ts *= 1000          // seconds → ms, just in case
        if (ts <= 0 || abs(ts - now) > 10 * 60_000L) ts = now    // bad exchange clock → use ours
        val b = if (t.token == AngelWire.NIFTY_TOKEN) nifty else builders[t.token] ?: return
        t.open?.takeIf { it > 0 }?.let { officialOpen[t.token] = it }
        t.prevClose?.takeIf { it > 0 }?.let { officialPrevClose[t.token] = it }
        b.onTick(ts, t.ltp, t.dayVolume)
        stocks[t.token]?.let { if (t.ltp > 0) LiveHub.putPrice(it.ticker, t.ltp, now) }
    }

    // ── Scan ──────────────────────────────────────────────

    private fun scan(atMs: Long) {
        val today = Ist.dateStr(atMs)
        val niftyToday = nifty.completed().filter { Ist.dateStr(it.t * 1000) == today }
        val niftyChange = Intraday.niftyChange(niftyToday, officialOpen[AngelWire.NIFTY_TOKEN])
        val signals = stocks.mapNotNull { (token, u) ->
            val rows = builders[token]?.completed() ?: return@mapNotNull null
            runCatching {
                Intraday.scanSymbol(
                    ticker = u.ticker, name = u.name, rows = rows,
                    prevClose = officialPrevClose[token] ?: u.prevClose, avgDailyVol = u.avgDailyVol.toDouble(),
                    niftyChange = niftyChange, nowMs = atMs,
                    officialOpen = officialOpen[token],
                    minCandlesOnSide = Intraday.MIN_CANDLES_ON_SIDE,
                    maxBuyRsi = Intraday.MAX_BUY_RSI,
                )
            }.getOrNull()
        }.sortedWith(Intraday.signalOrder)
        val scan = IntradayScan(
            atMs = atMs,
            niftyChange = niftyChange?.r2(),
            scanned = stocks.size,
            failed = missing,
            noTradeWindow = false,
            signals = signals,
            source = IntradayScan.SOURCE_ANGEL,
        )
        store.saveIntraday(scan)
        AlertEngine.onIntraday(context, scan)
        update { it.copy(lastScanMs = atMs, signals = signals.size, lastTickMs = lastTickMs) }
    }

    companion object {
        /** One WebSocket connection; the universe rarely comes close. */
        const val MAX_STOCKS = 900
        private const val INTERVAL_MS = 300_000L
        private const val SETTLE_MS = 2_500L
        /** Yahoo publishes a finished 5-minute candle some seconds after the mark. */
        private const val YAHOO_SETTLE_MS = 40_000L
        private const val DAY_MS = 86_400_000L
        /** First scan at 09:35, when four candles of the day have closed. */
        private const val FIRST_SCAN_MINS = Intraday.NO_TRADE_END + 5
        private const val HOLIDAY_CHECK_MINS = 9 * 60 + 45

        /** 09:15 IST on the IST day of [epochMs]. */
        fun sessionStartMs(epochMs: Long): Long {
            val ist = epochMs + Ist.OFFSET_MS
            val midnightIst = ist - Math.floorMod(ist, DAY_MS)
            return midnightIst - Ist.OFFSET_MS + Intraday.MARKET_OPEN * 60_000L
        }
    }
}
