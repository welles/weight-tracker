package dev.welles.weighttracker.weight

import dev.welles.weighttracker.data.WeightPoint
import java.time.temporal.ChronoUnit
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** The trend is the mean of seven days; where more than that has no weight, its line is interrupted. */
const val TREND_DAYS = 7

/** A value axis: [min] … [max] with about four whole-numbered [ticks]. */
data class Axis(val min: Double, val max: Double, val ticks: List<Int>)

/** The weight axis: one kg of room around the values, steps of at least 1 kg. */
fun weightAxis(values: List<Double>): Axis {
    val min = floor(values.min()) - 1
    val max = ceil(values.max()) + 1
    val step = max(1, ceil((max - min) / 4).toInt())
    val ticks = generateSequence((ceil(min / step) * step).toInt()) { it + step }.takeWhile { it <= max }.toList()
    return Axis(min, max, ticks)
}

/** The calories axis from 0: steps of 500, 1000 or 2000 kcal, a little room above the highest bar or the goal. */
fun caloriesAxis(highest: Double, goal: Int): Axis {
    val top = max(goal.toDouble(), highest)
    val step = if (top <= 2000) 500 else if (top <= 4000) 1000 else 2000
    val max = ceil(top * 1.05 / step) * step
    return Axis(0.0, max, generateSequence(0) { it + step }.takeWhile { it <= max }.toList())
}

/** The target only widens the axis when it is near the data; a far-away one would flatten the line. */
fun weightValues(points: List<WeightPoint>, target: Int?): List<Double> {
    val values = points.map { it.kg.toDouble() }
    return if (target != null && target >= values.min() - 3 && target <= values.max() + 3) values + target.toDouble() else values
}

/** Indices where the trend line starts anew: the first point and every one after a gap of more than a week. */
fun trendBreaks(points: List<WeightPoint>): Set<Int> =
    points.indices.filter { i -> i == 0 || ChronoUnit.DAYS.between(points[i - 1].date, points[i].date) > TREND_DAYS }.toSet()
