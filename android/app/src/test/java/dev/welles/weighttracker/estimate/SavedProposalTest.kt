package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateItem
import dev.welles.weighttracker.data.MealInput
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.ui.AmountInput
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedProposalTest {
    private val bread = EstimateItem("Käsebrot", 400, 3, "Viel Fett")
    private val ham = EstimateItem("Schinkenbrot", 300, 2, "Wurst")

    @Test
    fun restoresTheProposalWithItsEdits() {
        val ui = EstimateUi(
            description = "Frühstück",
            estimate = Estimate(listOf("Wie viel Käse?"), listOf(bread, ham, EstimateItem("Kaffee", 5, 4, ""))),
            answers = listOf("2 Scheiben"),
            answered = listOf(QuestionAnswer("Welches Brot?", "Vollkorn")),
            correction = "ohne Butter",
            items = listOf(ItemEdit(0, bread, "Gouda-Brot", AmountInput("3", "Scheiben", "450", 150.0)), ItemEdit.of(1, ham)),
            removed = listOf("Kaffee"),
            round = 2,
        )

        val restored = SavedProposal.decode(SavedProposal.of(ui)!!.encode())!!.restore(EstimateUi(description = "Frühstück"))

        assertEquals(ui, restored)
    }

    @Test
    fun aProposalOfAnOlderVersionIsDropped() {
        val old = """{"estimate":{"title":"Käsebrot","calories":400,"healthScore":3,"healthReason":"Viel Fett"},"answers":[],"answered":[],"correction":"","title":"Käsebrot","calories":"400"}"""

        assertNull(SavedProposal.decode(old))
    }

    @Test
    fun keepsARateLeftOutOnPurpose() {
        val juice = EstimateItem("Saft", 300, 3, "")
        val ui = EstimateUi(estimate = Estimate(emptyList(), listOf(juice)), items = listOf(ItemEdit(0, juice, "Saft", AmountInput("15", "l", "300", null))))

        assertEquals(ui.items, SavedProposal.decode(SavedProposal.of(ui)!!.encode())!!.restore(EstimateUi()).items)
    }

    @Test
    fun savesNothingWithoutAProposal() {
        assertNull(SavedProposal.of(EstimateUi(description = "Käsebrot")))
        assertNull(SavedProposal.decode("{kaputt"))
    }
}

class EstimateUiTest {
    private val bread = EstimateItem("Käsebrot", 280, 3, "")
    private val coffee = EstimateItem("Kaffee", 5, 4, "")

    @Test
    fun sumsTheDishesAndAcceptsOnlyWhenAllAreValid() {
        val ui = EstimateUi(estimate = Estimate(emptyList(), listOf(bread, coffee)), items = listOf(ItemEdit.of(0, bread), ItemEdit.of(1, coffee)))
        assertEquals(285, ui.totalCalories)
        assertEquals(true, ui.canAccept)

        val blank = ui.copy(items = listOf(ItemEdit.of(0, bread), ItemEdit(1, coffee, "Kaffee", AmountInput("1", "", ""))))
        assertNull(blank.totalCalories)
        assertEquals(false, blank.canAccept)
        assertEquals(false, ui.copy(items = listOf(ItemEdit.of(0, bread), ItemEdit.of(1, coffee).copy(title = " "))).canAccept)
    }

    @Test
    fun theMessageNamesOneDishOrCountsThem() {
        val day = LocalDate.of(2026, 12, 22)
        assertEquals("„2× Käsebrot“ eingetragen", savedMessage(listOf(MealInput(day, "Käsebrot", 560, quantity = 2.0))))
        assertEquals("2 Gerichte eingetragen", savedMessage(listOf(MealInput(day, "Käsebrot", 280), MealInput(day, "Kaffee", 5))))
    }
}

class RemoveItemTest {
    private val bread = EstimateItem("Käsebrot", 280, 3, "")
    private val ham = EstimateItem("Schinkenbrot", 300, 2, "")
    private val ui = EstimateUi(estimate = Estimate(emptyList(), listOf(bread, ham)), items = listOf(ItemEdit.of(0, bread), ItemEdit.of(1, ham)))

    @Test
    fun removesADishOfSeveralAndRemembersItsTitle() {
        val removed = ui.without(0)
        assertEquals(listOf(1), removed.items.map { it.id })
        assertEquals(listOf("Käsebrot"), removed.removed)
    }

    @Test
    fun keepsTheLastDishAndAllWhileTheAiWorks() {
        val one = ui.without(0)
        assertEquals(one, one.without(1))
        assertEquals(ui.copy(running = true), ui.copy(running = true).without(0))
        assertEquals(ui, ui.without(7))
    }
}
