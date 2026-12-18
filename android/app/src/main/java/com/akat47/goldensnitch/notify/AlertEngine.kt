package com.akat47.goldensnitch.notify

import android.content.Context
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.data.AlertItem
import com.akat47.goldensnitch.data.GoldenScan
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.data.Store
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.paper.PaperTrader

/**
 * Decides which scan results deserve a notification and posts them.
 *  - Intraday: a stock turning STRONG (score ≥ 80) and/or hitting its entry
 *    TRIGGER (BUY/SELL now). Each fires at most once per stock per day.
 *  - Golden cross: 50-day SMA crossing above the 200-day within the last
 *    3 sessions. Each cross fires once, ever.
 */
object AlertEngine {

    fun onIntraday(context: Context, scan: IntradayScan) {
        val store = Store.get(context)
        val s = store.settings.value
        if (s.alertCheckin && checkInDue(scan, System.currentTimeMillis()) &&
            store.claimToday(listOf(CHECKIN_KEY), scan.atMs).isNotEmpty()
        ) {
            val (title, body) = checkInText(scan)
            Notifier.post(context, Notifier.CHECKIN_ID, Notifier.CH_CHECKIN, title, body, tab = "intraday")
        }
        // Nothing before 09:30, and nothing new after the 14:45 cut-off.
        if (scan.noTradeWindow || scan.reviewOnly || scan.signals.isEmpty()) return

        // Triggers first so a stock that is both STRONG and triggering gets the BUY/SELL alert.
        val candidates = buildList {
            if (s.alertTrigger) scan.signals.filter { it.isTrigger }.forEach { add("T:${it.ticker}:${it.tradeSignal}" to it) }
            if (s.alertStrong) scan.signals.filter { it.isStrong }.forEach { add("S:${it.ticker}" to it) }
        }
        if (candidates.isEmpty()) return
        val fresh = store.claimToday(candidates.map { it.first }, scan.atMs)
        val toSend = candidates.filter { it.first in fresh }.distinctBy { it.second.ticker }
        if (toSend.isEmpty()) return

        val items = toSend.map { (key, sig) ->
            val trigger = key.startsWith("T:")
            AlertItem(scan.atMs, "intraday", sig.ticker, title(sig, trigger), body(sig, trigger))
        }
        store.addAlerts(items)
        PaperTrader.onAlerts(context, scan, toSend.map { (key, sig) -> sig to key.startsWith("T:") })

        val grouped = items.size > 1
        items.take(8).forEach {
            Notifier.post(
                context, id = 1000 + (it.ticker.hashCode() and 0xFFFF), channel = Notifier.CH_INTRADAY,
                title = it.title, body = it.body, tab = "intraday", ticker = it.ticker, group = grouped,
            )
        }
        if (grouped) Notifier.postIntradaySummary(context, items.size)
    }

    fun onGolden(context: Context, scan: GoldenScan) {
        val store = Store.get(context)
        onNearing(context, scan)
        if (!store.settings.value.alertGolden) return
        val crosses = scan.results.filter {
            it.isGolden && it.lastCross?.golden == true && (it.daysSince ?: 99) <= 3
        }.sortedBy { it.daysSince }
        if (crosses.isEmpty()) return
        val fresh = store.claimForever(crosses.map { "G:${it.ticker}:${it.lastCross!!.date}" })
        val news = crosses.filter { "G:${it.ticker}:${it.lastCross!!.date}" in fresh }
        if (news.isEmpty()) return

        val lines = news.map {
            val ago = when (it.daysSince) { 0 -> "today"; 1 -> "1 day ago"; else -> "${it.daysSince} days ago" }
            "${it.ticker} · crossed $ago" + (it.pctSince?.let { p -> " · ${Fmt.pct(p, 1)}" } ?: "")
        }
        val title = if (news.size == 1) "✦ Golden cross: ${news[0].ticker}" else "✦ ${news.size} fresh golden crosses"
        val body = if (news.size == 1) "${news[0].name} — ${lines[0].substringAfter(" · ")}"
                   else news.take(4).joinToString(", ") { it.ticker } + if (news.size > 4) " +${news.size - 4} more" else ""
        store.addAlerts(listOf(AlertItem(scan.atMs, "golden", news.singleOrNull()?.ticker, title, lines.joinToString("\n"))))
        Notifier.post(
            context, id = 2000, channel = Notifier.CH_GOLDEN, title = title, body = body,
            tab = "golden", ticker = news.singleOrNull()?.ticker, lines = if (news.size > 1) lines else emptyList(),
        )
    }

    private const val CHECKIN_KEY = "checkin"

    /** A real scan from today's session (not the 09:15–09:30 window, not after 14:45, some prices fetched). */
    fun checkInDue(scan: IntradayScan, nowMs: Long): Boolean =
        !scan.noTradeWindow && !scan.reviewOnly && scan.scanned - scan.failed > 0 &&
            Ist.isWeekday(scan.atMs) && Ist.dateStr(scan.atMs) == Ist.dateStr(nowMs)

    /** Title and body of the daily check-in: proof the scan ran, and what it found. */
    fun checkInText(scan: IntradayScan): Pair<String, String> {
        val n = scan.signals.size
        val strong = scan.signals.count { it.isStrong }
        val triggered = scan.signals.count { it.isTrigger }
        val detail = buildList {
            if (strong > 0) add("$strong strong")
            if (triggered > 0) add("$triggered triggered")
        }
        val found = if (n == 0) "no stock qualifies yet"
        else "$n signal${if (n == 1) "" else "s"}" + if (detail.isEmpty()) "" else " (${detail.joinToString(", ")})"
        val nifty = scan.niftyChange?.let { " · NIFTY ${Fmt.pct(it)}" } ?: ""
        val title = "✓ First scan done · ${Ist.hhmm(scan.atMs)}"
        val body = "${scan.scanned - scan.failed} stocks checked · $found$nifty. " +
            "Scanning every 5 minutes until 14:45 — you'll get a push when a stock qualifies."
        return title to body
    }

    /** Sessions or fewer to the projected cross that make a stock worth a notification. */
    const val NEARING_ALERT_SESSIONS = 5

    /**
     * Stocks that have just come within [NEARING_ALERT_SESSIONS] sessions of a
     * golden cross. Once per approach: keyed on the date the 50-day last fell
     * below the 200-day.
     */
    private fun onNearing(context: Context, scan: GoldenScan) {
        val store = Store.get(context)
        if (!store.settings.value.alertNearing) return
        val close = scan.results.filter { it.isNearing && (it.crossIn ?: 99) <= NEARING_ALERT_SESSIONS }
            .sortedWith(compareBy({ it.crossIn }, { -it.spreadPct }))
        if (close.isEmpty()) return
        fun key(r: com.akat47.goldensnitch.engine.GoldenResult) = "N:${r.ticker}:${r.lastCross?.date ?: "-"}"
        val fresh = store.claimForever(close.map { key(it) })
        val news = close.filter { key(it) in fresh }
        if (news.isEmpty()) return
        val lines = news.map { "${it.ticker} · ~${it.crossIn} sessions · gap ${Fmt.pct(it.spreadPct)}" }
        val title = if (news.size == 1) "⏳ Nearing a golden cross: ${news[0].ticker}" else "⏳ ${news.size} stocks nearing a golden cross"
        val body = if (news.size == 1) "${news[0].name}: about ${news[0].crossIn} sessions away if the price holds"
                   else news.take(4).joinToString(", ") { it.ticker } + if (news.size > 4) " +${news.size - 4} more" else ""
        store.addAlerts(listOf(AlertItem(scan.atMs, "nearing", news.singleOrNull()?.ticker, title, lines.joinToString("\n"))))
        Notifier.post(
            context, id = 2001, channel = Notifier.CH_GOLDEN, title = title, body = body,
            tab = "nearing", ticker = news.singleOrNull()?.ticker, lines = if (news.size > 1) lines else emptyList(),
        )
    }

    fun sendTest(context: Context) {
        val now = System.currentTimeMillis()
        val title = "🔔 GoldenSnitch alerts are on"
        val body = "You'll get STRONG signals and BUY/SELL triggers during market hours."
        Store.get(context).addAlerts(listOf(AlertItem(now, "test", null, title, body)))
        Notifier.post(context, 3000, Notifier.CH_INTRADAY, title, body, tab = "alerts")
    }

    private fun title(s: IntradaySignal, trigger: Boolean): String {
        val arrow = if (s.isBull) "▲" else "▼"
        return if (trigger) "⚡ ${s.tradeSignal} ${s.ticker} now · ${s.score}/100"
        else "🔥 ${s.ticker} $arrow strong momentum · ${s.score}/100"
    }

    private fun body(s: IntradaySignal, trigger: Boolean): String {
        val levels = "Entry ${Fmt.price(s.entry)} · SL ${Fmt.price(s.sl)} · T1 ${Fmt.price(s.t1)}"
        return if (trigger) "$levels · Vol ${Fmt.ratio(s.volRatio)}"
        else "${Fmt.price(s.ltp)} (${Fmt.pct(s.changePct)}) · Vol ${Fmt.ratio(s.volRatio)}" +
            (s.rs?.let { " · RS ${Fmt.pct(it)}" } ?: "") + "\n$levels"
    }
}
