package com.akat47.goldensnitch.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.JobState
import com.akat47.goldensnitch.Market
import com.akat47.goldensnitch.data.IntradayScan
import com.akat47.goldensnitch.data.PlanStatus
import com.akat47.goldensnitch.data.UniverseCache
import com.akat47.goldensnitch.engine.IntradaySignal
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.live.LiveState
import com.akat47.goldensnitch.live.LiveStatus
import com.akat47.goldensnitch.marketNow

private enum class SigFilter(val label: String) { ALL("All"), TRIGGER("Triggers"), STRONG("Strong"), WATCH("Watch") }

@Composable
fun IntradayScreen(
    universe: UniverseCache?,
    scan: IntradayScan?,
    job: JobState?,
    now: Long,
    autoScan: Boolean,
    onBuildUniverse: () -> Unit,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (IntradaySignal) -> Unit,
    contentPadding: PaddingValues,
    live: LiveStatus = LiveStatus(),
) {
    val market = marketNow(now)
    val today = Ist.dateStr(now)
    val universeToday = universe?.takeIf { it.date == today }
    val scanToday = scan?.takeIf { Ist.dateStr(it.atMs) == today }
    val shown = scanToday ?: scan
    var filter by rememberSaveable { mutableStateOf(SigFilter.ALL) }

    val signals = shown?.signals.orEmpty()
    val filtered = when (filter) {
        SigFilter.ALL -> signals
        SigFilter.TRIGGER -> signals.filter { it.isTrigger }
        SigFilter.STRONG -> signals.filter { it.isStrong }
        SigFilter.WATCH -> signals.filter { !it.isStrong }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ScreenHeader(
                title = "Intraday momentum",
                subtitle = "Volume → VWAP → Relative strength → ORB → EMA",
            )
        }
        item { MarketStrip(market, shown?.niftyChange, shown, now, autoScan, live) }

        if (live.state != LiveState.OFF && (live.active || Ist.dateStr(maxOf(live.lastScanMs, live.lastTickMs)) == today || live.state == LiveState.ERROR)) {
            item { LiveCard(live, onScan) }
        }

        if (job != null) {
            item { JobCard(job, if (job.label.startsWith("Building")) "qualified" else "signals", onCancel) }
        } else if (!live.active) {
            item {
                UniverseCard(
                    universe = universeToday,
                    onBuild = onBuildUniverse,
                    onScan = onScan,
                    market = market,
                )
            }
        }

        if (shown == null) {
            if (job == null) item {
                EmptyState(
                    "🎯", "No scan yet",
                    "Tap Scan, or leave Auto-scan on: from 09:30 it scans every 5 minutes on its own, even with the app closed, and results stay here.",
                )
            }
            return@LazyColumn
        }

        if (shown.noTradeWindow && shown === scanToday) {
            item {
                EmptyState("⏳", "No-trade window", "09:15–09:30 is the opening volatility trap. Signals start at 09:30.")
            }
            return@LazyColumn
        }

        item {
            Column {
                SectionTitle(
                    if (shown === scanToday) "Signals · ${Ist.hhmm(shown.atMs)}"
                    else "Last session's signals · ${Ist.dayMonth(shown.atMs)} ${Ist.hhmm(shown.atMs)}",
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    FilterRow {
                        SigFilter.entries.forEach { f ->
                            val count = when (f) {
                                SigFilter.ALL -> signals.size
                                SigFilter.TRIGGER -> signals.count { it.isTrigger }
                                SigFilter.STRONG -> signals.count { it.isStrong }
                                SigFilter.WATCH -> signals.count { !it.isStrong }
                            }
                            GsFilterChip(filter == f, "${f.label} $count") { filter = f }
                        }
                    }
                }
            }
        }

        if (shown.sessionClosed(now)) {
            item { SessionClosedBanner(Ist.dayMonth(shown.atMs)) }
        } else if (shown.reviewOnly && shown === scanToday) {
            item { CutoffBanner(Ist.hhmm(shown.atMs)) }
        }

        if (filtered.isEmpty()) {
            item {
                EmptyState(
                    "🔍", "Nothing here",
                    if (signals.isEmpty()) "No stock scored 70+ in the last scan (${shown.scanned} checked)."
                    else "No signals match this filter.",
                )
            }
        } else {
            items(filtered, key = { it.ticker }) { s -> SignalCard(s, shown.planStatus(s, now), shown.atMs) { onOpen(s) } }
        }
    }
}

@Composable
fun ScreenHeader(title: String, subtitle: String) {
    Column(Modifier.padding(top = 8.dp, bottom = 2.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted)
    }
}

@Composable
private fun MarketStrip(market: Market, nifty: Double?, scan: IntradayScan?, now: Long, autoScan: Boolean, live: LiveStatus) {
    val gs = LocalGs.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val scanToday = scan != null && Ist.dateStr(scan.atMs) == Ist.dateStr(now)
        if (scanToday && scan!!.isLive && live.state == LiveState.LIVE) {
            Pill("● LIVE", MaterialTheme.colorScheme.surface, gs.up)
        } else if (scanToday && !scan!!.isLive) {
            Pill("Delayed", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
        }
        when (market) {
            Market.OPEN -> Pill("● Market open", gs.up, gs.upContainer)
            Market.ENTRIES_CLOSED -> Pill("Entries closed", gs.gold, gs.goldContainer)
            Market.NO_TRADE -> Pill("● No-trade window", gs.gold, gs.goldContainer)
            Market.PRE_OPEN -> Pill("Pre-open", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
            Market.CLOSED -> Pill("Market closed", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
            Market.WEEKEND -> Pill("Weekend", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
        }
        if (nifty != null) {
            Pill(
                "NIFTY ${Fmt.pct(nifty)}",
                if (nifty >= 0) gs.up else gs.down,
                if (nifty >= 0) gs.upContainer else gs.downContainer,
            )
        }
        Spacer(Modifier.weight(1f))
        if (scan != null) {
            Text(
                agoLabel(scan.atMs, now) + when {
                    live.active -> if (live.isYahoo) " · auto" else " · live"
                    market == Market.OPEN && autoScan -> " · auto"
                    else -> ""
                },
                style = MaterialTheme.typography.labelMedium,
                color = gs.muted,
            )
        }
    }
}

@Composable
private fun LiveCard(live: LiveStatus, onScan: () -> Unit) {
    val gs = LocalGs.current
    val (color, container) = when (live.state) {
        LiveState.LIVE -> gs.up to gs.upContainer
        LiveState.ERROR -> gs.down to gs.downContainer
        LiveState.RECONNECTING -> gs.gold to gs.goldContainer
        else -> gs.info to gs.infoContainer
    }
    GsCard {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(if (live.isYahoo) "Auto-scan · " + (if (live.state == LiveState.LIVE) "On" else live.state.label) else "Angel One · ${live.state.label}", color, container)
                Spacer(Modifier.weight(1f))
                if (live.lastTickMs > 0 && !live.isYahoo) {
                    Text("price ${Ist.hhmm(live.lastTickMs)}", style = MaterialTheme.typography.labelMedium, color = gs.muted)
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                when (live.state) {
                    LiveState.LIVE -> (
                        if (live.isYahoo) "Scanning ${live.stocks} stocks every 5 minutes, even with the app closed"
                        else "Streaming ${live.stocks} stocks. The scan runs as each 5-minute candle closes"
                        ) + (if (live.lastScanMs > 0) " — last at ${Ist.hhmm(live.lastScanMs)}, ${live.signals} signals." else ", from 09:35.") +
                        (if (live.isYahoo && live.message.isNotBlank() && !live.message.endsWith("every 5 minutes")) "\n${live.message}" else "")
                    else -> live.message.ifBlank { live.state.label }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (live.state == LiveState.ERROR) gs.down else MaterialTheme.colorScheme.onSurface,
            )
            if (live.isYahoo && live.state == LiveState.LIVE) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onScan) { Text("Scan now") }
            }
        }
    }
}

@Composable
private fun UniverseCard(universe: UniverseCache?, onBuild: () -> Unit, onScan: () -> Unit, market: Market) {
    val gs = LocalGs.current
    GsCard {
        Column(Modifier.padding(16.dp)) {
            if (universe == null) {
                Text("Today's universe", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Filters all NSE stocks to the tradeable ones: price above ₹100, 20-day turnover above ₹20 Cr, daily ATR 1.5–8%. Takes a couple of minutes, once a day — Auto-scan builds it for you before the open.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = gs.muted,
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = if (market == Market.OPEN) onScan else onBuild, modifier = Modifier.fillMaxWidth()) {
                    Text(if (market == Market.OPEN) "Build universe & scan" else "Build universe")
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${universe.stocks.size} stocks in today's universe", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Built ${Ist.hhmm(universe.builtAtMs)} from ${Fmt.num(universe.checked.toDouble(), 0)} NSE stocks",
                            style = MaterialTheme.typography.bodySmall,
                            color = gs.muted,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onScan, modifier = Modifier.weight(1f)) { Text("Scan now") }
                    OutlinedButton(onClick = onBuild) { Text("Rebuild") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SignalCard(s: IntradaySignal, status: PlanStatus = PlanStatus.ACTIVE, asOfMs: Long? = null, onClick: () -> Unit) {
    val gs = LocalGs.current
    val dirColor = if (s.isBull) gs.up else gs.down
    val expired = status == PlanStatus.EXPIRED
    GsCard(onClick = onClick, accent = if (s.isTrigger && status == PlanStatus.ACTIVE) dirColor.copy(alpha = 0.55f) else null) {
        Column(Modifier.padding(16.dp)) {
            // Row 1: ticker, direction, score
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.ticker, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                        Spacer(Modifier.width(8.dp))
                        Pill(if (s.isBull) "▲ BULL" else "▼ BEAR", dirColor, if (s.isBull) gs.upContainer else gs.downContainer)
                    }
                    Text(
                        s.name, style = MaterialTheme.typography.bodySmall, color = gs.muted,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ScoreRing(s.score, if (s.isStrong) gs.gold else gs.info)
                    Text(
                        s.signalType, style = MaterialTheme.typography.labelSmall,
                        color = if (s.isStrong) gs.gold else gs.info,
                    )
                    if (asOfMs != null) {
                        Text(Fmt.asOf(asOfMs), style = MaterialTheme.typography.labelSmall, color = gs.muted, maxLines = 1)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            // Row 2: price + change + entry state
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(Fmt.price(s.ltp), style = MaterialTheme.typography.titleLarge.merge(Numbers))
                Spacer(Modifier.width(8.dp))
                // Change vs yesterday's close, like every broker app shows it.
                val change = s.dayChangePct ?: s.changePct
                Text(
                    Fmt.pct(change), style = MaterialTheme.typography.titleSmall.merge(Numbers),
                    color = if (change >= 0) gs.up else gs.down,
                )
                Spacer(Modifier.weight(1f))
                StateBadge(s, status)
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))
            // Row 3: trade levels
            Row {
                // An expired plan's levels are greyed: they no longer mean anything.
                LevelCell("Entry", Fmt.price(s.entry), if (expired) gs.muted else MaterialTheme.colorScheme.onSurface)
                LevelCell("Stop", Fmt.price(s.sl), if (expired) gs.muted else gs.down)
                LevelCell("T1", Fmt.price(s.t1), if (expired) gs.muted else gs.up)
            }

            Spacer(Modifier.height(12.dp))
            // Row 4: why
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MetricChip("Vol", Fmt.ratio(s.volRatio) + if (s.volExceptional) " 🔥" else "")
                s.rs?.let { MetricChip("RS", Fmt.pct(it, 1), if (it >= 0) gs.up else gs.down) }
                s.rsi?.let { MetricChip("RSI", Fmt.num(it, 0)) }
                if (s.orbStatus != "inside") MetricChip("ORB", if (s.orbStatus == "breakout") "Breakout" else "Breakdown")
            }
        }
    }
}

@Composable
private fun StateBadge(s: IntradaySignal, status: PlanStatus) {
    val gs = LocalGs.current
    when (status) {
        PlanStatus.ACTIVE -> Unit
        PlanStatus.REVIEW_ONLY -> return Pill("After 14:45 · no entry", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
        PlanStatus.EXPIRED -> return Pill("Expired at close", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
        PlanStatus.CLOSED -> return Pill("Triggered · day closed", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
    }
    when (s.entryState) {
        "TRIGGER" -> Pill(
            "⚡ ${s.tradeSignal ?: "TRIGGER"} NOW",
            MaterialTheme.colorScheme.surface,
            if (s.isBull) gs.up else gs.down,
        )
        "WAITING_ENTRY" -> Pill("⏳ Pullback", gs.gold, gs.goldContainer)
        else -> Pill("◎ Detected", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
    }
}

/** Shown once the scan's session has closed (15:30), e.g. the next morning. */
@Composable
private fun SessionClosedBanner(day: String) {
    val gs = LocalGs.current
    GsCard {
        Column(Modifier.padding(16.dp)) {
            Text("Session closed · $day", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Plans that hadn't triggered by 15:30 have expired, and triggered trades were squared off at the close. " +
                    "Fresh signals start at 09:35 on the next trading day.",
                style = MaterialTheme.typography.bodySmall, color = gs.muted,
            )
        }
    }
}

/** Shown on scans after the 14:45 cut-off. */
@Composable
private fun CutoffBanner(scanTime: String) {
    val gs = LocalGs.current
    GsCard(accent = gs.gold) {
        Column(Modifier.padding(16.dp)) {
            Text("No new entries after 14:45", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "This scan ran at $scanTime. Brokers square off intraday positions from about 15:15, " +
                    "so there's no time left for a new trade. These signals are for review only and send no alerts.",
                style = MaterialTheme.typography.bodySmall, color = gs.muted,
            )
        }
    }
}
