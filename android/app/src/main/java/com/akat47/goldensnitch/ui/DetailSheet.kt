package com.akat47.goldensnitch.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.data.PriceHistory
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.data.PlanStatus
import com.akat47.goldensnitch.engine.IntradaySignal

sealed interface Detail {
    val ticker: String
    /** [asOfMs] is when the scan that scored it ran; [status] says whether its plan still stands. */
    data class Signal(
        val s: IntradaySignal,
        val status: PlanStatus = PlanStatus.ACTIVE,
        val asOfMs: Long? = null,
    ) : Detail { override val ticker get() = s.ticker }
    data class Cross(val r: GoldenResult) : Detail { override val ticker get() = r.ticker }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailSheet(
    detail: Detail,
    loadHistory: suspend (String, Boolean) -> PriceHistory?,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var history by remember(detail.ticker) { mutableStateOf<PriceHistory?>(null) }
    var loading by remember(detail.ticker) { mutableStateOf(true) }
    LaunchedEffect(detail.ticker) {
        loading = true
        history = loadHistory(detail.ticker, detail is Detail.Signal)
        loading = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = MaterialTheme.colorScheme.surface) {
        DetailContent(detail, history, loading, Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding())
    }
}

/** Sheet body — stateless so it can be screenshot-tested. */
@Composable
fun DetailContent(detail: Detail, history: PriceHistory?, loading: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
    ) {
        when (detail) {
            is Detail.Signal -> SignalHeader(detail.s, detail.asOfMs)
            is Detail.Cross -> CrossHeader(detail.r)
        }
        Spacer(Modifier.height(16.dp))

        Box(Modifier.fillMaxWidth().height(270.dp), contentAlignment = Alignment.Center) {
            when {
                loading -> CircularProgressIndicator()
                history == null -> Text("Chart unavailable right now", color = LocalGs.current.muted)
                else -> HistoryChart(detail, history)
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(12.dp))
        when (detail) {
            is Detail.Signal -> SignalStats(detail.s, detail.status)
            is Detail.Cross -> CrossStats(detail.r)
        }

        Spacer(Modifier.height(18.dp))
        val context = LocalContext.current
        OutlinedButton(
            onClick = {
                val url = "https://www.tradingview.com/chart/?symbol=NSE:${detail.ticker}"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Open in TradingView") }
        Spacer(Modifier.height(8.dp))
        Text(
            "Prices from Yahoo Finance, which can lag NSE by up to 15 minutes. Not investment advice.",
            style = MaterialTheme.typography.bodySmall,
            color = LocalGs.current.muted,
        )
    }
}

@Composable
private fun HistoryChart(detail: Detail, h: PriceHistory) {
    val gs = LocalGs.current
    val primary = MaterialTheme.colorScheme.onSurface
    when (detail) {
        is Detail.Signal -> {
            val s = detail.s
            LineChart(
                lines = listOf(
                    ChartLine("Price", h.closes, primary, 2f),
                    ChartLine("VWAP", h.overlays["VWAP"] ?: emptyList(), gs.info, 1.4f),
                    ChartLine("EMA 9", h.overlays["EMA 9"] ?: emptyList(), gs.gold, 1.4f, dashed = true),
                ),
                levels = listOf(
                    ChartLevel("Entry", s.entry, gs.info),
                    ChartLevel("SL", s.sl, gs.down),
                    ChartLevel("T1", s.t1, gs.up),
                ),
                startLabel = h.firstLabel,
                endLabel = h.lastLabel,
            )
        }
        is Detail.Cross -> LineChart(
            lines = listOf(
                ChartLine("Close", h.closes, primary, 1.8f),
                ChartLine("50-day", h.overlays["50-day"] ?: emptyList(), gs.gold, 1.6f),
                ChartLine("200-day", h.overlays["200-day"] ?: emptyList(), gs.info, 1.6f),
            ),
            levels = emptyList(),
            startLabel = h.firstLabel,
            endLabel = h.lastLabel,
        )
    }
}

@Composable
private fun SignalHeader(s: IntradaySignal, asOfMs: Long?) {
    val gs = LocalGs.current
    val dirColor = if (s.isBull) gs.up else gs.down
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.ticker, style = MaterialTheme.typography.headlineSmall)
            Text(s.name, style = MaterialTheme.typography.bodyMedium, color = gs.muted, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ScoreRing(s.score, if (s.isStrong) gs.gold else gs.info)
            if (asOfMs != null) {
                Text(Fmt.asOf(asOfMs), style = MaterialTheme.typography.labelSmall, color = gs.muted, maxLines = 1)
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(Fmt.price(s.ltp), style = MaterialTheme.typography.titleLarge.merge(Numbers))
        val change = s.dayChangePct ?: s.changePct
        Text(Fmt.pct(change), style = MaterialTheme.typography.titleMedium.merge(Numbers), color = if (change >= 0) gs.up else gs.down)
        Spacer(Modifier.weight(1f))
        Pill(if (s.isBull) "▲ BULL" else "▼ BEAR", dirColor, if (s.isBull) gs.upContainer else gs.downContainer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignalStats(s: IntradaySignal, status: PlanStatus) {
    val gs = LocalGs.current
    val expired = status == PlanStatus.EXPIRED
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Trade plan", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.weight(1f))
        when (status) {
            PlanStatus.ACTIVE -> Unit
            PlanStatus.REVIEW_ONLY -> Pill("After 14:45 · no entry", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
            PlanStatus.EXPIRED -> Pill("Expired at close", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
            PlanStatus.CLOSED -> Pill("Triggered · day closed", gs.muted, MaterialTheme.colorScheme.surfaceVariant)
        }
    }
    Spacer(Modifier.height(8.dp))
    Row {
        LevelCell("Entry", Fmt.price(s.entry), if (expired) gs.muted else MaterialTheme.colorScheme.onSurface)
        LevelCell("Stop loss", Fmt.price(s.sl), if (expired) gs.muted else gs.down)
    }
    Spacer(Modifier.height(10.dp))
    Row {
        LevelCell("Target 1", Fmt.price(s.t1), if (expired) gs.muted else gs.up)
        LevelCell("Target 2", Fmt.price(s.t2), if (expired) gs.muted else gs.up)
    }
    Spacer(Modifier.height(6.dp))
    Text("Reward : risk ${Fmt.num(s.rr, 1)} · ATR ${s.atr?.let { Fmt.price(it) } ?: "—"} (${Fmt.num(s.atrPct)}%)",
        style = MaterialTheme.typography.bodySmall, color = gs.muted)

    Spacer(Modifier.height(16.dp))
    Text("Why it scored ${s.score}", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricChip("Volume", Fmt.ratio(s.volRatio) + if (s.volExceptional) " 🔥" else "")
        MetricChip("vs NIFTY", s.rs?.let { Fmt.pct(it) } ?: "—", if ((s.rs ?: 0.0) >= 0) gs.up else gs.down)
        MetricChip("VWAP", (if (s.vwapStatus == "above") "Above " else "Below ") + (s.vwap?.let { Fmt.num(it) } ?: ""))
        MetricChip("ORB", s.orbStatus.replaceFirstChar { it.uppercase() })
        MetricChip("RSI", s.rsi?.let { Fmt.num(it, 1) } ?: "—")
        MetricChip("EMA trend", s.emaTrend.replace('-', ' '))
        MetricChip("Gap", Fmt.pct(s.gapPct))
        MetricChip("Since open", Fmt.pct(s.changePct), if (s.changePct >= 0) gs.up else gs.down)
    }
    Spacer(Modifier.height(12.dp))
    Text(stateExplainer(s, status), style = MaterialTheme.typography.bodyMedium, color = gs.muted)
}

fun stateExplainer(s: IntradaySignal, status: PlanStatus = PlanStatus.ACTIVE): String = when (status) {
    PlanStatus.EXPIRED ->
        "Expired at the close: the entry didn't trigger before 15:30, so this plan is void. Intraday plans don't carry over to the next session — wait for a fresh signal."
    PlanStatus.CLOSED ->
        "The entry triggered during that session. Intraday trades are squared off by the close, so this is a record, not a live trade."
    PlanStatus.REVIEW_ONLY ->
        "Found after the 14:45 cut-off — too late for a new intraday trade. Shown for review only."
    PlanStatus.ACTIVE -> activeExplainer(s)
}

private fun activeExplainer(s: IntradaySignal): String = when (s.entryState) {
    "TRIGGER" -> "Entry triggered: price pulled back to EMA 9 / VWAP and has now broken the previous candle's ${if (s.isBull) "high" else "low"}."
    "WAITING_ENTRY" -> "Waiting for entry: price is near EMA 9 / VWAP. A break of the previous candle's ${if (s.isBull) "high" else "low"} triggers the trade."
    else -> "Detected: momentum is there but price hasn't pulled back yet — don't chase."
}

@Composable
private fun CrossHeader(r: GoldenResult) {
    val gs = LocalGs.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.ticker, style = MaterialTheme.typography.headlineSmall)
            Text(r.name, style = MaterialTheme.typography.bodyMedium, color = gs.muted, maxLines = 1)
        }
        Pill(
            if (r.isGolden) "✦ Golden" else "✕ Death",
            if (r.isGolden) gs.gold else gs.down,
            if (r.isGolden) gs.goldContainer else gs.downContainer,
        )
    }
    Spacer(Modifier.height(10.dp))
    Text(Fmt.price(r.ltp), style = MaterialTheme.typography.titleLarge.merge(Numbers))
}

@Composable
private fun CrossStats(r: GoldenResult) {
    val gs = LocalGs.current
    Row {
        LevelCell("50-day SMA", Fmt.price(r.sma50), gs.gold)
        LevelCell("200-day SMA", Fmt.price(r.sma200), gs.info)
    }
    Spacer(Modifier.height(10.dp))
    Row {
        LevelCell("Spread", Fmt.pct(r.spreadPct), if (r.spreadPct >= 0) gs.up else gs.down)
        LevelCell("Since cross", r.pctSince?.let { Fmt.pct(it) } ?: "—", if ((r.pctSince ?: 0.0) >= 0) gs.up else gs.down)
    }
    Spacer(Modifier.height(10.dp))
    val lc = r.lastCross
    Text(
        if (lc == null) "No crossover in the last ~14 months."
        else "${if (lc.golden) "Golden" else "Death"} cross on ${lc.date} at ${Fmt.price(lc.price)}" +
            (r.daysSince?.let { " · $it days ago" } ?: ""),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium,
    )
}
