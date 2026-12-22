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
 * A dish; [healthScore] 1 (bad) … 5 (optimal), null when entered by hand. [calories] are those of the whole dish, its
 * [quantity] in [unit] ("0,5 l Mezzo Mix"; no unit = pieces, "10× Plätzchen").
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
    val quantity: Double = 1.0,
    val unit: String? = null,
)

/** A new or changed dish: [calories] of the whole dish, its [quantity] (more than 0, at most [MAX_QUANTITY]) in [unit] (null = pieces). */
@Serializable
data class MealInput(
    val date: LocalDate,
    val title: String,
    val calories: Int,
    val healthScore: Int? = null,
    val healthReason: String? = null,
    val quantity: Double = 1.0,
    val unit: String? = null,
)

/** The largest amount of a dish (server Limits.MaxQuantity). */
const val MAX_QUANTITY = 10_000.0

/** The longest unit (server Limits.UnitLength). */
const val UNIT_LENGTH = 20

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
 * answers or a correction together with the [previous] proposal as edited (without the dishes removed) and the titles
 * of the [removed] ones, so that the AI does not bring them back.
 */
@Serializable
data class EstimateRequest(
    val description: String? = null,
    val images: List<EstimateImage>? = null,
    val answers: List<QuestionAnswer>? = null,
    val previous: Estimate? = null,
    val correction: String? = null,
    val removed: List<String>? = null,
)

/**
 * The AI's proposal: one or more [items], each saved as a dish of its own (a cheese and a ham sandwich are two, so that a
 * second cheese sandwich is one more of it); [questions] (0–2, about all of them) would improve it noticeably.
 */
@Serializable
data class Estimate(
    val questions: List<String> = emptyList(),
    val items: List<EstimateItem>,
)

/** A dish of a proposal: [calories] of the whole dish, its [quantity] in [unit] (null = pieces). */
@Serializable
data class EstimateItem(
    val title: String,
    val calories: Int,
    val healthScore: Int,
    val healthReason: String,
    val basis: String = "",
    val quantity: Double = 1.0,
    val unit: String? = null,
)

/** Removed dishes named to the AI at most; they add up over the rounds (server EstimateValidation.MaxRemoved). */
const val MAX_REMOVED = 20
