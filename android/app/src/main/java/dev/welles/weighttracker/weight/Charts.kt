package dev.welles.weighttracker.weight

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import dev.welles.weighttracker.data.Week
import dev.welles.weighttracker.data.WeightPoint
import dev.welles.weighttracker.ui.Format
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

private class ChartColors(val grid: Color, val label: Color, val primary: Color, val secondary: Color, val error: Color)

@Composable
private fun chartColors() = MaterialTheme.colorScheme.let {
    ChartColors(it.outlineVariant, it.onSurfaceVariant, it.primary, it.secondary, it.error)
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

/**
 * Calories vs. weight per calendar week: bars of the mean calories per day (left axis, red above the goal, the goal
 * dashed), the mean weight as a line (right axis).
 */
@Composable
fun WeeksChart(weeks: List<Week>, goal: Int, modifier: Modifier = Modifier) {
    if (weeks.all { it.averageCalories == null && it.averageWeight == null }) return Empty()
    val measurer = rememberTextMeasurer()
    val c = chartColors()
    val kcal = caloriesAxis(weeks.maxOf { it.averageCalories ?: 0.0 }, goal)
    val weights = weeks.mapIndexedNotNull { i, w -> w.averageWeight?.let { i to it } }
    val kg = if (weights.isEmpty()) null else weightAxis(weights.map { it.second })
    val years = weeks.first().start.year != weeks.last().start.year
    Canvas(modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = "Kalorien und Gewicht je Woche" }) {
        val left = 40.dp.toPx()
        val right = size.width - 28.dp.toPx()
        val top = 10.dp.toPx()
        val bottom = size.height - 22.dp.toPx()
        val slot = (right - left) / weeks.size
        val bar = max(2f, slot * 0.6f)
        fun xCenter(i: Int) = left + slot * (i + 0.5f)
        fun yKcal(v: Double) = (top + (kcal.max - v) * (bottom - top) / kcal.max).toFloat()

        for (tick in kcal.ticks) {
            drawLine(c.grid, Offset(left, yKcal(tick.toDouble())), Offset(right, yKcal(tick.toDouble())), 1.dp.toPx())
            label(measurer, Format.number(tick), left - 6.dp.toPx(), yKcal(tick.toDouble()), c.label, align = 1f)
        }
        weeks.forEachIndexed { i, w ->
            val v = w.averageCalories ?: return@forEachIndexed
            val color = if (v > goal) c.error.copy(alpha = 0.6f) else c.primary.copy(alpha = 0.55f)
            drawRoundRect(
                color, Offset(xCenter(i) - bar / 2, yKcal(v)), Size(bar, yKcal(0.0) - yKcal(v)), CornerRadius(2.dp.toPx()),
            )
        }
        drawLine(c.secondary, Offset(left, yKcal(goal.toDouble())), Offset(right, yKcal(goal.toDouble())), 1.5.dp.toPx(), pathEffect = dashed)
        if (kg != null) {
            fun yKg(v: Double) = (top + (kg.max - v) * (bottom - top) / (kg.max - kg.min)).toFloat()
            for (tick in kg.ticks) label(measurer, "$tick", right + 6.dp.toPx(), yKg(tick.toDouble()), c.secondary)
            val path = Path()
            weights.forEachIndexed { n, (i, v) -> if (n == 0) path.moveTo(xCenter(i), yKg(v)) else path.lineTo(xCenter(i), yKg(v)) }
            drawPath(path, c.secondary, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            for ((i, v) in weights) drawCircle(c.secondary, 4.dp.toPx(), Offset(xCenter(i), yKg(v)))
        }
        val labelY = size.height - 8.dp.toPx()
        label(measurer, Format.short(weeks.first().start, years), left, labelY, c.label)
        label(measurer, Format.short(weeks.last().start, years), right, labelY, c.label, align = 1f)
    }
}
