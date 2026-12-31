package com.akat47.goldensnitch.data

import android.content.Context
import com.akat47.goldensnitch.engine.Bar
import com.akat47.goldensnitch.engine.GoldenCross
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.Indicators
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.engine.UniverseStock
import com.akat47.goldensnitch.engine.r2
import com.akat47.goldensnitch.engine.utcDateStr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

data class Progress(val done: Int, val total: Int, val found: Int)

/** Price chart for the detail sheet. Overlays are aligned with [closes]. */
class PriceHistory(
    val closes: List<Double>,
    val firstLabel: String,
    val lastLabel: String,
    val overlays: Map<String, List<Double?>>,
)

/**
 * Runs the scans on the phone: fetches candles from Yahoo, feeds them to the
 * ported engines, and saves results. One scan at a time across the app and
 * the background worker.
 */
class ScanRepository(context: Context) {

    private val store = Store.get(context)
    private val stockList = StockList(context)

    /** Builds today's intraday universe (≈2,000 daily-candle fetches). */
    suspend fun buildUniverse(onProgress: (Progress) -> Unit = {}): UniverseCache = lock.withLock {
        val now = System.currentTimeMillis()
        val today = Ist.dateStr(now)
        val stocks = stockList.load()
        val found = Collections.synchronizedList(ArrayList<UniverseStock>())
        val failed = forEachWithRetry(stocks, { d -> onProgress(Progress(d, stocks.size, found.size)) }) { s ->
            val chart = Yahoo.daily(s.ticker, 65) ?: return@forEachWithRetry false
            // Use completed sessions only, so prevClose really is yesterday's close.
            val rows = chart.bars.filter { Ist.dateStr(it.t * 1000) != today }
            Intraday.qualify(s.ticker, s.name, rows)?.let { found += it }
            true
        }
        val cache = UniverseCache(today, now, stocks.size - failed, found.sortedBy { it.ticker })
        store.saveUniverse(cache)
        cache
    }

    /** One momentum scan over today's universe. */
    suspend fun intradayScan(universe: UniverseCache, onProgress: (Progress) -> Unit = {}): IntradayScan = lock.withLock {
        val now = System.currentTimeMillis()
        val mins = Ist.minsOf(now)
        if (Ist.isWeekday(now) && mins >= Intraday.MARKET_OPEN && mins < Intraday.NO_TRADE_END) {
            // 09:15–09:30: opening volatility trap — no signals (same as the web app).
            // Not saved, so the last real scan stays on screen.
            return@withLock IntradayScan(now, null, 0, 0, true, emptyList())
        }
        // Finished candles only: Yahoo's last candle is usually still forming.
        val nifty = Yahoo.niftyToday()?.let { Intraday.niftyChange(Intraday.completedOnly(it.bars, now)) }
        val signals = Collections.synchronizedList(ArrayList<IntradaySignal>())
        val candidates = java.util.concurrent.ConcurrentHashMap<String, List<com.akat47.goldensnitch.engine.Bar>>()
        val stocks = universe.stocks
        val failed = forEachWithRetry(stocks, { d -> onProgress(Progress(d, stocks.size, signals.size)) }) { u ->
            val bars = fiveMinBars(u.ticker, now) ?: return@forEachWithRetry false
            val rows = Intraday.completedOnly(bars, now)
            Intraday.scanSymbol(
                ticker = u.ticker, name = u.name, rows = rows,
                prevClose = u.prevClose, avgDailyVol = u.avgDailyVol.toDouble(),
                niftyChange = nifty, nowMs = now,
                minCandlesOnSide = Intraday.MIN_CANDLES_ON_SIDE,
                maxBuyRsi = Intraday.MAX_BUY_RSI,
            )?.let { candidates[u.ticker] = rows; signals += it }
            true
        }
        // Second pass for the few candidates: re-score with NSE's official open
        // (Yahoo's daily candle carries it; the 5-minute feed can miss the opening auction).
        val confirmed = signals.toList().mapNotNull { sig ->
            val u = stocks.firstOrNull { it.ticker == sig.ticker } ?: return@mapNotNull sig
            val open = officialOpen(sig.ticker, now) ?: return@mapNotNull sig
            Intraday.scanSymbol(
                ticker = u.ticker, name = u.name, rows = candidates[u.ticker] ?: return@mapNotNull sig,
                prevClose = u.prevClose, avgDailyVol = u.avgDailyVol.toDouble(),
                niftyChange = nifty, nowMs = now,
                officialOpen = open,
                minCandlesOnSide = Intraday.MIN_CANDLES_ON_SIDE,
                maxBuyRsi = Intraday.MAX_BUY_RSI,
            )
        }
        val scan = IntradayScan(now, nifty?.r2(), stocks.size, failed, false, confirmed.sortedWith(Intraday.signalOrder))
        store.saveIntraday(scan)
        scan
    }

    /** Today's official open from Yahoo's daily candle, or null if it isn't there yet. */
    private suspend fun officialOpen(ticker: String, nowMs: Long): Double? = try {
        val today = Ist.dateStr(nowMs)
        Yahoo.daily(ticker, 7)?.bars?.lastOrNull { Ist.dateStr(it.t * 1000) == today }?.open?.takeIf { it > 0 }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** 50/200-day crossover scan across the whole NSE list. */
    suspend fun goldenScan(onProgress: (Progress) -> Unit = {}): GoldenScan = lock.withLock {
        val now = System.currentTimeMillis()
        val stocks = stockList.load()
        val results = Collections.synchronizedList(ArrayList<GoldenResult>())
        val golden = AtomicInteger()
        val failed = forEachWithRetry(stocks, { d -> onProgress(Progress(d, stocks.size, golden.get())) }) { s ->
            val chart = Yahoo.daily(s.ticker, 420) ?: return@forEachWithRetry false
            val closes = DoubleArray(chart.bars.size) { chart.bars[it].close }
            val volumes = DoubleArray(chart.bars.size) { chart.bars[it].volume }
            val dates = chart.bars.map { utcDateStr(it.t) }
            GoldenCross.analyse(s.ticker, s.name, closes, dates, now, volumes)?.let {
                results += it
                if (it.isGolden) golden.incrementAndGet()
            }
            true
        }
        val scan = GoldenScan(now, stocks.size, failed, ArrayList(results))
        store.saveGolden(scan)
        scan
    }

    /** Candles + overlays for the detail sheet. */
    suspend fun history(ticker: String, intraday: Boolean): PriceHistory? {
        if (intraday) {
            val chart = Yahoo.fiveMin(ticker) ?: return null
            val bars = chart.bars
            if (bars.isEmpty()) return null
            val lastDay = Ist.dateStr(bars.last().t * 1000)
            val start = bars.indexOfFirst { Ist.dateStr(it.t * 1000) == lastDay }
            val day = bars.subList(start, bars.size)
            val all = DoubleArray(bars.size) { bars[it].close }
            val ema9 = Indicators.ema(all, 9).toList().subList(start, bars.size)
            val vwap = Indicators.vwap(
                DoubleArray(day.size) { day[it].high }, DoubleArray(day.size) { day[it].low },
                DoubleArray(day.size) { day[it].close }, DoubleArray(day.size) { day[it].volume },
            ).map<Double?> { it }
            return PriceHistory(
                closes = day.map { it.close },
                firstLabel = Ist.hhmm(day.first().t * 1000),
                lastLabel = Ist.hhmm(day.last().t * 1000),
                overlays = mapOf("VWAP" to vwap, "EMA 9" to ema9),
            )
        } else {
            val chart = Yahoo.daily(ticker, 600) ?: return null
            val bars = chart.bars
            if (bars.size < 30) return null
            val all = DoubleArray(bars.size) { bars[it].close }
            val from = maxOf(0, bars.size - 260)
            val sma50 = Indicators.sma(all, 50).toList().subList(from, bars.size)
            val sma200 = Indicators.sma(all, 200).toList().subList(from, bars.size)
            return PriceHistory(
                closes = all.toList().subList(from, bars.size),
                firstLabel = utcDateStr(bars[from].t),
                lastLabel = utcDateStr(bars.last().t),
                overlays = mapOf("50-day" to sma50, "200-day" to sma200),
            )
        }
    }

    /**
     * 5-minute candles for the last two sessions. The first call of the day
     * fetches both sessions; later calls fetch only today and merge, which
     * cuts Yahoo traffic roughly in half and keeps us under its rate limit.
     */
    private suspend fun fiveMinBars(ticker: String, nowMs: Long): List<Bar>? {
        val today = Ist.dateStr(nowMs)
        val cached = synchronized(cacheLock) {
            if (cacheDay != today) { fiveMinCache.clear(); cacheDay = today }
            fiveMinCache[ticker]
        }
        val merged = if (cached == null) {
            Yahoo.fiveMin(ticker)?.bars ?: return null
        } else {
            val fresh = Yahoo.fiveMinToday(ticker)?.bars ?: return null
            val todayFresh = fresh.filter { Ist.dateStr(it.t * 1000) == today }
            if (todayFresh.isEmpty()) cached else cached.filter { it.t < todayFresh.first().t } + todayFresh
        }
        synchronized(cacheLock) { if (cacheDay == today) fiveMinCache[ticker] = merged }
        return merged
    }

    /**
     * Runs [block] over [items] with bounded concurrency, then retries the
     * failures once, gently. Returns how many still failed.
     */
    private suspend fun <T> forEachWithRetry(
        items: List<T>,
        onDone: (Int) -> Unit,
        block: suspend (T) -> Boolean,
    ): Int {
        val failed = forEachParallel(items, CONCURRENCY, onDone, block)
        // If most requests failed, Yahoo is down or blocking us — retrying won't help.
        if (failed.isEmpty() || failed.size > items.size / 2) return failed.size
        delay(1_500)
        return forEachParallel(failed, RETRY_CONCURRENCY, {}, block).size
    }

    /** Runs [block] over [items] with bounded concurrency; returns the items that failed. */
    private suspend fun <T> forEachParallel(
        items: List<T>,
        concurrency: Int,
        onDone: (Int) -> Unit,
        block: suspend (T) -> Boolean,
    ): List<T> = coroutineScope {
        val sem = Semaphore(concurrency)
        val done = AtomicInteger()
        val failed = Collections.synchronizedList(ArrayList<T>())
        items.map { item ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val ok = try {
                        block(item)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
                    if (!ok) failed += item
                    onDone(done.incrementAndGet())
                }
            }
        }.awaitAll()
        ArrayList(failed)
    }

    companion object {
        private const val CONCURRENCY = 12
        private const val RETRY_CONCURRENCY = 2
        private val lock = Mutex()
        val isBusy: Boolean get() = lock.isLocked

        private val cacheLock = Any()
        private val fiveMinCache = HashMap<String, List<Bar>>()
        private var cacheDay: String? = null
    }
}
