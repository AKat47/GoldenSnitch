package com.akat47.goldensnitch.ui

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

/** Minimal price chart: main line, overlay lines and labelled horizontal levels. */
@Composable
fun LineChart(
    lines: List<ChartLine>,
    levels: List<ChartLevel>,
    startLabel: String,
    endLabel: String,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val muted = LocalGs.current.muted
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = TextStyle(fontSize = 10.sp, color = muted, fontFeatureSettings = "tnum")

    val all = lines.flatMap { l -> l.values.filterNotNull() } + levels.map { it.value }
    val lo = all.minOrNull() ?: 0.0
    val hi = all.maxOrNull() ?: 1.0
    val pad = (hi - lo).coerceAtLeast(hi * 0.002) * 0.06
    val minV = lo - pad
    val maxV = hi + pad
    val count = lines.maxOfOrNull { it.values.size } ?: 0

    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(220.dp)) {
            if (count < 2) return@Canvas
            val w = size.width
            val h = size.height
            fun x(i: Int) = w * i / (count - 1)
            fun y(v: Double) = (h * (1 - (v - minV) / (maxV - minV))).toFloat()

            for (k in 0..3) {
                val gy = h * k / 3f
                drawLine(grid, Offset(0f, gy), Offset(w, gy), strokeWidth = 1f)
            }

            levels.forEach { lv ->
                val ly = y(lv.value)
                drawLine(
                    lv.color, Offset(0f, ly), Offset(w, ly), strokeWidth = 1.5f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                )
                val text = "${lv.label} ${Fmt.num(lv.value)}"
                val layout = measurer.measure(text, labelStyle.copy(color = lv.color))
                drawText(layout, topLeft = Offset(w - layout.size.width - 4f, (ly - layout.size.height - 2f).coerceAtLeast(0f)))
            }

            lines.forEach { line ->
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
                        pathEffect = if (line.dashed) PathEffect.dashPathEffect(floatArrayOf(12f, 10f)) else null,
                    ),
                )
            }

            val top = measurer.measure(Fmt.num(maxV), labelStyle)
            drawText(top, topLeft = Offset(4f, 2f))
            val bottom = measurer.measure(Fmt.num(minV), labelStyle)
            drawText(bottom, topLeft = Offset(4f, h - bottom.size.height - 2f))
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(startLabel, style = MaterialTheme.typography.labelSmall, color = muted, modifier = Modifier.weight(1f))
            Text(endLabel, style = MaterialTheme.typography.labelSmall, color = muted)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            lines.forEach { line ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 14.dp, height = 3.dp).clip(RoundedCornerShape(2.dp)).background(line.color))
                    Spacer(Modifier.width(6.dp))
                    Text(line.label, style = MaterialTheme.typography.labelMedium, color = muted)
                }
            }
        }
    }
}
