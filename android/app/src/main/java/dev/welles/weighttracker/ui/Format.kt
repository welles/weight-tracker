package dev.welles.weighttracker.ui

import dev.welles.weighttracker.data.WeightEntry
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** German formatting like the web app's (fixed names: Java's own differ from .NET's, e.g. "Mo." instead of "Mo"). */
object Format {
    private val weekdaysShort = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")
    private val weekdays = listOf("Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag")
    private val monthsShort = listOf("Jan.", "Feb.", "März", "Apr.", "Mai", "Juni", "Juli", "Aug.", "Sept.", "Okt.", "Nov.", "Dez.")
    private val months = listOf(
        "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember",
    )

    /** The calendar's column heads, Monday first. */
    val weekdayHeads: List<String> get() = weekdaysShort

    /** "Mo, 8. Dez.", with the year if it is not the one of [today]: "Mo, 8. Dez. 2025". */
    fun day(d: LocalDate, today: LocalDate): String {
        val text = "${weekdaysShort[d.dayOfWeek.value - 1]}, ${d.dayOfMonth}. ${monthsShort[d.monthValue - 1]}"
        return if (d.year == today.year) text else "$text ${d.year}"
    }

    /** "Heute", "Gestern" or [day]. */
    fun relativeDay(d: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(d, today)) {
        0L -> "Heute"
        1L -> "Gestern"
        else -> day(d, today)
    }

    /** "Montag, 8. Dezember 2026" */
    fun long(d: LocalDate): String = "${weekdays[d.dayOfWeek.value - 1]}, ${d.dayOfMonth}. ${months[d.monthValue - 1]} ${d.year}"

    /** "0,5", "10", "0,125": an amount without trailing zeros. */
    fun amount(quantity: Double): String = quantity.plain().replace('.', ',')

    /**
     * "85 kcal je Stück", "420 kcal je l": calories per unit. A unit written out ("Scheiben", "Packungen") would often be
     * in the plural, so it is "je Einheit" then; abbreviations (l, g, ml, EL) read right.
     */
    fun perUnit(rate: Double, unit: String?): String {
        val kcal = if (rate < 10) decimal(rate) else number(rate.roundToInt())
        val per = when {
            unit.isNullOrBlank() -> "Stück"
            unit.trim().length <= 3 -> unit.trim()
            else -> "Einheit"
        }
        return "$kcal kcal je $per"
    }

    /** "0,5 l Mezzo Mix", "10× Plätzchen", "Cappuccino": the title with the amount in front (as the web app). */
    fun label(quantity: Double, unit: String?, title: String): String = when {
        !unit.isNullOrBlank() -> "${amount(quantity)} ${unit.trim()} $title"
        quantity == 1.0 -> title
        else -> "${amount(quantity)}× $title"
    }

    /** "Dezember 2026" */
    fun month(year: Int, month: Int): String = "${months[month - 1]} $year"

    /** "8.12.", with the year "8.12.26". */
    fun short(d: LocalDate, year: Boolean = false): String =
        if (year) "${d.dayOfMonth}.${d.monthValue}.${"%02d".format(d.year % 100)}" else "${d.dayOfMonth}.${d.monthValue}."

    /** "1.234" */
    fun number(value: Int): String = String.format(Locale.GERMANY, "%,d", value)

    /** "81,4"; rounded half away from zero like .NET. */
    fun decimal(value: Double, decimals: Int = 1): String = String.format(Locale.GERMANY, "%,.${decimals}f", value)

    /** "+2 kg", "−1 kg", "±0 kg" */
    fun delta(kg: Int, unit: String = "kg"): String = when {
        kg > 0 -> "+$kg $unit"
        kg < 0 -> "−${-kg} $unit"
        else -> "±0 $unit"
    }

    /** What is left of the day's goal: "noch 600 kcal" or, when exceeded, "250 kcal über dem Ziel". */
    fun remaining(total: Int, goal: Int): String =
        if (total > goal) "${number(total - goal)} kcal über dem Ziel" else "noch ${number(goal - total)} kcal"

    /** The target figure: "noch 5 kg", "erreicht", "2 kg darunter". */
    fun toTarget(toTarget: Int): String = when {
        toTarget == 0 -> "erreicht"
        toTarget > 0 -> "noch $toTarget kg"
        else -> "${-toTarget} kg darunter"
    }
}

/** The smiley of a score or a day's mean: 1 … 5, rounded half away from zero like the web app. */
fun smileyLevel(score: Double): Int = floor(score + 0.5).toInt().coerceIn(1, 5)

/** How a weight change relates to the target. */
enum class Trend { Good, Bad, Neutral }

/**
 * A change that brought the weight closer to the target is good, one that moved it away bad; without a target or
 * change neutral.
 */
fun changeTrend(delta: Int?, latestKg: Int?, targetKg: Int?): Trend {
    if (delta == null || delta == 0 || latestKg == null || targetKg == null) return Trend.Neutral
    val now = abs(latestKg - targetKg)
    val before = abs(latestKg - delta - targetKg)
    return when {
        now < before -> Trend.Good
        now > before -> Trend.Bad
        else -> Trend.Neutral
    }
}

/** More than this away from the last weight is asked about before saving (a typo like 805 for 80,5). */
const val PLAUSIBLE_CHANGE_KG = 15

/**
 * The weight to compare a new entry with: the latest one unless it is the entry's own day, then the day's existing
 * value. Null if there is nothing to compare.
 */
fun plausibilityReference(latest: WeightEntry?, entryDate: LocalDate, existingKg: Int?): Int? =
    if (latest != null && latest.date != entryDate) latest.kg else existingKg

fun needsConfirmation(kg: Int, reference: Int?): Boolean = reference != null && abs(kg - reference) > PLAUSIBLE_CHANGE_KG

/** The Monday of [d]'s week. */
fun mondayOf(d: LocalDate): LocalDate = d.minusDays((d.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())

/** Calendar weeks of the "Kalorien vs. Gewicht" chart for a weight range: "all" shows the last year. */
fun weekCount(days: Int): Int = if (days in 1..<365) (days + 6) / 7 else 52

/** A whole number typed into a field: digits only, else null. */
fun parseWhole(text: String): Int? = text.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it.length <= 6 }?.toInt()
