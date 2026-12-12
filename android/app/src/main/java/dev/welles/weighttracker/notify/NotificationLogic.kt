package dev.welles.weighttracker.notify

import dev.welles.weighttracker.ui.Format
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The reminder's default time. */
val DEFAULT_REMINDER_TIME: LocalTime = LocalTime.of(7, 30)

/** The weights the server accepts (its Limits.MinKg/MaxKg); it checks them itself, this only spares a round trip. */
val WEIGHT_RANGE = 20..400

/**
 * The first moment at the local [time] strictly after [after]. A time in a DST gap moves on by the gap's length (02:30
 * on the spring-forward day becomes 03:30), one in the overlap takes the earlier offset: once a day either way.
 */
fun nextOccurrence(after: Instant, time: LocalTime, zone: ZoneId): ZonedDateTime {
    var date = LocalDate.ofInstant(after, zone)
    while (true) {
        val at = ZonedDateTime.of(date, time, zone)
        if (at.toInstant().isAfter(after)) return at
        date = date.plusDays(1)
    }
}

/** The meal reminders' default times. */
val DEFAULT_MEAL_TIMES: List<LocalTime> = listOf(LocalTime.of(8, 0), LocalTime.of(13, 0), LocalTime.of(20, 0))

/** The first moment at any of the local [times] strictly after [after]; null without times. */
fun nextOccurrence(after: Instant, times: Collection<LocalTime>, zone: ZoneId): ZonedDateTime? =
    times.map { nextOccurrence(after, it, zone) }.minByOrNull { it.toInstant() }

/** Whole minutes, each once, in the order of the day. */
fun normalizeTimes(times: Collection<LocalTime>): List<LocalTime> = times.map { it.withSecond(0).withNano(0) }.distinct().sorted()

/** The stored form of [times]: minutes of the day, "480,780,1200"; an empty list is "". */
fun mealTimesText(times: Collection<LocalTime>): String = normalizeTimes(times).joinToString(",") { (it.hour * 60 + it.minute).toString() }

/** The times of [mealTimesText]; anything unreadable is left out. */
fun parseMealTimes(text: String): List<LocalTime> = normalizeTimes(
    text.split(',').mapNotNull { part -> part.trim().toIntOrNull()?.takeIf { it in 0 until 24 * 60 }?.let { LocalTime.of(it / 60, it % 60) } },
)

/** The next local midnight after [after] (the start of the next day, also where midnight falls into a DST gap). */
fun nextMidnight(after: Instant, zone: ZoneId): ZonedDateTime = LocalDate.ofInstant(after, zone).plusDays(1).atStartOfDay(zone)

/** How long after its time a missed reminder (phone off, app force-stopped) is still caught up, on the same day. */
val CATCH_UP_WINDOW: Duration = Duration.ofHours(4)

/**
 * Whether the reminder of [now]'s day was missed and is still worth showing: its time has passed, less than
 * [CATCH_UP_WINDOW] ago and on the same day, and it was not [handled] today.
 */
fun missedReminder(now: ZonedDateTime, time: LocalTime, handled: LocalDate?): Boolean {
    val today = now.toLocalDate()
    if (handled == today) return false
    val due = ZonedDateTime.of(today, time, now.zone)
    return !now.isBefore(due) && now.isBefore(due.plus(CATCH_UP_WINDOW))
}

/** "1.240 / 1.500 kcal · noch 260" or, over the goal, "1.720 / 1.500 kcal · 220 zu viel". */
fun caloriesText(total: Int, goal: Int): String {
    val rest = if (total > goal) "${Format.number(total - goal)} zu viel" else "noch ${Format.number(goal - total)}"
    return "${Format.number(total)} / ${Format.number(goal)} kcal · $rest"
}

/** A weight typed into the notification. */
sealed interface WeightInput {
    data class Valid(val kg: Int) : WeightInput
    data class Invalid(val message: String) : WeightInput
}

/** Whole kilos, optionally with "kg": "78", " 78 kg ". Decimals and anything out of [WEIGHT_RANGE] are refused. */
fun parseWeightInput(text: CharSequence?): WeightInput {
    val trimmed = text?.toString()?.trim().orEmpty()
    val value = (if (trimmed.endsWith("kg", ignoreCase = true)) trimmed.dropLast(2) else trimmed).trim()
    if (value.isEmpty()) return WeightInput.Invalid("Bitte ein Gewicht eingeben.")
    if (value.matches(Regex("""\d+[.,]\d*"""))) return WeightInput.Invalid("Bitte das Gewicht in ganzen Kilo eingeben, z. B. 78.")
    val kg = value.takeIf { it.length <= 4 && it.all(Char::isDigit) }?.toInt()
        ?: return WeightInput.Invalid("Bitte das Gewicht als Zahl in Kilo eingeben, z. B. 78.")
    if (kg !in WEIGHT_RANGE) return WeightInput.Invalid("Das Gewicht muss zwischen ${WEIGHT_RANGE.first} und ${WEIGHT_RANGE.last} kg liegen.")
    return WeightInput.Valid(kg)
}

/** How far the calories gauge stands: [fraction] of the goal (0..1, held at the end beyond it) and whether it is [over]. */
data class GaugeLevel(val fraction: Float, val over: Boolean) {
    /** Green with room to spare, amber from [NEAR_GOAL] of the goal on, red beyond it. */
    val zone: GaugeZone get() = when {
        over -> GaugeZone.Over
        fraction >= NEAR_GOAL -> GaugeZone.Near
        else -> GaugeZone.Fine
    }
}

enum class GaugeZone { Fine, Near, Over }

/** The share of the goal from which the gauge turns amber. */
const val NEAR_GOAL = 0.8f

/** The gauge of [total] against [goal]; without a goal anything eaten counts as over it. */
fun gaugeLevel(total: Int, goal: Int): GaugeLevel {
    if (goal <= 0) return GaugeLevel(if (total > 0) 1f else 0f, over = total > 0)
    return GaugeLevel((total.toFloat() / goal).coerceIn(0f, 1f), over = total > goal)
}
