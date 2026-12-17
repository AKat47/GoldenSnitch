package com.akat47.goldensnitch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.paper.PaperState
import com.akat47.goldensnitch.paper.PaperTrade
import com.akat47.goldensnitch.paper.PaperTrader

@Composable
fun PaperScreen(
    trades: List<PaperTrade>,
    now: Long,
    enabled: Boolean,
    risk: Int,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onOpenSettings: () -> Unit,
    contentPadding: PaddingValues,
    onOpen: (PaperTrade) -> Unit = {},
) {
    val gs = LocalGs.current
    val today = Ist.dateStr(now)
    val todays = trades.filter { it.date == today }
    val open = todays.filter { it.state == PaperState.OPEN }
    val pending = todays.filter { it.state == PaperState.PENDING }
    val doneToday = todays.filter { it.state == PaperState.CLOSED || it.state == PaperState.EXPIRED }
    val earlier = trades.filter { it.date != today }.groupBy { it.date }
    var confirmClear by remember { mutableStateOf(false) }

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
                "Paper trading",
                if (enabled) "Automatic paper orders for your intraday alerts · ${Fmt.inr(risk.toDouble())} risk a trade"
                else "Paper trading is off",
            )
        }
        if (!enabled) {
            item {
                GsCard(accent = gs.gold) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Paper trading is off", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Turn it on to place a simulated order for every intraday alert and see how the signals would have done.",
                            style = MaterialTheme.typography.bodyMedium, color = gs.muted,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = onOpenSettings) { Text("Open Settings") }
                    }
                }
            }
        }
        item { SummaryCard(todays, trades) }

        if (trades.isEmpty()) {
            item {
                EmptyState(
                    "📝", "No paper trades yet",
                    "When an intraday alert reaches your phone, a paper order is placed here automatically. " +
                        "STRONG signals wait at their entry price; BUY/SELL NOW alerts fill straight away.",
                )
            }
        }
        if (open.isNotEmpty()) {
            item {
                SectionTitle("Open · ${open.size}") {
                    TextButton(onClick = onRefresh, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Refresh") }
                }
            }
            items(open, key = { it.id }) { TradeCard(it) { onOpen(it) } }
        }
        if (pending.isNotEmpty()) {
            item { SectionTitle("Waiting for entry · ${pending.size}") }
            items(pending, key = { it.id }) { TradeCard(it) { onOpen(it) } }
        }
        if (doneToday.isNotEmpty()) {
            item { SectionTitle("Finished today · ${doneToday.size}") }
            items(doneToday, key = { it.id }) { TradeCard(it) { onOpen(it) } }
        }
        earlier.forEach { (date, list) ->
            val traded = list.filter { it.filled }
            val net = traded.sumOf { it.netPnl }
            item(key = "h:$date") {
                SectionTitle(
                    "${Ist.dayMonth(list.first().placedMs)} · ${traded.size} traded",
                ) {
                    Text(
                        if (traded.isEmpty()) "—" else PaperTrader.rupees(net),
                        style = MaterialTheme.typography.labelLarge.merge(Numbers),
                        color = pnlColor(net, traded.isEmpty()),
                    )
                }
            }
            items(list, key = { it.id }) { TradeCard(it) { onOpen(it) } }
        }
        if (trades.isNotEmpty()) {
            item {
                TextButton(
                    onClick = { if (confirmClear) { onClear(); confirmClear = false } else confirmClear = true },
                    modifier = Modifier.padding(top = 4.dp),
                ) { Text(if (confirmClear) "Tap again to clear all paper trades" else "Clear paper history") }
            }
        }
        item {
            Text(
                "Simulated with Yahoo's 5-minute candles; no real orders are sent. Fills ignore slippage beyond candle gaps, " +
                    "and charges are approximate (brokerage, STT, exchange, stamp duty, GST).",
                style = MaterialTheme.typography.bodySmall, color = gs.muted,
            )
        }
    }
}

@Composable
private fun pnlColor(x: Double, none: Boolean = false): Color {
    val gs = LocalGs.current
    return when {
        none -> gs.muted
        x >= 0.5 -> gs.up
        x <= -0.5 -> gs.down
        else -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
private fun SummaryCard(todays: List<PaperTrade>, all: List<PaperTrade>) {
    val gs = LocalGs.current
    val tradedToday = todays.filter { it.filled }
    val net = tradedToday.sumOf { it.netPnl }
    val closedAll = all.filter { it.state == PaperState.CLOSED }
    val allNet = closedAll.sumOf { it.netPnl }
    val wins = closedAll.count { it.netPnl > 0 }
    val avgR = closedAll.mapNotNull { it.rMultiple }.takeIf { it.isNotEmpty() }?.average()
    GsCard {
        Column(Modifier.padding(14.dp)) {
            Text("Today", style = MaterialTheme.typography.labelMedium, color = gs.muted)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    if (tradedToday.isEmpty()) "₹0" else PaperTrader.rupees(net),
                    style = MaterialTheme.typography.headlineMedium.merge(Numbers),
                    color = pnlColor(net, tradedToday.isEmpty()),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (tradedToday.any { it.state == PaperState.OPEN }) "incl. open, after ≈ charges" else "after ≈ charges",
                    style = MaterialTheme.typography.bodySmall, color = gs.muted,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            val wonToday = tradedToday.count { it.state == PaperState.CLOSED && it.netPnl > 0 }
            val lostToday = tradedToday.count { it.state == PaperState.CLOSED && it.netPnl <= 0 }
            Text(
                "${todays.size} orders · ${tradedToday.size} filled · $wonToday won · $lostToday lost · " +
                    "${todays.count { it.state == PaperState.OPEN }} open",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (closedAll.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "All time: ${PaperTrader.rupees(allNet)} over ${closedAll.size} trades · " +
                        "${(wins * 100.0 / closedAll.size).toInt()}% won" + (avgR?.let { " · avg ${Fmt.num(it, 2)}R" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = gs.muted,
                )
            }
        }
    }
}

@Composable
private fun TradeCard(t: PaperTrade, onClick: () -> Unit) {
    val gs = LocalGs.current
    val dir = if (t.bull) gs.up else gs.down
    val expired = t.state == PaperState.EXPIRED
    GsCard(onClick = onClick) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 11.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t.ticker, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Pill("${t.side} ${t.qty}", dir, if (t.bull) gs.upContainer else gs.downContainer)
                Spacer(Modifier.weight(1f))
                if (t.filled) {
                    Text(
                        PaperTrader.rupees(t.netPnl),
                        style = MaterialTheme.typography.titleMedium.merge(Numbers),
                        color = pnlColor(t.netPnl),
                    )
                    t.rMultiple?.let {
                        Spacer(Modifier.width(6.dp))
                        Text("${Fmt.num(it, 1)}R", style = MaterialTheme.typography.labelSmall, color = gs.muted)
                    }
                }
            }
            Text(statusLine(t), style = MaterialTheme.typography.bodySmall, color = gs.muted, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                InlineLevel(if (t.filled) "Fill" else "Entry", t.fillPrice ?: t.entry, if (expired) gs.muted else MaterialTheme.colorScheme.onSurface)
                InlineLevel("Stop", t.sl, if (expired) gs.muted else gs.down)
                InlineLevel("T2", t.t2, if (expired) gs.muted else gs.up)
            }
        }
    }
}

private fun statusLine(t: PaperTrade): String {
    val placed = "${if (t.market) "Market order" else "Stop order"} placed ${Ist.hhmm(t.placedMs)} · score ${t.score}"
    return when (t.state) {
        PaperState.PENDING -> "$placed · fills if price ${if (t.bull) "rises to" else "falls to"} ${Fmt.price(t.entry)} by 14:45"
        PaperState.EXPIRED -> "$placed · not filled by 14:45, cancelled"
        PaperState.OPEN -> buildString {
            append("Filled ${Ist.hhmm(t.fillMs ?: t.placedMs)}")
            if (t.t1Price != null) append(" · T1 booked ${t.firstLot} · stop now at entry")
            t.lastPrice?.let { append(" · last ${Fmt.price(it)}") }
            t.lastMs?.let { append(" (${Ist.hhmm(it)})") }
        }
        PaperState.CLOSED -> buildString {
            append("Filled ${Ist.hhmm(t.fillMs ?: t.placedMs)}")
            if (t.t1Price != null) append(" · T1 ${Ist.hhmm(t.t1Ms ?: 0)}")
            append(
                when (t.exitReason) {
                    "T2" -> " · T2 hit"
                    "STOP" -> " · stopped out"
                    "BREAKEVEN" -> " · rest out at entry"
                    else -> " · squared off"
                }
            )
            t.exitMs?.let { append(" ${Ist.hhmm(it)}") }
            t.exitPrice?.let { append(" @ ${Fmt.price(it)}") }
        }
    }
}
