package com.akat47.goldensnitch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.TextButton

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
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            ScreenHeader(
                title = "Intraday",
                subtitle = "Momentum on volume, VWAP, relative strength, opening range and EMA trend",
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
                SectionTitle(if (shown === scanToday) "Signals" else "Last session's signals") {
                    Text(
                        Fmt.asOf(shown.atMs),
                        style = MaterialTheme.typography.labelMedium, color = LocalGs.current.muted,
                    )
                }
                Spacer(Modifier.height(4.dp))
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
    Column(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted)
    }
}

/** Small filled circle used as a status light. */
@Composable
fun StatusDot(color: Color) {
    Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(color))
}

@Composable
private fun MarketStrip(market: Market, nifty: Double?, scan: IntradayScan?, now: Long, autoScan: Boolean, live: LiveStatus) {
    val gs = LocalGs.current
    val (label, color) = when (market) {
        Market.OPEN -> "Market open" to gs.up
        Market.ENTRIES_CLOSED -> "No new entries" to gs.gold
        Market.NO_TRADE -> "No-trade window" to gs.gold
        Market.PRE_OPEN -> "Pre-open" to gs.muted
        Market.CLOSED -> "Market closed" to gs.muted
        Market.WEEKEND -> "Weekend" to gs.muted
    }
    GsCard {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(color)
            Spacer(Modifier.width(7.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
            if (nifty != null) {
                Spacer(Modifier.width(14.dp))
                Text("NIFTY ", style = MaterialTheme.typography.labelLarge, color = gs.muted)
                ChangeText(nifty)
            }
            Spacer(Modifier.weight(1f))
            if (scan != null) {
                val scanToday = Ist.dateStr(scan.atMs) == Ist.dateStr(now)
                Text(
                    agoLabel(scan.atMs, now) + when {
                        scanToday && scan.isLive && live.state == LiveState.LIVE -> ", live"
                        live.active || (market == Market.OPEN && autoScan) -> ", auto"
                        else -> ""
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = gs.muted,
                )
            }
        }
    }
}

@Composable
private fun LiveCard(live: LiveStatus, onScan: () -> Unit) {
    val gs = LocalGs.current
    val color = when (live.state) {
        LiveState.LIVE -> gs.up
        LiveState.ERROR -> gs.down
        LiveState.RECONNECTING -> gs.gold
        else -> gs.info
    }
    GsCard {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color)
                Spacer(Modifier.width(7.dp))
                Text(
                    if (live.isYahoo) "Auto-scan " + (if (live.state == LiveState.LIVE) "on" else live.state.label.lowercase())
                    else "Angel One live · ${live.state.label.lowercase()}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (live.isYahoo && live.state == LiveState.LIVE) {
                    TextButton(onClick = onScan, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Scan now") }
                } else if (live.lastTickMs > 0) {
                    Text("price ${Ist.hhmm(live.lastTickMs)}", style = MaterialTheme.typography.labelMedium, color = gs.muted, modifier = Modifier.padding(end = 8.dp))
                }
            }
            Text(
                when (live.state) {
                    LiveState.LIVE -> (
                        if (live.isYahoo) "${live.stocks} stocks every 5 minutes, app open or not"
                        else "${live.stocks} stocks, scanned as each 5-minute candle closes"
                        ) + (if (live.lastScanMs > 0) ". Last ${Ist.hhmm(live.lastScanMs)}, ${live.signals} signals." else ". First scan 09:35.") +
                        (if (live.isYahoo && live.message.isNotBlank() && !live.message.endsWith("every 5 minutes")) "\n${live.message}" else "")
                    else -> live.message.ifBlank { live.state.label }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (live.state == LiveState.ERROR) gs.down else gs.muted,
                modifier = Modifier.padding(start = 14.dp, end = 8.dp),
            )
        }
    }
}

@Composable
private fun UniverseCard(universe: UniverseCache?, onBuild: () -> Unit, onScan: () -> Unit, market: Market) {
    val gs = LocalGs.current
    GsCard {
        if (universe == null) {
            Column(Modifier.padding(14.dp)) {
                Text("Today's universe", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(
                    "NSE stocks above ₹100 with ₹20 Cr+ daily turnover and a 1.5–8% daily range. Auto-scan builds it before the open; it takes a couple of minutes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = gs.muted,
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = if (market == Market.OPEN) onScan else onBuild, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                    Text(if (market == Market.OPEN) "Build universe and scan" else "Build universe", style = MaterialTheme.typography.labelLarge)
                }
            }
        } else {
            Row(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${universe.stocks.size} stocks in play", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Built ${Ist.hhmm(universe.builtAtMs)} from ${Fmt.num(universe.checked.toDouble(), 0)} NSE stocks",
                        style = MaterialTheme.typography.bodySmall,
                        color = gs.muted,
                    )
                }
                TextButton(onClick = onBuild, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Rebuild") }
                Button(onClick = onScan, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(36.dp)) {
                    Text("Scan", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * One signal, compact: score tile, name and price, then the plan's levels and
 * its state. Everything else is in the detail sheet.
 */
@Composable
fun SignalCard(s: IntradaySignal, status: PlanStatus = PlanStatus.ACTIVE, asOfMs: Long? = null, onClick: () -> Unit) {
    val gs = LocalGs.current
    val dirColor = if (s.isBull) gs.up else gs.down
    val expired = status == PlanStatus.EXPIRED
    GsCard(onClick = onClick, accent = if (s.isTrigger && status == PlanStatus.ACTIVE) dirColor else null) {
        Column(Modifier.padding(start = 12.dp, end = 14.dp, top = 12.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ScoreTile(s.score, s.isStrong)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.ticker, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(4.dp))
                        Text(if (s.isBull) "▲" else "▼", color = dirColor, style = MaterialTheme.typography.labelMedium)
                    }
                    Text(s.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.price(s.ltp), style = MaterialTheme.typography.titleMedium.merge(Numbers))
                    // Change vs yesterday's close, like every broker app shows it.
                    ChangeText(s.dayChangePct ?: s.changePct, MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(10.dp))
            // The plan, on a quiet inset strip. An expired plan's levels are greyed.
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                InlineLevel("Entry", s.entry, if (expired) gs.muted else MaterialTheme.colorScheme.onSurface)
                InlineLevel("Stop", s.sl, if (expired) gs.muted else gs.down)
                InlineLevel("T1", s.t1, if (expired) gs.muted else gs.up)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlanTag(s, status)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Vol ${Fmt.ratio(s.volRatio)}" + if (s.orbStatus != "inside") ", range ${if (s.orbStatus == "breakout") "break" else "breakdown"}" else "",
                    style = MaterialTheme.typography.labelMedium, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (asOfMs != null) {
                    Text(Fmt.asOf(asOfMs).removePrefix("as of "), style = MaterialTheme.typography.labelSmall, color = gs.muted, maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun RowScope.InlineLevel(label: String, value: Double, color: Color, suffix: String = "") {
    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = LocalGs.current.muted)
        Spacer(Modifier.width(5.dp))
        Text(Fmt.num(value) + suffix, style = MaterialTheme.typography.labelMedium.merge(Numbers), fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/** The plan's state: BUY/SELL now, waiting, detected — or why it no longer applies. */
@Composable
fun PlanTag(s: IntradaySignal, status: PlanStatus) {
    val gs = LocalGs.current
    val quiet = MaterialTheme.colorScheme.surfaceVariant
    when (status) {
        PlanStatus.REVIEW_ONLY -> return Pill("After 14:45", gs.muted, quiet)
        PlanStatus.EXPIRED -> return Pill("Expired at close", gs.muted, quiet)
        PlanStatus.CLOSED -> return Pill("Triggered, day closed", gs.muted, quiet)
        PlanStatus.ACTIVE -> Unit
    }
    when (s.entryState) {
        "TRIGGER" -> Pill("${(s.tradeSignal ?: if (s.isBull) "BUY" else "SELL")} now", gs.card, if (s.isBull) gs.up else gs.down)
        "WAITING_ENTRY" -> Pill("Waiting for entry", gs.gold, gs.goldContainer)
        else -> Pill("Detected", gs.muted, quiet)
    }
}

/** Shown once the scan's session has closed (15:30), e.g. the next morning. */
@Composable
private fun SessionClosedBanner(day: String) {
    val gs = LocalGs.current
    GsCard {
        Column(Modifier.padding(14.dp)) {
            Text("Session closed, $day", style = MaterialTheme.typography.titleSmall)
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
        Column(Modifier.padding(14.dp)) {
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
