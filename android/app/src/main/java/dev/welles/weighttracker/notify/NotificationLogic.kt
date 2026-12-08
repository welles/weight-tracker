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

/** The next local midnight after [after] (the start of the next day, also where midnight falls into a DST gap). */
fun nextMidnight(after: Instant, zone: ZoneId): ZonedDateTime = LocalDate.ofInstant(after, zone).plusDays(1).atStartOfDay(zone)

/** From here on, the alarm is set at the target itself. */
private val FINAL_STEP = Duration.ofMinutes(2)

/** A wake-up this close before the target counts as the target. */
private val DUE_MARGIN = Duration.ofMinutes(1)

/**
 * When to set the next alarm on the way to [target].
 *
 * Exact alarms need SCHEDULE_EXACT_ALARM (the user has to grant it) or USE_EXACT_ALARM (meant for alarm clocks and
 * calendars). WorkManager and plain `setWindow` alarms are deferred by Doze, which in the morning after a night on
 * the nightstand can mean an hour. `setAndAllowWhileIdle` fires in Doze, but inexactly: Android delivers it up to 75 %
 * of the time left later (AlarmManagerService's heuristic window). So the alarm is set where even the latest delivery
 * is not after the target, at `now + left / 1.75`, and from there again, until less than two minutes are left; then at
 * the target itself, which is at most 90 s late. A day takes about eight silent wake-ups, each a few milliseconds.
 */
fun nextWakeUp(now: Instant, target: Instant): Instant {
    val left = Duration.between(now, target)
    if (left <= FINAL_STEP) return target
    return now.plusMillis((left.toMillis() / 1.75).toLong())
}

/** Whether an alarm firing [now] is (about) at [target] rather than a step on the way. */
fun isDue(now: Instant, target: Instant): Boolean = !now.isBefore(target.minus(DUE_MARGIN))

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
