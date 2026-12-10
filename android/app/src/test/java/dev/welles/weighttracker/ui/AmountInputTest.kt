package dev.welles.weighttracker.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmountInputTest {
    private val drink = AmountInput.of(0.5, "l", 210)

    @Test
    fun aNewAmountScalesTheCalories() {
        assertEquals(AmountInput("1", "l", "420", 420.0), drink.withQuantity("1"))
        assertEquals("315", drink.withQuantity("0,75").calories)
        assertEquals("315", drink.withQuantity("0.75").calories)
    }

    @Test
    fun theRateSurvivesTypingThroughZero() {
        val typed = drink.withQuantity("").withQuantity("0").withQuantity("0,").withQuantity("0,25")
        assertEquals(AmountInput("0,25", "l", "105", 420.0), typed)
    }

    @Test
    fun newCaloriesSetTheRate() {
        val cookies = AmountInput.of(10.0, null, 500).withCalories("600")
        assertEquals("660", cookies.withQuantity("11").calories)
    }

    @Test
    fun caloriesTypedWithoutAnAmountStay() {
        val typed = drink.withQuantity("").withCalories("300").withQuantity("1")
        assertEquals(AmountInput("1", "l", "300", 300.0), typed)
        assertEquals("600", typed.withQuantity("2").calories)
    }

    @Test
    fun plusAndMinusStepByWholeNumbers() {
        val cappuccino = AmountInput.of(1.0, null, 85)
        assertEquals(AmountInput("2", "", "170", 85.0), cappuccino.more())
        assertEquals("1", drink.more().quantity)
        assertEquals("1", cappuccino.more().more().less().less().less().quantity)
        // From a number out of range to its neighbour within the range, not back to 1.
        assertEquals("10000", AmountInput("20000", "", "", null).more().quantity)
        assertEquals("10000", AmountInput("20000", "", "", null).less().quantity)
        assertEquals("1", AmountInput("abc", "", "", null).more().quantity)
    }

    @Test
    fun onlyValidAmountsCount() {
        assertTrue(drink.valid)
        assertEquals("l", drink.unitOrNull)
        assertNull(AmountInput.of(1.0, " ", 85).unitOrNull)
        assertFalse(drink.withQuantity("0").valid)
        assertFalse(drink.withQuantity("10001").valid)
        assertFalse(drink.withCalories("").valid)
        assertEquals("1,50", drink.withQuantity("1,5,0").quantity)
        assertEquals(0.125, parseAmount("0,1249")!!, 0.0)
    }
}
