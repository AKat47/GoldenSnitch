package com.akat47.goldensnitch.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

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
    /** [nearing]: shown from the Nearing tab, so the header and notes are about the coming cross. */
    data class Cross(val r: GoldenResult, val nearing: Boolean = false) : Detail { override val ticker get() = r.ticker }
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

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = LocalGs.current.card) {
        DetailContent(detail, history, loading, Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding())
    }
}

/** Sheet body — stateless so it can be screenshot-tested. */
@Composable
fun DetailContent(detail: Detail, history: PriceHistory?, loading: Boolean, modifier: Modifier = Modifier) {
    val gs = LocalGs.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
    ) {
        when (detail) {
            is Detail.Signal -> SignalHeader(detail.s, detail.status, detail.asOfMs)
            is Detail.Cross -> CrossHeader(detail.r, detail.nearing)
        }
        Spacer(Modifier.height(16.dp))

        Box(Modifier.fillMaxWidth().height(252.dp), contentAlignment = Alignment.Center) {
            when {
                loading -> CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                history == null -> Text("Chart unavailable right now", style = MaterialTheme.typography.bodySmall, color = gs.muted)
                else -> HistoryChart(detail, history)
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(14.dp))
        when (detail) {
            is Detail.Signal -> SignalStats(detail.s, detail.status)
            is Detail.Cross -> CrossStats(detail.r, detail.nearing)
        }

        Spacer(Modifier.height(20.dp))
        val context = LocalContext.current
        OutlinedButton(
            onClick = {
                val url = "https://www.tradingview.com/chart/?symbol=NSE:${detail.ticker}"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            },
            modifier = Modifier.fillMaxWidth().height(44.dp),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) { Text("Open in TradingView", style = MaterialTheme.typography.labelLarge) }
        Spacer(Modifier.height(10.dp))
        Text(
            "Prices from Yahoo Finance, which can lag NSE by up to 15 minutes. Not investment advice.",
            style = MaterialTheme.typography.bodySmall,
            color = gs.muted,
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
                    ChartLine("Price", h.closes, if (s.isBull) gs.up else gs.down, 2f),
                    ChartLine("VWAP", h.overlays["VWAP"] ?: emptyList(), gs.info, 1.3f),
                    ChartLine("EMA 9", h.overlays["EMA 9"] ?: emptyList(), gs.gold, 1.3f, dashed = true),
                ),
                levels = listOf(
                    ChartLevel("Entry", s.entry, primary),
                    ChartLevel("SL", s.sl, gs.down),
                    ChartLevel("T1", s.t1, gs.up),
                ),
                startLabel = h.firstLabel,
                endLabel = h.lastLabel,
                height = 206.dp,
            )
        }
        is Detail.Cross -> LineChart(
            lines = listOf(
                ChartLine("Close", h.closes, primary, 1.8f),
                ChartLine("50-day", h.overlays["50-day"] ?: emptyList(), gs.gold, 1.5f),
                ChartLine("200-day", h.overlays["200-day"] ?: emptyList(), gs.info, 1.5f),
            ),
            levels = emptyList(),
            startLabel = h.firstLabel,
            endLabel = h.lastLabel,
            height = 206.dp,
        )
    }
}

@Composable
private fun SignalHeader(s: IntradaySignal, status: PlanStatus, asOfMs: Long?) {
    val gs = LocalGs.current
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.ticker, style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                Spacer(Modifier.width(6.dp))
                Text(if (s.isBull) "▲" else "▼", color = if (s.isBull) gs.up else gs.down, style = MaterialTheme.typography.titleMedium)
            }
            Text(s.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        ScoreTile(s.score, s.isStrong, size = 52.dp)
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.Bottom) {
        Text(Fmt.price(s.ltp), style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.width(10.dp))
        ChangeText(s.dayChangePct ?: s.changePct, MaterialTheme.typography.titleMedium)
        Text(
            if (s.dayChangePct != null) " today" else " since open",
            style = MaterialTheme.typography.bodySmall, color = gs.muted,
            modifier = Modifier.padding(bottom = 2.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        PlanTag(s, status)
        Spacer(Modifier.width(8.dp))
        Text(
            (if (s.isStrong) "Strong" else "Watch") + (asOfMs?.let { ", ${Fmt.asOf(it)}" } ?: ""),
            style = MaterialTheme.typography.labelMedium, color = gs.muted, maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignalStats(s: IntradaySignal, status: PlanStatus) {
    val gs = LocalGs.current
    val expired = status == PlanStatus.EXPIRED
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Trade plan", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(
            "T2 pays ${Fmt.num(s.rr, 1)}× the risk",
            style = MaterialTheme.typography.labelMedium, color = gs.muted,
        )
    }
    Spacer(Modifier.height(6.dp))
    PlanLadder(s.sl, s.entry, s.t1, s.t2, s.ltp, dim = expired)
    Spacer(Modifier.height(4.dp))
    val risk = kotlin.math.abs(s.entry - s.sl)
    val reward = kotlin.math.abs(s.t1 - s.entry)
    Text(
        "Risk ${Fmt.price(risk)} a share to the stop, ${Fmt.price(reward)} to T1." +
            (s.atr?.let { " A typical 5-minute move is ${Fmt.price(it)} (${Fmt.num(s.atrPct)}%)." } ?: ""),
        style = MaterialTheme.typography.bodySmall, color = gs.muted,
    )
    Spacer(Modifier.height(10.dp))
    Text(stateExplainer(s, status), style = MaterialTheme.typography.bodyMedium)

    Spacer(Modifier.height(16.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Why it scored ${s.score}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text("points", style = MaterialTheme.typography.labelSmall, color = gs.muted)
    }
    Spacer(Modifier.height(4.dp))
    scoreFactors(s).forEach { FactorRow(it) }
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        MetricChip("Gap", Fmt.pct(s.gapPct))
        MetricChip("Since open", Fmt.pct(s.changePct), if (s.changePct >= 0) gs.up else gs.down)
        if (s.volExceptional) MetricChip("Volume", "exceptional", gs.gold)
    }
}

/** One scoring factor: what was seen, and a bar for the points earned out of the maximum. */
@Composable
private fun FactorRow(f: ScoreFactor) {
    val gs = LocalGs.current
    val full = f.points == f.max
    val color = when {
        f.points == 0 -> gs.muted
        full -> gs.up
        else -> gs.gold
    }
    Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(f.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(112.dp), maxLines = 1)
        Text(
            f.value, style = MaterialTheme.typography.bodyMedium.merge(Numbers), color = gs.muted,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier.width(52.dp).height(6.dp).clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(f.points.toFloat() / f.max)
                    .clip(RoundedCornerShape(3.dp)).background(color),
            )
        }
        Text(
            if (f.points == 0) "0" else "+${f.points}",
            style = MaterialTheme.typography.labelMedium.merge(Numbers),
            color = if (f.points == 0) gs.muted else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.width(34.dp),
        )
    }
}

private class LadderMark(val name: String, val v: Double, val color: Color)

/**
 * Stop → entry → targets on one line, to scale, with where the price is now.
 * Red is the risk side, green the reward side.
 */
@Composable
fun PlanLadder(sl: Double, entry: Double, t1: Double, t2: Double, now: Double?, dim: Boolean = false, entryLabel: String = "Entry") {
    val gs = LocalGs.current
    val measurer = rememberTextMeasurer()
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = gs.muted
    val track = MaterialTheme.colorScheme.surfaceVariant
    val halo = gs.card
    val down = if (dim) muted else gs.down
    val up = if (dim) muted else gs.up
    val nameStyle = TextStyle(fontFamily = Plex, fontSize = 10.sp, color = muted)
    val valueStyle = TextStyle(fontFamily = Plex, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = ink)
    val nowStyle = TextStyle(fontFamily = Plex, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = ink)
    Canvas(Modifier.fillMaxWidth().height(86.dp)) {
        val values = listOfNotNull(sl, entry, t1, t2, now)
        val lo = values.min()
        val hi = values.max()
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val padX = 28.dp.toPx()
        val w = size.width - 2 * padX
        fun x(v: Double) = (padX + w * (v - lo) / span).toFloat()
        val ty = 34.dp.toPx()
        val th = 4.dp.toPx()

        drawRoundRect(track, topLeft = Offset(padX, ty - th / 2), size = Size(w, th), cornerRadius = CornerRadius(th / 2))
        // risk and reward segments
        val e = x(entry)
        drawRect(down.copy(alpha = 0.55f), topLeft = Offset(min(e, x(sl)), ty - th / 2), size = Size(kotlin.math.abs(e - x(sl)), th))
        drawRect(up.copy(alpha = 0.55f), topLeft = Offset(min(e, x(t2)), ty - th / 2), size = Size(kotlin.math.abs(x(t2) - e), th))

        // markers + labels below (nudged apart)
        // A stop moved up to the entry is one point, not two.
        val marks = listOfNotNull(
            LadderMark("Stop", sl, down).takeIf { kotlin.math.abs(sl - entry) > 1e-9 },
            LadderMark(entryLabel, entry, ink), LadderMark("T1", t1, up), LadderMark("T2", t2, up),
        ).sortedBy { it.v }
        val layouts = marks.map { measurer.measure(Fmt.num(it.v), valueStyle) to measurer.measure(it.name, nameStyle) }
        val half = layouts.map { (v, n) -> max(v.size.width, n.size.width) / 2f }
        val cx = FloatArray(marks.size) { x(marks[it].v) }
        val gap = 8.dp.toPx()
        repeat(4) {
            for (i in 1 until cx.size) {
                val need = half[i - 1] + half[i] + gap
                if (cx[i] - cx[i - 1] < need) cx[i] = cx[i - 1] + need
            }
            val right = size.width - half.last()
            if (cx.last() > right) {
                cx[cx.size - 1] = right
                for (i in cx.size - 2 downTo 0) {
                    val need = half[i] + half[i + 1] + gap
                    if (cx[i + 1] - cx[i] < need) cx[i] = cx[i + 1] - need
                }
            }
            if (cx.first() < half.first()) cx[0] = half.first()
        }
        marks.forEachIndexed { i, m ->
            val mx = x(m.v)
            drawCircle(halo, radius = 6.dp.toPx(), center = Offset(mx, ty))
            drawCircle(m.color, radius = 4.5.dp.toPx(), center = Offset(mx, ty))
            val (vl, nl) = layouts[i]
            val labelTop = ty + 12.dp.toPx()
            if (kotlin.math.abs(cx[i] - mx) > 2f) {
                drawLine(m.color.copy(alpha = 0.4f), Offset(mx, ty + 6.dp.toPx()), Offset(cx[i], labelTop - 1.dp.toPx()), strokeWidth = 1f)
            }
            drawText(nl, topLeft = Offset(cx[i] - nl.size.width / 2f, labelTop))
            drawText(vl, topLeft = Offset(cx[i] - vl.size.width / 2f, labelTop + nl.size.height))
        }

        // where the price is now: a pointer above the line
        if (now != null) {
            val nx = x(now)
            val tri = Path().apply {
                moveTo(nx, ty - 8.dp.toPx())
                lineTo(nx - 5.dp.toPx(), ty - 15.dp.toPx())
                lineTo(nx + 5.dp.toPx(), ty - 15.dp.toPx())
                close()
            }
            drawPath(tri, ink)
            val label = measurer.measure("Now ${Fmt.num(now)}", nowStyle)
            val nowX = (nx - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
            drawText(label, topLeft = Offset(nowX, ty - 17.dp.toPx() - label.size.height))
        }
    }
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
private fun CrossHeader(r: GoldenResult, nearing: Boolean) {
    val gs = LocalGs.current
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(r.ticker, style = MaterialTheme.typography.headlineSmall, maxLines = 1)
            Text(r.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (nearing && r.crossIn != null) {
            Pill("Cross in ~${r.crossIn} sessions", Ink, ScoreGold)
        } else {
            Pill(
                if (r.isGolden) "Golden cross" else "Death cross",
                if (r.isGolden) gs.gold else gs.down,
                if (r.isGolden) gs.goldContainer else gs.downContainer,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.Bottom) {
        Text(Fmt.price(r.ltp), style = MaterialTheme.typography.displaySmall)
        r.pctSince?.let {
            Spacer(Modifier.width(10.dp))
            ChangeText(it, MaterialTheme.typography.titleMedium)
            Text(" since the cross", style = MaterialTheme.typography.bodySmall, color = gs.muted, modifier = Modifier.padding(bottom = 2.dp))
        }
    }
}

@Composable
private fun CrossStats(r: GoldenResult, nearing: Boolean) {
    val gs = LocalGs.current
    if (nearing) {
        Text("Approaching the cross", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            (r.crossIn?.let { "If the price holds at ${Fmt.price(r.ltp)}, the 50-day average crosses above the 200-day in about $it sessions. " } ?: "") +
                "The gap is ${Fmt.pct(r.spreadPct)} now" + (r.spread10?.let { ", from ${Fmt.pct(it)} ten sessions ago" } ?: "") + ". " +
                (r.slope50?.let { "The 50-day rose ${Fmt.pct(it)} over those ten sessions" } ?: "") +
                (r.slope200?.let { " and the 200-day ${if (it >= 0) "rose" else "fell"} ${Fmt.pct(kotlin.math.abs(it))}." } ?: "."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "A falling price slows the 50-day and can stop the cross. Price above both averages makes it more likely." +
                (r.turnoverCr?.let { " Trades about ₹${Fmt.num(it, 0)} Cr a day." } ?: ""),
            style = MaterialTheme.typography.bodySmall, color = gs.muted,
        )
        Spacer(Modifier.height(14.dp))
    }
    Row {
        LevelCell("50-day average", Fmt.price(r.sma50), gs.gold)
        LevelCell("200-day average", Fmt.price(r.sma200), gs.info)
        LevelCell("Gap between", Fmt.pct(r.spreadPct), if (r.spreadPct >= 0) gs.up else gs.down)
    }
    Spacer(Modifier.height(12.dp))
    val lc = r.lastCross
    Text(
        if (lc == null) "No crossover in the last ~14 months."
        else "${if (lc.golden) "Golden" else "Death"} cross on ${lc.date} at ${Fmt.price(lc.price)}" +
            (r.daysSince?.let { ", $it days ago." } ?: "."),
        style = MaterialTheme.typography.bodyMedium,
    )
}
