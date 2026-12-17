package com.akat47.goldensnitch.ui

import androidx.compose.foundation.layout.padding
import kotlin.math.min
import kotlin.math.abs
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.akat47.goldensnitch.Fmt

class ChartLine(val label: String, val values: List<Double?>, val color: Color, val width: Float = 1.6f, val dashed: Boolean = false)
class ChartLevel(val label: String, val value: Double, val color: Color)

private class ChartTag(val text: String, val fill: Color, val textColor: Color, val want: Float)

/**
 * Price chart: the first line is the price, drawn with a soft fill and a dot
 * on its last value; overlays are thinner. Levels are dashed lines with tags
 * in a right-hand gutter, nudged apart so they never overlap.
 */
@Composable
fun LineChart(
    lines: List<ChartLine>,
    levels: List<ChartLevel>,
    startLabel: String,
    endLabel: String,
    modifier: Modifier = Modifier,
    height: Dp = 220.dp,
) {
    val measurer = rememberTextMeasurer()
    val gs = LocalGs.current
    val muted = gs.muted
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val paper = gs.card
    val tagStyle = TextStyle(fontFamily = Plex, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    val axisStyle = TextStyle(fontFamily = Plex, fontSize = 10.sp, color = muted)

    val price = lines.firstOrNull()
    val lastPrice = price?.values?.lastOrNull { it != null }
    val all = lines.flatMap { l -> l.values.filterNotNull() } + levels.map { it.value }
    val lo = all.minOrNull() ?: 0.0
    val hi = all.maxOrNull() ?: 1.0
    val pad = (hi - lo).coerceAtLeast(hi * 0.002) * 0.08
    val minV = lo - pad
    val maxV = hi + pad
    val count = lines.maxOfOrNull { it.values.size } ?: 0

    // The gutter is as wide as the widest tag, so no tag gets clipped.
    val density = LocalDensity.current
    val tagTexts = levels.map { "${it.label} ${Fmt.num(it.value)}" } + listOfNotNull(lastPrice?.let { Fmt.num(it) })
    val gutterDp = with(density) {
        val widest = tagTexts.maxOfOrNull { measurer.measure(it, tagStyle).size.width } ?: 0
        (widest + 14.dp.roundToPx()).toDp().coerceIn(52.dp, 112.dp)
    }

    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            if (count < 2) return@Canvas
            val gutter = gutterDp.toPx()
            val w = size.width - gutter
            val h = size.height
            fun x(i: Int) = w * i / (count - 1)
            fun y(v: Double) = (h * (1 - (v - minV) / (maxV - minV))).toFloat()

            // faint grid with values in the gutter
            val gridValues = (0..3).map { k -> minV + (maxV - minV) * (k + 0.5) / 4 }
            gridValues.forEach { v -> drawLine(grid, Offset(0f, y(v)), Offset(w, y(v)), strokeWidth = 1f) }

            // price area fill
            if (price != null) {
                val pts = price.values.mapIndexedNotNull { i, v -> v?.let { Offset(x(i), y(it)) } }
                if (pts.size >= 2) {
                    val area = Path().apply {
                        moveTo(pts.first().x, h)
                        pts.forEach { lineTo(it.x, it.y) }
                        lineTo(pts.last().x, h)
                        close()
                    }
                    drawPath(area, Brush.verticalGradient(listOf(price.color.copy(alpha = 0.16f), price.color.copy(alpha = 0f)), startY = pts.minOf { it.y }, endY = h))
                }
            }

            levels.forEach { lv ->
                val ly = y(lv.value)
                drawLine(
                    lv.color.copy(alpha = 0.85f), Offset(0f, ly), Offset(w, ly), strokeWidth = 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                )
            }

            // overlays first, price on top
            lines.drop(1).plus(listOfNotNull(price)).forEach { line ->
                val path = Path()
                var started = false
                line.values.forEachIndexed { i, v ->
                    if (v == null) { started = false; return@forEachIndexed }
                    if (!started) { path.moveTo(x(i), y(v)); started = true } else path.lineTo(x(i), y(v))
                }
                drawPath(
                    path, line.color,
                    style = Stroke(
                        width = line.width.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
                        pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null,
                    ),
                )
            }

            // last-price dot
            val lastIdx = price?.values?.indexOfLast { it != null } ?: -1
            if (price != null && lastIdx >= 0 && lastPrice != null) {
                val c = Offset(x(lastIdx), y(lastPrice))
                drawCircle(paper, radius = 5.dp.toPx(), center = c)
                drawCircle(price.color, radius = 3.5.dp.toPx(), center = c)
            }

            // gutter tags: levels + last price, nudged apart
            val tags = levels.map { ChartTag("${it.label} ${Fmt.num(it.value)}", it.color, Color.White, y(it.value)) } +
                listOfNotNull(lastPrice?.let { ChartTag(Fmt.num(it), ink, paper, y(it)) })
            val tagH = 16.dp.toPx()
            val gap = 2.dp.toPx()
            val sorted = tags.sortedBy { it.want }
            val pos = FloatArray(sorted.size) { sorted[it].want }
            for (pass in 0 until 4) {
                for (i in 1 until pos.size) if (pos[i] - pos[i - 1] < tagH + gap) pos[i] = pos[i - 1] + tagH + gap
                if (pos.isNotEmpty() && pos.last() > h - tagH / 2) {
                    pos[pos.size - 1] = h - tagH / 2
                    for (i in pos.size - 2 downTo 0) if (pos[i + 1] - pos[i] < tagH + gap) pos[i] = pos[i + 1] - tagH - gap
                }
                if (pos.isNotEmpty() && pos.first() < tagH / 2) pos[0] = tagH / 2
            }
            // grid values only where no tag sits
            gridValues.forEach { v ->
                val gy = y(v)
                if (pos.none { abs(it - gy) < tagH }) {
                    val t = measurer.measure(Fmt.num(v), axisStyle)
                    drawText(t, topLeft = Offset(w + 6.dp.toPx(), gy - t.size.height / 2f))
                }
            }
            sorted.forEachIndexed { i, tag ->
                val layout = measurer.measure(tag.text, tagStyle.copy(color = tag.textColor))
                val tw = min(layout.size.width + 8.dp.toPx(), gutter - 4.dp.toPx())
                val top = pos[i] - tagH / 2
                // connector from the line's true height to the tag
                if (abs(pos[i] - tag.want) > 1f) {
                    drawLine(tag.fill.copy(alpha = 0.6f), Offset(w, tag.want), Offset(w + 3.dp.toPx(), pos[i]), strokeWidth = 1f)
                }
                drawRoundRect(tag.fill, topLeft = Offset(w + 3.dp.toPx(), top), size = Size(tw, tagH), cornerRadius = CornerRadius(4.dp.toPx()))
                drawText(layout, topLeft = Offset(w + 7.dp.toPx(), top + (tagH - layout.size.height) / 2f))
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth().padding(end = gutterDp)) {
            Text(startLabel, style = MaterialTheme.typography.labelSmall, color = muted, modifier = Modifier.weight(1f))
            Text(endLabel, style = MaterialTheme.typography.labelSmall, color = muted)
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            lines.forEach { line ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 12.dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(line.color))
                    Spacer(Modifier.width(5.dp))
                    Text(line.label, style = MaterialTheme.typography.labelSmall, color = muted)
                }
            }
        }
    }
}
