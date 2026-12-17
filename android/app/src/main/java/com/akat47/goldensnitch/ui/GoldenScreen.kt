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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.JobState
import com.akat47.goldensnitch.data.GoldenScan
import com.akat47.goldensnitch.engine.GoldenResult
import com.akat47.goldensnitch.engine.Ist

private enum class CrossFilter(val label: String) { FRESH("Fresh ≤5d"), GOLDEN("Golden"), DEATH("Death") }

@Composable
fun GoldenScreen(
    scan: GoldenScan?,
    job: JobState?,
    now: Long,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (GoldenResult) -> Unit,
    contentPadding: PaddingValues,
) {
    var filter by rememberSaveable { mutableStateOf(CrossFilter.FRESH) }
    var query by rememberSaveable { mutableStateOf("") }

    val results = scan?.results.orEmpty()
    val golden = remember(scan) { results.filter { it.isGolden } }
    val death = remember(scan) { results.filter { !it.isGolden } }
    val fresh = remember(scan) { golden.filter { it.isFresh && it.lastCross?.golden == true } }
    val base = when (filter) {
        CrossFilter.FRESH -> fresh
        CrossFilter.GOLDEN -> golden
        CrossFilter.DEATH -> death
    }
    val q = query.trim()
    val list = remember(base, q) {
        base.filter { q.isEmpty() || it.ticker.contains(q, true) || it.name.contains(q, true) }
            .sortedBy { it.daysSince ?: 9999 }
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
        item { ScreenHeader("Golden cross", "50-day average crossing the 200-day, across all NSE stocks") }

        item {
            if (job != null) JobCard(job, "golden", onCancel)
            else GsCard {
                if (scan == null) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Find the crosses", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Checks every NSE stock's daily chart for 50/200-day crossovers in 2–4 minutes. It also runs by itself after 4 PM on trading days.",
                            style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted,
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = onScan, modifier = Modifier.fillMaxWidth().height(40.dp)) {
                            Text("Scan all NSE stocks", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else {
                    Row(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${golden.size} golden, ${death.size} death of ${results.size}",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "Scanned ${Ist.dayMonth(scan.atMs)} ${Ist.hhmm(scan.atMs)}, ${agoLabel(scan.atMs, now)}",
                                style = MaterialTheme.typography.bodySmall, color = LocalGs.current.muted,
                            )
                        }
                        Button(onClick = onScan, contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.height(36.dp)) {
                            Text("Re-scan", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        if (scan == null) return@LazyColumn

        item {
            Column {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    FilterRow {
                        CrossFilter.entries.forEach { f ->
                            val count = when (f) {
                                CrossFilter.FRESH -> fresh.size
                                CrossFilter.GOLDEN -> golden.size
                                CrossFilter.DEATH -> death.size
                            }
                            GsFilterChip(filter == f, "${f.label} $count") { filter = f }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search ticker or company", style = MaterialTheme.typography.bodyMedium) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodyMedium,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = LocalGs.current.card,
                        focusedContainerColor = LocalGs.current.card,
                    ),
                )
            }
        }

        if (list.isEmpty()) {
            item {
                EmptyState(
                    "✦",
                    if (q.isNotEmpty()) "No matches" else "Nothing here yet",
                    if (q.isNotEmpty()) "No stock in this list matches \"$q\"."
                    else if (filter == CrossFilter.FRESH) "No golden cross in the last 5 days." else "No stocks in this list.",
                )
            }
        } else {
            items(list, key = { it.ticker }) { r -> CrossCard(r) { onOpen(r) } }
        }
    }
}

@Composable
fun CrossCard(r: GoldenResult, onClick: () -> Unit) {
    val gs = LocalGs.current
    val tone = if (r.isGolden) gs.gold else gs.down
    val toneBg = if (r.isGolden) gs.goldContainer else gs.downContainer
    GsCard(onClick = onClick) {
        Row(Modifier.padding(start = 12.dp, end = 14.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(toneBg),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (r.isGolden) "✦" else "✕", color = tone, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.ticker, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when (val d = r.daysSince) { null -> ""; 0 -> "crossed today"; 1 -> "1 day ago"; else -> "$d days ago" },
                        style = MaterialTheme.typography.labelSmall, color = if (r.isFresh) tone else gs.muted, maxLines = 1,
                    )
                }
                Text(r.name, style = MaterialTheme.typography.bodySmall, color = gs.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(Fmt.price(r.ltp), style = MaterialTheme.typography.titleSmall.merge(Numbers))
                r.pctSince?.let { ChangeText(it, MaterialTheme.typography.labelMedium, digits = 1) }
            }
        }
    }
}
