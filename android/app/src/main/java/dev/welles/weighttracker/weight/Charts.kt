package dev.welles.weighttracker.weight

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.welles.weighttracker.data.WeightPoint
import dev.welles.weighttracker.ui.Format
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private class ChartColors(val grid: Color, val label: Color, val primary: Color, val secondary: Color)

@Composable
private fun chartColors() = MaterialTheme.colorScheme.let {
    ChartColors(it.outlineVariant, it.onSurfaceVariant, it.primary, it.secondary)
}

private val labelStyle = TextStyle(fontSize = 11.sp)

private fun DrawScope.label(measurer: TextMeasurer, text: String, x: Float, y: Float, color: Color, align: Float = 0f) {
    val layout = measurer.measure(text, labelStyle.copy(color = color))
    // align: 0 start, 0.5 center, 1 end at x; y is the text's vertical center.
    drawText(layout, topLeft = Offset(x - layout.size.width * align, y - layout.size.height / 2f))
}

private val dashed = PathEffect.dashPathEffect(floatArrayOf(18f, 15f))

@Composable
private fun Empty() = Text(
    "Keine Einträge in diesem Zeitraum.",
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(vertical = 32.dp),
)

/**
 * Line chart of the weights: the 7-day trend as a line, the single days as dots, the target as a dashed line. [from]
 * and [to] fix the range shown (else the points' own range).
 */
@Composable
fun WeightChart(points: List<WeightPoint>, target: Int?, from: LocalDate?, to: LocalDate?, modifier: Modifier = Modifier) {
    if (points.isEmpty()) return Empty()
    val measurer = rememberTextMeasurer()
    val c = chartColors()
    val start = from ?: points.first().date
    val lastLabel = to ?: points.last().date
    val end = if (lastLabel > start) lastLabel else start.plusDays(1)
    val years = start.year != lastLabel.year
    val axis = weightAxis(weightValues(points, target))
    val breaks = trendBreaks(points)
    Canvas(modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = "Gewichtsverlauf" }) {
        val left = 34.dp.toPx()
        val right = size.width - 8.dp.toPx()
        val top = 10.dp.toPx()
        val bottom = size.height - 22.dp.toPx()
        val days = ChronoUnit.DAYS.between(start, end).toFloat()
        fun x(d: LocalDate) = left + ChronoUnit.DAYS.between(start, d) * (right - left) / days
        fun y(kg: Double) = (top + (axis.max - kg) * (bottom - top) / (axis.max - axis.min)).toFloat()

        for (tick in axis.ticks) {
            drawLine(c.grid, Offset(left, y(tick.toDouble())), Offset(right, y(tick.toDouble())), 1.dp.toPx())
            label(measurer, "$tick", left - 6.dp.toPx(), y(tick.toDouble()), c.label, align = 1f)
        }
        if (target != null && target >= axis.min && target <= axis.max) {
            val ty = y(target.toDouble())
            drawLine(c.secondary, Offset(left, ty), Offset(right, ty), 1.5.dp.toPx(), pathEffect = dashed)
            label(measurer, "Ziel $target kg", left + 4.dp.toPx(), ty - 9.dp.toPx(), c.secondary)
        }
        for (p in points) drawCircle(c.primary.copy(alpha = 0.45f), 4.dp.toPx(), Offset(x(p.date), y(p.kg.toDouble())))
        if (points.size > 1) {
            val path = Path()
            points.forEachIndexed { i, p ->
                if (i in breaks) path.moveTo(x(p.date), y(p.trend)) else path.lineTo(x(p.date), y(p.trend))
            }
            drawPath(path, c.primary, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val labelY = size.height - 8.dp.toPx()
        label(measurer, Format.short(start, years), left, labelY, c.label)
        if (lastLabel != start) label(measurer, Format.short(lastLabel, years), right, labelY, c.label, align = 1f)
    }
}
