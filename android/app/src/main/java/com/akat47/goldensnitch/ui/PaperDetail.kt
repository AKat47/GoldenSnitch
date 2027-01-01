package com.akat47.goldensnitch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.data.PriceHistory
import com.akat47.goldensnitch.engine.Intraday
import com.akat47.goldensnitch.engine.Ist
import com.akat47.goldensnitch.paper.PaperSim
import com.akat47.goldensnitch.paper.PaperState
import com.akat47.goldensnitch.paper.PaperTrade
import com.akat47.goldensnitch.paper.PaperTrader
import com.akat47.goldensnitch.paper.Quote
import kotlinx.coroutines.delay
import kotlin.math.abs

/** How often the open sheet refreshes the price in market hours. */
private const val QUOTE_EVERY_MS = 15_000L

/**
 * A paper trade up close: quantity, the price it got in at, where the stock is
 * now and the live P&L, refreshed every 15 seconds while the sheet is open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaperDetailSheet(
    trade: PaperTrade,
    loadQuote: suspend (String) -> Quote?,
    loadHistory: suspend (String) -> PriceHistory?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var quote by remember(trade.id) { mutableStateOf<Quote?>(null) }
    var history by remember(trade.id) { mutableStateOf<PriceHistory?>(null) }
    var loading by remember(trade.id) { mutableStateOf(true) }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(trade.id) {
        history = if (trade.date == Ist.dateStr(System.currentTimeMillis())) loadHistory(trade.ticker) else null
        loading = false
    }
    LaunchedEffect(trade.id) {
        while (true) {
            loadQuote(trade.ticker)?.let { quote = it }
            clock = System.currentTimeMillis()
            if (!marketHours(clock)) break
            delay(QUOTE_EVERY_MS)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = LocalGs.current.card) {
        PaperDetailContent(
            trade, quote, history, loading, clock,
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding(),
        )
    }
}

private fun marketHours(ms: Long) =
    Ist.isWeekday(ms) && Ist.minsOf(ms) in Intraday.MARKET_OPEN until Intraday.MARKET_CLOSE

/** Sheet body — stateless so it can be screenshot-tested. */
@Composable
fun PaperDetailContent(
    trade: PaperTrade,
    quote: Quote?,
    history: PriceHistory?,
    loading: Boolean,
    nowMs: Long,
    modifier: Modifier = Modifier,
) {
    val gs = LocalGs.current
    // An open position is marked to the newest price we have.
    val t = if (trade.state == PaperState.OPEN && quote != null && quote.atMs >= (trade.lastMs ?: 0L)) {
        trade.copy(lastPrice = quote.price, lastMs = quote.atMs)
    } else trade
    val price = quote?.price ?: t.lastPrice
    val priceMs = quote?.atMs ?: t.lastMs
    val dir = if (t.bull) gs.up else gs.down
    val ink = MaterialTheme.colorScheme.onSurface

    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        // ── Header ──
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.ticker, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            Pill("${t.side} ${t.qty}", dir, if (t.bull) gs.upContainer else gs.downContainer)
            Spacer(Modifier.weight(1f))
            Pill(stateLabel(t), if (t.state == PaperState.OPEN) gs.up else gs.muted, if (t.state == PaperState.OPEN) gs.upContainer else MaterialTheme.colorScheme.surfaceVariant)
        }
        Text(t.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))

        // ── P&L hero ──
        when {
            t.filled -> {
                Text(
                    if (t.state == PaperState.OPEN) "Profit / loss now" else "Result",
                    style = MaterialTheme.typography.labelMedium, color = gs.muted,
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        PaperTrader.rupees(t.netPnl),
                        style = MaterialTheme.typography.displaySmall,
                        color = pnlTone(t.netPnl),
                    )
                    t.rMultiple?.let {
                        Spacer(Modifier.width(10.dp))
                        Text("${if (it >= 0) "+" else ""}${Fmt.num(it, 2)}R", style = MaterialTheme.typography.titleMedium, color = gs.muted, modifier = Modifier.padding(bottom = 4.dp))
                    }
                }
                Text(
                    "${PaperTrader.rupees(t.grossPnl)} on the price, less ≈ ${Fmt.inr(t.charges)} charges",
                    style = MaterialTheme.typography.bodySmall, color = gs.muted,
                )
            }
            t.state == PaperState.PENDING -> {
                Text("Waiting to fill", style = MaterialTheme.typography.labelMedium, color = gs.muted)
                Text(Fmt.price(t.entry), style = MaterialTheme.typography.displaySmall)
                val gap = price?.let { (t.entry - it) / it * 100 }
                Text(
                    "${if (t.bull) "Buys" else "Sells"} ${t.qty} shares if the price ${if (t.bull) "rises" else "falls"} to this by 14:45" +
                        (gap?.let { ", ${Fmt.num(abs(it), 2)}% away" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = gs.muted,
                )
            }
            else -> {
                Text("Not filled", style = MaterialTheme.typography.labelMedium, color = gs.muted)
                Text(if (t.exitReason == "EXPIRED") "Cancelled at 14:45" else "Not traded", style = MaterialTheme.typography.titleLarge)
                Text(
                    when (t.exitReason) {
                        "SKIPPED" -> "By the first price after the alert, it had already passed the stop or T2, so the trade was skipped."
                        "MAX_OPEN" -> "The most trades you allow at once were already open. You can change the limit in Settings."
                        "MAX_EXPOSURE" -> "Your other open trades had used most of the capital limit, and less than half of this trade would have fit. You can change the limit in Settings."
                        else -> "The price never reached ${Fmt.price(t.entry)}, so no shares were bought and nothing was lost."
                    },
                    style = MaterialTheme.typography.bodySmall, color = gs.muted,
                )
            }
        }

        // ── Price now ──
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Price now", style = MaterialTheme.typography.labelMedium, color = gs.muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(price?.let { Fmt.price(it) } ?: "—", style = MaterialTheme.typography.titleLarge.merge(Numbers))
                    val ref = t.fillPrice
                    if (price != null && ref != null) {
                        Spacer(Modifier.width(8.dp))
                        ChangeText((price - ref) / ref * 100, MaterialTheme.typography.labelLarge)
                        Text(if (t.state == PaperState.OPEN) " from your price" else " vs your price", style = MaterialTheme.typography.labelMedium, color = gs.muted)
                    }
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val fresh = quote != null && marketHours(nowMs) && nowMs - quote.atMs < 5 * 60_000L
                    if (fresh) {
                        StatusDot(if (quote!!.live) gs.up else gs.gold)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        when {
                            quote?.live == true -> "Angel One live"
                            quote != null -> "Yahoo, 1-min"
                            priceMs != null -> "5-min candle"
                            else -> ""
                        },
                        style = MaterialTheme.typography.labelSmall, color = gs.muted,
                    )
                }
                if (priceMs != null) {
                    Text(Ist.hhmm(priceMs), style = MaterialTheme.typography.labelMedium.merge(Numbers), color = gs.muted)
                } else if (loading) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                }
            }
        }

        // ── Position ──
        Spacer(Modifier.height(16.dp))
        Text("Position", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        val fill = t.fillPrice
        InfoRow(
            "Quantity",
            "${t.qty} shares" + if (t.state == PaperState.OPEN && t.t1Price != null) ", ${t.openQty} still open" else "",
        )
        if (fill != null) {
            InfoRow(if (t.bull) "Bought at" else "Sold short at", "${Fmt.price(fill)} at ${Ist.hhmm(t.fillMs ?: t.placedMs)}")
            InfoRow("Invested", Fmt.inr(t.qty * fill))
            if (t.state == PaperState.OPEN && price != null) {
                InfoRow("Worth now", "${t.openQty} × ${Fmt.price(price)} = ${Fmt.inr(t.openQty * price)}")
            }
        } else {
            InfoRow(if (t.bull) "Buy order" else "Sell order", "${Fmt.price(t.entry)}, placed ${Ist.hhmm(t.placedMs)}")
            InfoRow("Will invest", "${Fmt.inr(t.qty * t.entry)} if filled")
        }
        t.t1Price?.let { p ->
            val booked = t.firstLot * (if (t.bull) p - (fill ?: p) else (fill ?: p) - p)
            InfoRow("Booked at T1", "${t.firstLot} × ${Fmt.price(p)}", PaperTrader.rupees(booked), pnlTone(booked))
        }
        if (t.state == PaperState.CLOSED && t.exitPrice != null) {
            InfoRow(
                "Closed",
                "${t.openQtyAtExit()} × ${Fmt.price(t.exitPrice)} at ${Ist.hhmm(t.exitMs ?: 0)}",
                exitReason(t.exitReason), gs.muted,
            )
        }
        InfoRow("Risk planned", "${Fmt.inr(t.plannedRisk)} to the stop at ${Fmt.price(t.sl)}")

        // ── Plan ──
        Spacer(Modifier.height(16.dp))
        Text("Plan", style = MaterialTheme.typography.titleMedium)
        PlanLadder(
            sl = if (t.t1Price != null && t.state == PaperState.OPEN) (fill ?: t.sl) else t.sl,
            entry = fill ?: t.entry, t1 = t.t1, t2 = t.t2, now = price,
            dim = t.state == PaperState.EXPIRED,
            entryLabel = when {
                fill == null -> "Entry"
                t.t1Price != null && t.state == PaperState.OPEN -> "Fill = stop"
                else -> "Fill"
            },
        )
        if (t.t1Price != null && t.state == PaperState.OPEN) {
            Text("After T1 the stop moved up to your price, so the rest can't lose.", style = MaterialTheme.typography.bodySmall, color = gs.muted)
        }

        // ── Chart (today only) ──
        if (history != null) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(14.dp))
            Text("Today", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            LineChart(
                lines = listOf(
                    ChartLine("Price", history.closes, dir, 2f),
                    ChartLine("VWAP", history.overlays["VWAP"] ?: emptyList(), gs.info, 1.3f),
                ),
                levels = listOfNotNull(
                    ChartLevel(if (fill != null) "Fill" else "Entry", fill ?: t.entry, ink),
                    ChartLevel("SL", t.sl, gs.down),
                    ChartLevel("T2", t.t2, gs.up),
                ),
                startLabel = history.firstLabel,
                endLabel = history.lastLabel,
                height = 180.dp,
            )
        } else if (loading) {
            Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            }
        }

        // ── Timeline ──
        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(14.dp))
        Text("What happened", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        timeline(t).forEach { (ms, text) -> TimelineRow(Ist.hhmm(ms), text) }

        Spacer(Modifier.height(14.dp))
        Text(
            "A simulated trade: no order was sent to Angel One. Fills and exits follow 5-minute candles; charges are approximate.",
            style = MaterialTheme.typography.bodySmall, color = gs.muted,
        )
    }
}

/** Shares that were still open when the trade closed. */
private fun PaperTrade.openQtyAtExit() = if (t1Price != null) secondLot else qty

private fun stateLabel(t: PaperTrade) = when (t.state) {
    PaperState.OPEN -> "Open"
    PaperState.PENDING -> "Waiting"
    PaperState.EXPIRED -> "Cancelled"
    PaperState.CLOSED -> "Closed"
}

private fun exitReason(r: String?) = when (r) {
    "T2" -> "Target 2"
    "STOP" -> "Stop loss"
    "BREAKEVEN" -> "At your price"
    "SQUARE_OFF" -> "15:15 square-off"
    else -> ""
}

private fun timeline(t: PaperTrade): List<Pair<Long, String>> = buildList {
    add(
        t.placedMs to if (t.market) "${t.side} now alert, score ${t.score}: market order for ${t.qty}"
        else "STRONG alert, score ${t.score}: stop order for ${t.qty} at ${Fmt.price(t.entry)}"
    )
    val fill = t.fillPrice
    if (fill != null) add((t.fillMs ?: t.placedMs) to "Filled ${t.qty} at ${Fmt.price(fill)}")
    t.t1Price?.let { add((t.t1Ms ?: t.placedMs) to "T1 hit: booked ${t.firstLot} at ${Fmt.price(it)}, stop moved to ${Fmt.price(fill ?: t.entry)}") }
    when (t.state) {
        PaperState.CLOSED -> add(
            (t.exitMs ?: t.placedMs) to "Closed ${t.openQtyAtExit()} at ${Fmt.price(t.exitPrice ?: 0.0)}, ${exitReason(t.exitReason).lowercase()}. Net ${PaperTrader.rupees(t.netPnl)}"
        )
        PaperState.EXPIRED -> add((t.exitMs ?: Ist.atMins(t.placedMs, PaperSim.FILL_CUTOFF)) to PaperTrader.cancelReason(t).replaceFirstChar { it.uppercase() })
        PaperState.OPEN -> add(Ist.atMins(t.placedMs, PaperSim.SQUARE_OFF) to "Squares off at 15:15 unless the stop or T2 comes first")
        PaperState.PENDING -> add(Ist.atMins(t.placedMs, PaperSim.FILL_CUTOFF) to "Cancelled at 14:45 if not filled")
    }
}

@Composable
private fun pnlTone(x: Double): Color {
    val gs = LocalGs.current
    return when {
        x >= 0.5 -> gs.up
        x <= -0.5 -> gs.down
        else -> MaterialTheme.colorScheme.onSurface
    }
}

@Composable
private fun InfoRow(label: String, value: String, trailing: String? = null, trailingColor: Color = Color.Unspecified) {
    val gs = LocalGs.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = gs.muted, modifier = Modifier.width(116.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium.merge(Numbers), modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(
                trailing, style = MaterialTheme.typography.bodyMedium.merge(Numbers), fontWeight = FontWeight.SemiBold,
                color = trailingColor, textAlign = TextAlign.End, modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun TimelineRow(time: String, text: String) {
    val gs = LocalGs.current
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Text(time, style = MaterialTheme.typography.labelMedium.merge(Numbers), color = gs.muted, modifier = Modifier.width(48.dp).padding(top = 2.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
