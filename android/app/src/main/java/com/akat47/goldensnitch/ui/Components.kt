package com.akat47.goldensnitch.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akat47.goldensnitch.Fmt
import com.akat47.goldensnitch.JobState

/** List card: white, hairline outline, no shadow. */
@Composable
fun GsCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val gs = LocalGs.current
    val shape = RoundedCornerShape(14.dp)
    val colors = CardDefaults.cardColors(containerColor = gs.card)
    val border = BorderStroke(if (accent != null) 1.5.dp else 1.dp, accent ?: gs.cardBorder)
    val elevation = CardDefaults.cardElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp, 0.dp)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, colors = colors, border = border, elevation = elevation) {
            content()
        }
    } else {
        Card(modifier = modifier.fillMaxWidth(), shape = shape, colors = colors, border = border, elevation = elevation) {
            content()
        }
    }
}

/** Small tag. */
@Composable
fun Pill(text: String, color: Color, container: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(container)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/**
 * The score, 0–100, as a solid tile: gold for STRONG (80+), slate otherwise.
 * The one loud element in the app.
 */
@Composable
fun ScoreTile(score: Int, strong: Boolean, modifier: Modifier = Modifier, size: Dp = 44.dp) {
    val fill = if (strong) ScoreGold else MaterialTheme.colorScheme.surfaceVariant
    val ink = if (strong) Ink else MaterialTheme.colorScheme.onSurface
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.24f))
            .background(fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            score.toString(),
            color = ink,
            fontFamily = Plex,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp,
            letterSpacing = (-0.5).sp,
        )
        // How far to 100, as a thin bar along the bottom edge.
        Canvas(Modifier.matchParentSize()) {
            val h = 3.dp.toPx()
            drawRect(ink.copy(alpha = 0.14f), topLeft = Offset(0f, this.size.height - h), size = Size(this.size.width, h))
            drawRect(ink.copy(alpha = 0.55f), topLeft = Offset(0f, this.size.height - h), size = Size(this.size.width * score.coerceIn(0, 100) / 100f, h))
        }
    }
}

/** Kept for older call sites: now the score tile. */
@Composable
fun ScoreRing(score: Int, color: Color, modifier: Modifier = Modifier) =
    ScoreTile(score, strong = score >= 80, modifier = modifier)

/** Label-over-value cell used for Entry / SL / Targets. */
@Composable
fun RowScope.LevelCell(label: String, value: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = LocalGs.current.muted)
        Text(
            value,
            style = MaterialTheme.typography.labelLarge.merge(Numbers),
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Compact "label value" chip for secondary metrics. */
@Composable
fun MetricChip(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = LocalGs.current.muted)
        Spacer(Modifier.width(5.dp))
        Text(value, style = MaterialTheme.typography.labelMedium.merge(Numbers), color = valueColor)
    }
}

/** Section heading in sentence case, with an optional action on the right. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = 10.dp, bottom = 0.dp).height(32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing?.invoke()
    }
}

/** Signed percentage, coloured up / down. */
@Composable
fun ChangeText(pct: Double, style: TextStyle = MaterialTheme.typography.labelLarge, digits: Int = 2) {
    val gs = LocalGs.current
    Text(
        Fmt.pct(pct, digits),
        style = style.merge(Numbers),
        fontWeight = FontWeight.Medium,
        color = when {
            pct > 0 -> gs.up
            pct < 0 -> gs.down
            else -> gs.muted
        },
        maxLines = 1,
    )
}

/** Progress card for long scans. */
@Composable
fun JobCard(job: JobState, foundLabel: String, onCancel: () -> Unit) {
    val p = job.progress
    GsCard {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(job.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Stop") }
            }
            Spacer(Modifier.height(8.dp))
            if (p != null && p.total > 0) {
                LinearProgressIndicator(
                    progress = { p.done.toFloat() / p.total },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                    drawStopIndicator = {},
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${Fmt.num(p.done.toDouble(), 0)} / ${Fmt.num(p.total.toDouble(), 0)} · ${p.found} $foundLabel",
                    style = MaterialTheme.typography.bodySmall.merge(Numbers),
                    color = LocalGs.current.muted,
                )
            } else {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        }
    }
}

/** Friendly empty / info state. */
@Composable
fun EmptyState(emoji: String, title: String, body: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(emoji, fontSize = 30.sp)
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = LocalGs.current.muted,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(6.dp))
            action()
        }
    }
}

@Composable
fun FilterRow(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GsFilterChip(selected: Boolean, label: String, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.height(30.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = LocalGs.current.card,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true, selected = selected,
            borderColor = LocalGs.current.cardBorder, selectedBorderColor = Color.Transparent,
        ),
    )
}

/** "3 min ago", "09:42" etc. */
fun agoLabel(thenMs: Long, nowMs: Long): String {
    val mins = ((nowMs - thenMs) / 60_000).toInt()
    return when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        mins < 24 * 60 -> "${mins / 60} h ago"
        else -> "${mins / (24 * 60)} d ago"
    }
}
