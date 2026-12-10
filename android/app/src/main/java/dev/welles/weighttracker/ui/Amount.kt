package dev.welles.weighttracker.ui

import dev.welles.weighttracker.data.MAX_QUANTITY
import dev.welles.weighttracker.data.UNIT_LENGTH
import androidx.compose.runtime.saveable.Saver
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * How much of a dish, as typed: [quantity] ("0,5"), a free [unit] ("l", "Packung"; empty = pieces) and the [calories] of
 * the whole of it. [rate] (calories per unit) is kept while the amount is typed, so that changing it scales the
 * calories (0,5 l → 1 l: 210 → 420 kcal) and "0" on the way to "0,5" does not lose it; typing calories sets it anew.
 * Calories typed without a rate (a new dish) or without a valid amount leave no rate: they stay as typed until − / +
 * is used, which takes the rate from what is there.
 */
@Serializable
data class AmountInput(val quantity: String = "1", val unit: String = "", val calories: String = "", val rate: Double? = null) {
    /** The amount if it is valid: more than 0, at most [MAX_QUANTITY], three decimals. */
    val amount: Double? get() = parseAmount(quantity)?.takeIf { it > 0 && it <= MAX_QUANTITY }

    val kcal: Int? get() = parseWhole(calories)

    /** The unit to save: null for pieces. */
    val unitOrNull: String? get() = unit.trim().ifEmpty { null }

    val valid: Boolean get() = amount != null && kcal != null

    fun withQuantity(text: String): AmountInput {
        val typed = cleanAmount(text)
        val q = parseAmount(typed)?.takeIf { it > 0 && it <= MAX_QUANTITY }
        // Without a rate the calories were typed without an amount: they stay as typed, however the amount is typed.
        return if (q != null && rate != null) copy(quantity = typed, calories = (rate * q).coerceAtMost(MAX_KCAL_TYPED).roundToInt().toString()) else copy(quantity = typed)
    }

    fun withCalories(text: String): AmountInput {
        val typed = text.filter(Char::isDigit).take(6)
        val k = parseWhole(typed)
        val q = amount
        // Typed calories rescale the rate only if the dish had one (a saved dish, a proposal): in a new dish they are the
        // whole amount however it is typed afterwards ("300" kcal, then "200" g is not 60.000 kcal). Typed without a
        // valid amount, they drop it: the next amount must not overwrite them with it.
        return copy(calories = typed, rate = if (k == null) rate else if (rate != null && q != null) k / q else null)
    }

    fun withUnit(text: String): AmountInput = copy(unit = text.take(UNIT_LENGTH))

    /** The number typed, valid or not (e.g. too large); null if it is no number. */
    val number: Double? get() = parseAmount(quantity)

    /** One more (a second cappuccino): the next whole number, from what is typed, within 1 … [MAX_QUANTITY]. */
    fun more(): AmountInput = withRate().withQuantity(Format.amount((kotlin.math.floor(number ?: 0.0) + 1).coerceIn(1.0, MAX_QUANTITY)))

    /** One less, down to 1; from a too large number to [MAX_QUANTITY]. */
    fun less(): AmountInput = withRate().withQuantity(Format.amount((kotlin.math.ceil(number ?: 2.0) - 1).coerceIn(1.0, MAX_QUANTITY)))

    /** − and + scale from what is there now, also after calories typed without an amount. */
    private fun withRate(): AmountInput {
        val q = amount
        val k = kcal
        return if (rate == null && q != null && k != null) copy(rate = k / q) else this
    }

    companion object {
        fun of(quantity: Double, unit: String?, calories: Int): AmountInput =
            AmountInput(Format.amount(quantity), unit.orEmpty(), calories.toString(), if (quantity > 0) calories / quantity else null)
    }
}

/** Digits and one decimal separator (comma or point, shown as typed). */
private fun cleanAmount(text: String): String {
    val sb = StringBuilder()
    var separator = false
    for (c in text) {
        if (c.isDigit()) sb.append(c)
        else if ((c == ',' || c == '.') && !separator) {
            separator = true
            sb.append(c)
        }
    }
    return sb.toString().take(10)
}

/** "0,5" or "0.5" → 0.5, rounded to three decimals; null if it is no number. */
fun parseAmount(text: String): Double? = text.trim().replace(',', '.').takeIf { it.isNotEmpty() && it != "." }?.toBigDecimalOrNull()
    ?.setScale(3, RoundingMode.HALF_UP)?.toDouble()

/** Up to three decimals without trailing zeros, with a point: "0.5", "10". */
internal fun Double.plain(): String = BigDecimal.valueOf(this).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/** Keeps an [AmountInput] across a rotation or the app being ended (rememberSaveable). */
val AmountSaver: Saver<AmountInput, String> = Saver(
    save = { Json.encodeToString(AmountInput.serializer(), it) },
    restore = { runCatching { Json.decodeFromString(AmountInput.serializer(), it) }.getOrNull() },
)

/** The most the calories field holds (6 digits): a scaled value stays readable, and the server explains its limit. */
private const val MAX_KCAL_TYPED = 999_999.0
