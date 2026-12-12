package dev.welles.weighttracker.notify

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationLogicTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(text: String): Instant = LocalDateTime.parse(text).atZone(berlin).toInstant()

    private fun next(after: String, time: LocalTime = DEFAULT_REMINDER_TIME): ZonedDateTime = nextOccurrence(at(after), time, berlin)

    @Test
    fun nextOccurrenceIsTodayBeforeTheTimeAndTomorrowAfterIt() {
        assertEquals(LocalDateTime.parse("2026-12-08T07:30"), next("2026-12-08T06:00").toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-12-09T07:30"), next("2026-12-08T07:30").toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-12-09T07:30"), next("2026-12-08T22:00").toLocalDateTime())
    }

    @Test
    fun nextOccurrenceKeepsTheLocalTimeAcrossDstChanges() {
        // Spring forward (29 March 2026, 02:00 → 03:00): the day has 23 hours, the reminder stays at 07:30.
        val spring = next("2026-03-28T08:00")
        assertEquals(LocalDateTime.parse("2026-03-29T07:30"), spring.toLocalDateTime())
        assertEquals(Duration.ofHours(23).minusMinutes(30), Duration.between(at("2026-03-28T08:00"), spring.toInstant()))
        // Fall back (25 October 2026, 03:00 → 02:00): 25 hours.
        val fall = next("2026-10-24T08:00")
        assertEquals(LocalDateTime.parse("2026-10-25T07:30"), fall.toLocalDateTime())
        assertEquals(Duration.ofHours(24).minusMinutes(30).plusHours(1), Duration.between(at("2026-10-24T08:00"), fall.toInstant()))
    }

    @Test
    fun nextOccurrenceInTheDstGapOrOverlapFiresOnceThatDay() {
        val gap = next("2026-03-28T08:00", LocalTime.of(2, 30))
        assertEquals(LocalDateTime.parse("2026-03-29T03:30"), gap.toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-03-30T02:30"), nextOccurrence(gap.toInstant(), LocalTime.of(2, 30), berlin).toLocalDateTime())

        val overlap = next("2026-10-24T08:00", LocalTime.of(2, 30))
        assertEquals(LocalDateTime.parse("2026-10-25T02:30"), overlap.toLocalDateTime())
        // The earlier of the two 02:30; the later one does not fire again.
        val after = nextOccurrence(overlap.toInstant(), LocalTime.of(2, 30), berlin)
        assertEquals(LocalDateTime.parse("2026-10-26T02:30"), after.toLocalDateTime())
    }

    @Test
    fun nextMidnightIsTheStartOfTheNextDay() {
        assertEquals(at("2026-12-09T00:00"), nextMidnight(at("2026-12-08T23:59:59"), berlin).toInstant())
        assertEquals(at("2026-12-10T00:00"), nextMidnight(at("2026-12-09T00:00"), berlin).toInstant())
        // Midnight in a DST gap (Santiago, 6 September 2026): the day starts at 01:00.
        val santiago = ZoneId.of("America/Santiago")
        val start = nextMidnight(LocalDateTime.parse("2026-09-05T12:00").atZone(santiago).toInstant(), santiago)
        assertEquals(LocalDateTime.parse("2026-09-06T01:00"), start.toLocalDateTime())
    }

    @Test
    fun aMissedReminderIsCaughtUpOnItsDayOnly() {
        fun missed(now: String, handled: LocalDate? = null, time: LocalTime = DEFAULT_REMINDER_TIME) =
            missedReminder(LocalDateTime.parse(now).atZone(berlin), time, handled)
        val today = LocalDate.of(2026, 12, 8)
        assertFalse(missed("2026-12-08T07:29"))
        assertTrue(missed("2026-12-08T07:30"))
        assertTrue(missed("2026-12-08T11:29"))
        assertFalse(missed("2026-12-08T11:30"))
        assertFalse(missed("2026-12-08T09:00", handled = today))
        assertTrue(missed("2026-12-08T09:00", handled = today.minusDays(1)))
        // A late reminder is not caught up after midnight.
        assertTrue(missed("2026-12-08T23:30", time = LocalTime.of(22, 0)))
        assertFalse(missed("2026-12-09T01:00", time = LocalTime.of(22, 0)))
    }

    @Test
    fun formatsTheCaloriesOfTheDay() {
        assertEquals("1.240 / 1.500 kcal · noch 260", caloriesText(1240, 1500))
        assertEquals("1.500 / 1.500 kcal · noch 0", caloriesText(1500, 1500))
        assertEquals("1.720 / 1.500 kcal · 220 zu viel", caloriesText(1720, 1500))
        assertEquals("0 / 2.000 kcal · noch 2.000", caloriesText(0, 2000))
        assertEquals("3.700 / 1.500 kcal · 2.200 zu viel", caloriesText(3700, 1500))
    }

    @Test
    fun gaugeStandsAtTheShareOfTheGoalAndStopsAtItsEnd() {
        assertEquals(GaugeLevel(0f, over = false), gaugeLevel(0, 2000))
        assertEquals(GaugeLevel(0.5f, over = false), gaugeLevel(1000, 2000))
        assertEquals(GaugeLevel(1f, over = false), gaugeLevel(2000, 2000))
        assertEquals(GaugeLevel(1f, over = true), gaugeLevel(2001, 2000))
        assertEquals(GaugeLevel(1f, over = true), gaugeLevel(9000, 2000))
        assertEquals(GaugeLevel(0f, over = false), gaugeLevel(0, 0))
        assertEquals(GaugeLevel(1f, over = true), gaugeLevel(300, 0))
    }

    @Test
    fun gaugeTurnsAmberNearTheGoalAndRedBeyondIt() {
        assertEquals(GaugeZone.Fine, gaugeLevel(0, 2000).zone)
        assertEquals(GaugeZone.Fine, gaugeLevel(1599, 2000).zone)
        assertEquals(GaugeZone.Near, gaugeLevel(1600, 2000).zone)
        assertEquals(GaugeZone.Near, gaugeLevel(2000, 2000).zone)
        assertEquals(GaugeZone.Over, gaugeLevel(2001, 2000).zone)
        assertEquals(GaugeZone.Over, gaugeLevel(300, 0).zone)
    }

    @Test
    fun acceptsWholeKilos() {
        assertEquals(WeightInput.Valid(78), parseWeightInput("78"))
        assertEquals(WeightInput.Valid(78), parseWeightInput(" 78 kg "))
        assertEquals(WeightInput.Valid(102), parseWeightInput("102KG"))
        assertEquals(WeightInput.Valid(20), parseWeightInput("20"))
        assertEquals(WeightInput.Valid(400), parseWeightInput("400"))
    }

    @Test
    fun refusesAnythingElse() {
        assertEquals(WeightInput.Invalid("Bitte ein Gewicht eingeben."), parseWeightInput(null))
        assertEquals(WeightInput.Invalid("Bitte ein Gewicht eingeben."), parseWeightInput("  "))
        assertEquals(WeightInput.Invalid("Bitte das Gewicht in ganzen Kilo eingeben, z. B. 78."), parseWeightInput("78,4"))
        assertEquals(WeightInput.Invalid("Bitte das Gewicht in ganzen Kilo eingeben, z. B. 78."), parseWeightInput("78.5 kg"))
        val noNumber = WeightInput.Invalid("Bitte das Gewicht als Zahl in Kilo eingeben, z. B. 78.")
        assertEquals(noNumber, parseWeightInput("achtzig"))
        assertEquals(noNumber, parseWeightInput("-78"))
        assertEquals(noNumber, parseWeightInput("99999"))
        val range = WeightInput.Invalid("Das Gewicht muss zwischen 20 und 400 kg liegen.")
        assertEquals(range, parseWeightInput("19"))
        assertEquals(range, parseWeightInput("401"))
        assertEquals(range, parseWeightInput("0"))
    }

    @Test
    fun nextMealTimeIsTheEarliestOfAllTimes() {
        val times = DEFAULT_MEAL_TIMES
        assertEquals(LocalDateTime.parse("2026-12-08T08:00"), nextOccurrence(at("2026-12-08T06:00"), times, berlin)?.toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-12-08T13:00"), nextOccurrence(at("2026-12-08T08:00"), times, berlin)?.toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-12-08T20:00"), nextOccurrence(at("2026-12-08T13:30"), times, berlin)?.toLocalDateTime())
        assertEquals(LocalDateTime.parse("2026-12-09T08:00"), nextOccurrence(at("2026-12-08T20:00"), times, berlin)?.toLocalDateTime())
        assertEquals(null, nextOccurrence(at("2026-12-08T06:00"), emptyList(), berlin))
    }

    @Test
    fun mealTimesRoundTripSortedAndOnce() {
        val times = listOf(LocalTime.of(20, 0), LocalTime.of(8, 0), LocalTime.of(13, 15), LocalTime.of(8, 0, 30))
        assertEquals("480,795,1200", mealTimesText(times))
        assertEquals(listOf(LocalTime.of(8, 0), LocalTime.of(13, 15), LocalTime.of(20, 0)), parseMealTimes("480,795,1200"))
        assertEquals(DEFAULT_MEAL_TIMES, parseMealTimes(mealTimesText(DEFAULT_MEAL_TIMES)))
    }

    @Test
    fun anEmptyMealTimeListStaysEmpty() {
        assertEquals("", mealTimesText(emptyList()))
        assertEquals(emptyList<LocalTime>(), parseMealTimes(""))
        assertEquals(listOf(LocalTime.of(0, 0)), parseMealTimes("x,0,1440,-5"))
    }
}
