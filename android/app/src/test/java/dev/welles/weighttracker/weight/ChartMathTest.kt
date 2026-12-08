package dev.welles.weighttracker.weight

import dev.welles.weighttracker.data.WeightPoint
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ChartMathTest {
    private fun point(day: Int, kg: Int) = WeightPoint(LocalDate.of(2026, 11, 1).plusDays(day.toLong()), kg, kg.toDouble())

    @Test
    fun weightAxisHasRoomAndWholeSteps() {
        val axis = weightAxis(listOf(80.0, 82.0))
        assertEquals(79.0, axis.min, 0.0)
        assertEquals(83.0, axis.max, 0.0)
        assertEquals(listOf(79, 80, 81, 82, 83), axis.ticks)
        assertEquals(listOf(70, 75, 80, 85, 90), weightAxis(listOf(71.0, 89.0)).ticks)
    }

    @Test
    fun caloriesAxisStartsAtZeroAndCoversTheGoal() {
        assertEquals(listOf(0, 500, 1000, 1500, 2000, 2500), caloriesAxis(1200.0, 2000).ticks)
        assertEquals(4000.0, caloriesAxis(3500.0, 2000).max, 0.0)
        assertEquals(6000.0, caloriesAxis(5000.0, 2000).max, 0.0)
    }

    @Test
    fun aNearTargetWidensTheAxisAFarOneDoesNot() {
        val points = listOf(point(0, 80), point(1, 82))
        assertEquals(3, weightValues(points, 78).size)
        assertEquals(2, weightValues(points, 60).size)
        assertEquals(2, weightValues(points, null).size)
    }

    @Test
    fun theTrendBreaksAfterMoreThanAWeekWithoutWeight() {
        val points = listOf(point(0, 80), point(7, 80), point(15, 81), point(16, 81))
        assertEquals(setOf(0, 2), trendBreaks(points))
    }
}
