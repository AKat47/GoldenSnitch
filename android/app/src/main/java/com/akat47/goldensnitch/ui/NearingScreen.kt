package com.akat47.goldensnitch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.JobState
import com.akat47.goldensnitch.data.GoldenScan
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.Ist

private enum class NearFilter(val label: String) { ALL("All"), SOON("Within 5 sessions"), TEN("Within 10"), ABOVE("Price above 200-day") }

/**
 * Stocks whose 50-day average is still below the 200-day but closing in,
 * from the golden-cross scan that runs after 4 PM.
 */
@Composable
fun NearingScreen(
    scan: GoldenScan?,
    job: JobState?,
    now: Long,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (GoldenResult) -> Unit,
    contentPadding: PaddingValues,
) {
    val gs = LocalGs.current
    var filter by rememberSaveable { mutableStateOf(NearFilter.ALL) }
    val nearing = remember(scan) {
        scan?.results.orEmpty().filter { it.isNearing }
            .sortedWith(compareBy<GoldenResult>({ it.crossIn }, { -it.spreadPct }))
    }
    // Scans from before this tab existed don't carry the projection yet.
    val needsRescan = scan != null && scan.results.none { it.crossIn != null || it.slope50 != null }
    val shown = when (filter) {
        NearFilter.ALL -> nearing
        NearFilter.SOON -> nearing.filter { (it.crossIn ?: 99) <= 5 }
        NearFilter.TEN -> nearing.filter { (it.crossIn ?: 99) <= 10 }
        NearFilter.ABOVE -> nearing.filter { it.priceAbove200 }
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
        item { ScreenHeader("Nearing golden cross", "50-day average closing in on the 200-day, from the scan after 4 PM") }

        item {
            if (job != null) JobCard(job, "crosses", onCancel)
            else GsCard {
                if (scan == null || needsRescan) {
                    Column(Modifier.padding(14.dp)) {
                        Text(if (scan == null) "No scan yet" else "Scan again for this list", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Uses the same daily candles as the golden-cross scan, which runs by itself after 4 PM on trading days and takes 2–4 minutes.",
                            style = MaterialTheme.typography.bodySmall, color = gs.muted,
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = onScan, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                            Text("Scan all NSE stocks", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else {
                    Row(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${nearing.size} stocks nearing a golden cross", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Scanned ${Ist.dayMonth(scan.atMs)} ${Ist.hhmm(scan.atMs)}, ${agoLabel(scan.atMs, now)}",
                                style = MaterialTheme.typography.bodySmall, color = gs.muted,
                            )
                        }
                        Button(onClick = onScan, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(36.dp)) {
                            Text("Re-scan", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        if (nearing.isNotEmpty()) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NearFilter.entries.forEach { f ->
                        val n = when (f) {
                            NearFilter.ALL -> nearing.size
                            NearFilter.SOON -> nearing.count { (it.crossIn ?: 99) <= 5 }
                            NearFilter.TEN -> nearing.count { (it.crossIn ?: 99) <= 10 }
                            NearFilter.ABOVE -> nearing.count { it.priceAbove200 }
                        }
                        GsFilterChip(filter == f, "${f.label} $n") { filter = f }
                    }
                }
            }
            items(shown, key = { it.ticker }) { NearingCard(it) { onOpen(it) } }
        } else if (scan != null && !needsRescan) {
            item {
                EmptyState(
                    "⏳", "Nothing close right now",
                    "No liquid stock has its 50-day average rising toward the 200-day closely enough to cross within ${GoldenResult.NEARING_SESSIONS} sessions.",
                )
            }
        }

        item {
            Text(
                "Sessions to the cross assume each coming day closes at today's price: the old prices that drop out of each average are known, so the estimate is exact under that assumption. " +
                    "A falling price delays or cancels the cross. Liquid stocks only (₹${GoldenResult.MIN_TURNOVER_CR.toInt()} Cr+ a day). Not investment advice.",
                style = MaterialTheme.typography.bodySmall, color = gs.muted,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
fun NearingCard(r: GoldenResult, onClick: () -> Unit) {
    val gs = LocalGs.current
    val soon = (r.crossIn ?: 99) <= 5
    GsCard(onClick = onClick) {
        Column(Modifier.padding(start = 12.dp, end = 14.dp, top = 12.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Sessions to the projected cross: the number this list is about.
                Column(
                    Modifier.size(48.dp).clip(RoundedCornerShape(11.dp))
                        .background(if (soon) ScoreGold else MaterialTheme.colorScheme.surfaceVariant),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        "${r.crossIn ?: "–"}", fontFamily = Plex, fontWeight = FontWeight.Bold, fontSize = 19.sp,
                        color = if (soon) Ink else MaterialTheme.colorScheme.onSurface,
                    )
                    Text("sessions", fontFamily = Plex, fontSize = 8.sp, color = if (soon) Ink else gs.muted)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.ticker, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.price(r.ltp), style = MaterialTheme.typography.titleMedium.merge(Numbers))
                    Text("gap ${Fmt.pct(r.spreadPct)}", style = MaterialTheme.typography.labelMedium.merge(Numbers), color = gs.muted)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                InlineLevel("50d", r.sma50, gs.gold)
                InlineLevel("200d", r.sma200, gs.info)
                r.spread10?.let { InlineLevel("10d ago", it, gs.muted, suffix = "%") }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Check("Price > 200d", r.priceAbove200)
                Check("Price > 50d", r.priceAbove50)
                Check("200d rising", (r.slope200 ?: 0.0) > 0)
            }
        }
    }
}

@Composable
private fun Check(label: String, ok: Boolean) {
    val gs = LocalGs.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(14.dp).clip(RoundedCornerShape(4.dp)).background(if (ok) gs.upContainer else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (ok) Icons.Filled.Check else Icons.Filled.Close, contentDescription = if (ok) "yes" else "no",
                modifier = Modifier.size(11.dp), tint = if (ok) gs.up else gs.muted,
            )
        }
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (ok) MaterialTheme.colorScheme.onSurface else gs.muted)
    }
}
