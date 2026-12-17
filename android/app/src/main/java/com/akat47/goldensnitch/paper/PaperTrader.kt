package com.akat47.goldensnitch.paper

import android.content.Context
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.data.Yahoo
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveHub
import com.akat47.goldensnitch.notify.Notifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Places a paper order for each intraday alert that reached the phone and
 * keeps the paper book up to date. Nothing here talks to a broker.
 */
object PaperTrader {

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastRefreshMs = 0L

    /**
     * [sent]: the alerts just posted, with whether each was a BUY/SELL NOW trigger.
     * One paper trade per stock per day; a BUY/SELL NOW alert for a stock still
     * waiting at its entry turns that order into a market fill.
     */
    fun onAlerts(context: Context, scan: IntradayScan, sent: List<Pair<IntradaySignal, Boolean>>) {
        val store = Store.get(context)
        val settings = store.settings.value
        if (!settings.paperTrading || sent.isEmpty() || scan.reviewOnly || scan.noTradeWindow) return
        val date = Ist.dateStr(scan.atMs)
        store.updatePaper { list ->
            val byId = LinkedHashMap<String, PaperTrade>().apply { list.forEach { put(it.id, it) } }
            for ((s, trigger) in sent) {
                val qty = PaperTrade.sizeFor(s.entry, s.sl, settings.paperRisk.toDouble())
                if (qty <= 0 || !(s.ltp > 0)) continue
                val id = "$date:${s.ticker}"
                val existing = byId[id]
                if (existing == null || (trigger && existing.state == PaperState.PENDING)) {
                    // With Angel One streaming, the tick at this moment is a real fill price.
                    val tick = if (trigger) LiveHub.livePrice(s.ticker, maxAgeMs = 30_000L) else null
                    byId[id] = PaperTrade(
                        id = id, date = date, ticker = s.ticker, name = s.name, bull = s.isBull, qty = qty,
                        placedMs = scan.atMs, market = trigger, placedPrice = tick?.first ?: s.ltp,
                        liveFill = tick != null, sim = PaperSim.VERSION,
                        entry = s.entry, sl = s.sl, t1 = s.t1, t2 = s.t2, score = s.score,
                        signal = runCatching {
                            Store.signalJson(s).apply {
                                put("niftyChange", scan.niftyChange ?: org.json.JSONObject.NULL)
                                put("scanAtMs", scan.atMs)
                                put("source", scan.source)
                                put("alert", if (trigger) "TRIGGER" else "STRONG")
                            }.toString()
                        }.getOrNull(),
                    )
                }
            }
            byId.values.toList()
        }
        refreshSoon(context, force = true)
    }

    fun hasActive(context: Context): Boolean = Store.get(context).paper.value.any { it.active || needsResettle(it, System.currentTimeMillis()) }

    /** Settled under older rules and recent enough that 1-minute candles still exist (Yahoo keeps ~a week). */
    private fun needsResettle(t: PaperTrade, now: Long) = t.sim < PaperSim.VERSION && now - t.placedMs < 6 * 86_400_000L

    /** Settles in the background; at most once a minute unless [force]. */
    fun refreshSoon(context: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshMs < 60_000L) return
        lastRefreshMs = now
        val app = context.applicationContext
        scope.launch { runCatching { update(app) } }
    }

    /** Re-plays every unfinished paper trade on fresh 5-minute candles and notifies fills and exits. */
    suspend fun update(context: Context) = mutex.withLock {
        val store = Store.get(context)
        val now = System.currentTimeMillis()
        val resettle = store.paper.value.filter { !it.active && needsResettle(it, now) }
        val active = store.paper.value.filter { it.active } + resettle
        if (active.isEmpty()) return@withLock
        lastRefreshMs = now
        // 1-minute candles (5-minute if Yahoo has none), fetched once per stock.
        val chartCache = HashMap<String, Pair<List<com.akat47.goldensnitch.engine.Bar>, Long>?>()
        val replayed = active.map { t ->
            val data = chartCache.getOrPut(t.ticker) {
                fetch { Yahoo.oneMinWeek(t.ticker)?.bars?.takeIf { it.isNotEmpty() } }?.let { it to 60_000L }
                    ?: fetch { Yahoo.fiveMinWeek(t.ticker)?.bars }?.let { it to 300_000L }
            }
            when {
                data == null -> if (t.market && t.liveFill && t.state == PaperState.PENDING) {
                    // No candles right now: a live-priced market order still fills at its price.
                    t.copy(state = PaperState.OPEN, fillMs = t.placedMs, fillPrice = t.placedPrice)
                } else t
                // An older day the candles no longer cover: keep its result, just stop retrying.
                t in resettle && data.first.none { Ist.dateStr(it.t * 1000) == t.date } -> t.copy(sim = PaperSim.VERSION)
                else -> PaperSim.replay(t, data.first, now, data.second)
            }
        }
        val before = active.associateBy { it.id }
        val after = replayed.associateBy { it.id }
        store.updatePaper { list ->
            // Skip any trade that was replaced (re-placed) while candles were loading.
            list.map { cur -> after[cur.id]?.takeIf { it.placedMs == cur.placedMs } ?: cur }
        }
        val today = Ist.dateStr(now)
        for (t in replayed) {
            val old = before[t.id] ?: continue
            if (t.date != today || old in resettle) continue   // re-settling or an earlier day: no pushes
            notifyChange(context, old, t)
        }
        maybeDaySummary(context, now)
    }

    private fun notifyChange(context: Context, old: PaperTrade, t: PaperTrade) {
        val id = 5_000 + (t.ticker.hashCode() and 0x3FFF)
        val p = t.fillPrice
        val newFill = !old.filled && p != null
        val newT1 = old.t1Price == null && t.t1Price != null
        val closed = old.state != PaperState.CLOSED && t.state == PaperState.CLOSED
        val (title, body) = when {
            closed -> {
                val how = when (t.exitReason) {
                    "T2" -> "Target 2 hit at ${Fmt.price(t.exitPrice ?: 0.0)}"
                    "STOP" -> "Stopped out at ${Fmt.price(t.exitPrice ?: 0.0)}"
                    "BREAKEVEN" -> "Rest closed at the entry price after T1"
                    else -> "Squared off at 15:15 · ${Fmt.price(t.exitPrice ?: 0.0)}"
                }
                "📝 Paper ${t.ticker} closed · ${rupees(t.netPnl)}" to
                    "$how · ${t.qty} shares" + (t.rMultiple?.let { " · ${Fmt.num(it, 1)}R" } ?: "") + " · after ≈ charges"
            }
            newT1 -> "📝 Paper ${t.ticker}: T1 hit" to
                "Booked ${t.firstLot} @ ${Fmt.price(t.t1Price ?: 0.0)} · stop moved to ${Fmt.price(p ?: t.entry)} for the rest"
            newFill -> "📝 Paper ${t.side} ${t.ticker} · ${t.qty} @ ${Fmt.price(p!!)}" to
                "Stop ${Fmt.price(t.sl)} · T1 ${Fmt.price(t.t1)} · T2 ${Fmt.price(t.t2)} · risk ≈ ${rupees(t.plannedRisk, sign = false)}"
            else -> return
        }
        Notifier.post(context, id, Notifier.CH_PAPER, title, body, tab = "paper", ticker = t.ticker)
    }

    /** One push once every trade of the day has finished (after the square-off). */
    private fun maybeDaySummary(context: Context, now: Long) {
        if (Ist.minsOf(now) < PaperSim.SQUARE_OFF) return
        val store = Store.get(context)
        val today = Ist.dateStr(now)
        val day = store.paper.value.filter { it.date == today }
        if (day.isEmpty() || day.any { it.active }) return
        val traded = day.filter { it.filled }
        if (traded.isEmpty()) return
        if (store.claimToday(listOf("paper-summary"), now).isEmpty()) return
        val net = traded.sumOf { it.netPnl }
        val won = traded.count { it.netPnl > 0 }
        Notifier.post(
            context, 4_999, Notifier.CH_PAPER,
            "📝 Paper day: ${rupees(net)}",
            "${traded.size} trade${if (traded.size == 1) "" else "s"} · $won won, ${traded.size - won} lost · after ≈ charges",
            tab = "paper",
        )
    }

    private suspend fun <T> fetch(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    fun clear(context: Context) {
        Store.get(context).updatePaper { emptyList() }
    }

    /** "+₹1,240" / "−₹310". */
    fun rupees(x: Double, sign: Boolean = true): String {
        val v = Fmt.inr(abs(x))
        return when {
            !sign -> v
            x >= 0.5 -> "+$v"
            x <= -0.5 -> "−$v"
            else -> v
        }
    }
}
