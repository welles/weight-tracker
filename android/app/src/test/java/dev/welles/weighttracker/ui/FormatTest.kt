package dev.welles.weighttracker.ui

import dev.welles.weighttracker.data.WeightEntry
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {
    private val today = LocalDate.of(2026, 12, 8)

    @Test
    fun formatsDaysLikeTheWebApp() {
        assertEquals("Di, 8. Dez.", Format.day(today, today))
        assertEquals("Mo, 1. Dez. 2025", Format.day(LocalDate.of(2025, 12, 1), today))
        assertEquals("Do, 5. März", Format.day(LocalDate.of(2026, 3, 5), today))
        assertEquals("Heute", Format.relativeDay(today, today))
        assertEquals("Gestern", Format.relativeDay(today.minusDays(1), today))
        assertEquals("So, 6. Dez.", Format.relativeDay(today.minusDays(2), today))
        assertEquals("Dienstag, 8. Dezember 2026", Format.long(today))
        assertEquals("Dezember 2026", Format.month(2026, 12))
        assertEquals("8.12.", Format.short(today))
        assertEquals("8.12.26", Format.short(today, year = true))
        assertEquals("1.1.05", Format.short(LocalDate.of(2005, 1, 1), year = true))
    }

    @Test
    fun putsTheAmountBeforeTheTitle() {
        assertEquals("10× Plätzchen", Format.label(10.0, null, "Plätzchen"))
        assertEquals("0,5 l Mezzo Mix", Format.label(0.5, " l ", "Mezzo Mix"))
        assertEquals("1 Packung Gummibärchen", Format.label(1.0, "Packung", "Gummibärchen"))
        assertEquals("Cappuccino", Format.label(1.0, "", "Cappuccino"))
        assertEquals("0,125", Format.amount(0.125))
        assertEquals("200", Format.amount(200.0))
    }

    @Test
    fun namesTheUnitOfTheRateOnlyWhereItReadsRight() {
        assertEquals("85 kcal je Stück", Format.perUnit(85.0, null))
        assertEquals("420 kcal je l", Format.perUnit(420.0, " l "))
        assertEquals("3,5 kcal je g", Format.perUnit(3.5, "g"))
        assertEquals("105 kcal je Einheit", Format.perUnit(105.0, "Scheiben"))
    }

    @Test
    fun formatsNumbersInGerman() {
        assertEquals("1.234", Format.number(1234))
        assertEquals("80", Format.number(80))
        assertEquals("81,4", Format.decimal(81.43))
        assertEquals("+2 kg", Format.delta(2))
        assertEquals("−1 kg", Format.delta(-1))
        assertEquals("±0 kg", Format.delta(0))
    }

    @Test
    fun saysWhatIsLeftOfTheGoal() {
        assertEquals("noch 600 kcal", Format.remaining(1400, 2000))
        assertEquals("noch 0 kcal", Format.remaining(2000, 2000))
        assertEquals("1.250 kcal über dem Ziel", Format.remaining(3250, 2000))
        assertEquals("noch 5 kg", Format.toTarget(5))
        assertEquals("erreicht", Format.toTarget(0))
        assertEquals("2 kg darunter", Format.toTarget(-2))
    }

    @Test
    fun roundsScoresToSmileysHalfAwayFromZero() {
        assertEquals(1, smileyLevel(1.0))
        assertEquals(3, smileyLevel(2.5))
        assertEquals(2, smileyLevel(2.49))
        assertEquals(5, smileyLevel(4.5))
        assertEquals(5, smileyLevel(7.0))
        assertEquals(1, smileyLevel(0.0))
    }

    @Test
    fun judgesChangesByTheTarget() {
        // Losing towards a lower target is good, gaining bad.
        assertEquals(Trend.Good, changeTrend(-2, 80, 75))
        assertEquals(Trend.Bad, changeTrend(2, 80, 75))
        // Gaining towards a higher target is good.
        assertEquals(Trend.Good, changeTrend(1, 60, 65))
        assertEquals(Trend.Neutral, changeTrend(-2, 80, null))
        assertEquals(Trend.Neutral, changeTrend(0, 80, 75))
        assertEquals(Trend.Neutral, changeTrend(null, 80, 75))
        // Crossing the target to the same distance.
        assertEquals(Trend.Neutral, changeTrend(-2, 74, 75))
    }

    @Test
    fun asksBeforeABigJump() {
        val latest = WeightEntry(today.minusDays(1), 80)
        assertEquals(80, plausibilityReference(latest, today, null))
        // Re-entering the latest day compares with its own value.
        assertEquals(81, plausibilityReference(latest, latest.date, 81))
        assertNull(plausibilityReference(null, today, null))
        assertTrue(needsConfirmation(805, 80))
        assertTrue(needsConfirmation(64, 80))
        assertFalse(needsConfirmation(95, 80))
        assertFalse(needsConfirmation(805, null))
    }

    @Test
    fun readsWholeNumbersOnly() {
        assertEquals(82, parseWhole(" 82 "))
        assertNull(parseWhole("82,5"))
        assertNull(parseWhole(""))
        assertNull(parseWhole("-3"))
        assertNull(parseWhole("1234567"))
    }

    @Test
    fun colorsTheDayByTheGoal() {
        assertEquals(CalorieLevel.Green, calorieLevel(0, 1500))
        assertEquals(CalorieLevel.Green, calorieLevel(1500, 1500))
        assertEquals(CalorieLevel.Yellow, calorieLevel(1501, 1500))
        assertEquals(CalorieLevel.Yellow, calorieLevel(2000, 1500))
        assertEquals(CalorieLevel.Red, calorieLevel(2001, 1500))
    }
}
