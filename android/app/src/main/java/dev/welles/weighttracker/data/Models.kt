@file:UseSerializers(LocalDateSerializer::class)

package dev.welles.weighttracker.data

import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Days are `yyyy-MM-dd` in the phone's local calendar; the app decides what "today" is. */
object LocalDateSerializer : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("LocalDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate {
        val text = decoder.decodeString()
        // As a SerializationException, a broken date becomes "Unerwartete Antwort" like any other broken answer.
        return try {
            LocalDate.parse(text)
        } catch (e: DateTimeParseException) {
            throw SerializationException("Invalid date: $text", e)
        }
    }
}

/** Server version, the Android app it brings along and whether the AI estimate is set up. */
@Serializable
data class Meta(val version: String, val commit: String? = null, val app: AppRelease? = null, val ai: Boolean = false)

@Serializable
data class AppRelease(val versionCode: Int, val versionName: String, val size: Long, val sha256: String)

@Serializable
data class Settings(val dailyCalorieGoal: Int, val targetWeightKg: Int? = null)

@Serializable
data class WeightEntry(val date: LocalDate, val kg: Int)

@Serializable
internal data class WeightBody(val kg: Int)

/** [trend]: mean of the weights of the seven days up to and including [date]. */
@Serializable
data class WeightPoint(val date: LocalDate, val kg: Int, val trend: Double)

/** Weight statistics over the days [from] … [to]; see the server's WeightStatsDto. */
@Serializable
data class WeightStats(
    val from: LocalDate,
    val to: LocalDate,
    val latest: WeightEntry? = null,
    val changeWeek: Int? = null,
    val changeMonth: Int? = null,
    val min: Int? = null,
    val max: Int? = null,
    val average: Double? = null,
    val targetKg: Int? = null,
    /** Latest minus target (positive: still above it). */
    val toTarget: Int? = null,
    val points: List<WeightPoint> = emptyList(),
)

/**
 * A dish; [healthScore] 1 (bad) … 5 (optimal), null when entered by hand. [calories] are those of the whole dish: [quantity]
 * equal pieces ("10× Plätzchen") of [unitCalories] each.
 */
@Serializable
data class Meal(
    val id: Int,
    val date: LocalDate,
    val title: String,
    val calories: Int,
    val healthScore: Int? = null,
    val healthReason: String? = null,
    /** The AI's icon (sanitised SVG, 64×64); null until the server has drawn it. */
    val icon: String? = null,
    /** No icon yet, and the server's AI is about to draw it: a placeholder breathes. */
    val iconPending: Boolean = false,
    val quantity: Int = 1,
) {
    /** Calories of one piece. */
    val unitCalories: Int get() = calories / quantity.coerceAtLeast(1)
}

/** A new or changed dish: [calories] of one piece, [quantity] (1 … [MAX_QUANTITY]) equal pieces. */
@Serializable
data class MealInput(
    val date: LocalDate,
    val title: String,
    val calories: Int,
    val healthScore: Int? = null,
    val healthReason: String? = null,
    val quantity: Int = 1,
)

/** The most pieces of one dish (server Limits.MaxQuantity). */
const val MAX_QUANTITY = 100

/** The most calories of one dish, all pieces together (server Limits.MaxCalories). */
const val MAX_CALORIES = 20_000

/** A day: its dishes in entry order, their sum against the goal, the mean score and the weight. */
@Serializable
data class Day(
    val date: LocalDate,
    val meals: List<Meal> = emptyList(),
    val totalCalories: Int,
    val averageScore: Double? = null,
    val goal: Int,
    val exceeded: Boolean,
    val weightKg: Int? = null,
)

/** A day of the calendar; only days with a dish or a weight are listed. */
@Serializable
data class CalendarDay(
    val date: LocalDate,
    val totalCalories: Int,
    val mealCount: Int,
    val averageScore: Double? = null,
    val exceeded: Boolean,
    val weightKg: Int? = null,
)

@Serializable
data class CalendarMonth(val year: Int, val month: Int, val goal: Int, val days: List<CalendarDay> = emptyList())

/** A calendar week (Monday to Sunday) for "Kalorien vs. Gewicht". */
@Serializable
data class Week(val start: LocalDate, val averageCalories: Double? = null, val daysWithMeals: Int = 0, val averageWeight: Double? = null)

/** A photo for the estimate, base64 encoded (JPEG). */
@Serializable
data class EstimateImage(val data: String)

@Serializable
data class QuestionAnswer(val question: String, val answer: String)

/**
 * What the AI estimates from. The server keeps no state: a second round repeats description and images and adds the
 * answers or a correction together with the [previous] proposal.
 */
@Serializable
data class EstimateRequest(
    val description: String? = null,
    val images: List<EstimateImage>? = null,
    val answers: List<QuestionAnswer>? = null,
    val previous: Estimate? = null,
    val correction: String? = null,
)

/**
 * The AI's proposal; [questions] (0–2) would improve it noticeably. [calories] are those of the whole dish: [quantity]
 * equal pieces ("10 Plätzchen") of [unitCalories] each.
 */
@Serializable
data class Estimate(
    val questions: List<String> = emptyList(),
    val title: String,
    val calories: Int,
    val healthScore: Int,
    val healthReason: String,
    val basis: String = "",
    val quantity: Int = 1,
) {
    /** Calories of one piece. */
    val unitCalories: Int get() = calories / quantity.coerceAtLeast(1)
}
