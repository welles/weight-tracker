package dev.welles.weighttracker.notify

import java.time.Duration
import java.time.Instant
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
    fun wakeUpsApproachTheTargetSoThatEvenTheLatestDeliveryIsInTime() {
        val target = at("2026-12-09T07:30")
        var now = at("2026-12-08T07:30")
        var steps = 0
        while (!isDue(now, target)) {
            val wake = nextWakeUp(now, target)
            assertTrue(wake.isAfter(now))
            assertFalse(wake.isAfter(target))
            // Latest delivery of an inexact alarm: 75 % of the time to it later.
            val latest = wake.plusMillis((Duration.between(now, wake).toMillis() * 0.75).toLong())
            assertFalse("step $steps", latest.isAfter(target.plusSeconds(90)))
            now = latest
            steps++
        }
        assertTrue("$steps steps", steps in 1..12)
    }

    @Test
    fun theLastStepIsTheTargetItself() {
        val target = at("2026-12-08T07:30")
        assertEquals(target, nextWakeUp(at("2026-12-08T07:28:30"), target))
        assertEquals(target, nextWakeUp(at("2026-12-08T07:31"), target))
        assertTrue(isDue(at("2026-12-08T07:29:30"), target))
        assertFalse(isDue(at("2026-12-08T07:28"), target))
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
}
