package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateImage
import dev.welles.weighttracker.data.EstimateItem
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.ui.AmountInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefineRequestTest {
    private val bread = EstimateItem("Käsebrot", 400, 3, "Viel Fett", "2 Scheiben")
    private val proposal = Estimate(listOf("Wie viel Käse?", "Welches Brot?"), listOf(bread))

    private fun ui(estimate: Estimate, vararg items: ItemEdit, correction: String = "", answers: List<String> = emptyList()) =
        EstimateUi(estimate = estimate, items = items.toList(), correction = correction, answers = answers)

    @Test
    fun sendsAnswersCorrectionAndTheEditedProposal() {
        val ui = ui(
            proposal, ItemEdit(0, bread, " Gouda-Brot ", AmountInput(calories = "450")),
            correction = " doppelte Menge ", answers = listOf(" 2 Scheiben ", ""),
        ).copy(description = " Käsebrot ")
        val images = listOf(EstimateImage("abc"))

        val request = refineRequest(ui, images)

        assertEquals("Käsebrot", request.description)
        assertEquals(images, request.images)
        assertEquals(listOf(QuestionAnswer("Wie viel Käse?", "2 Scheiben"), QuestionAnswer("Welches Brot?", "")), request.answers)
        assertEquals(proposal.copy(items = listOf(bread.copy(title = "Gouda-Brot", calories = 450))), request.previous)
        assertEquals("doppelte Menge", request.correction)
        assertNull(request.removed)
    }

    @Test
    fun resendsTheLastAnswersWithoutNewQuestions() {
        val answered = listOf(QuestionAnswer("Wie viel Käse?", "2 Scheiben"))
        val ui = ui(proposal.copy(questions = emptyList()), ItemEdit(0, bread, "Käsebrot", AmountInput(calories = "380")), correction = "ohne Butter")
            .copy(answered = answered)

        val request = refineRequest(ui, null)

        assertNull(request.description)
        assertNull(request.images)
        assertEquals(answered, request.answers)
        assertEquals("ohne Butter", request.correction)
    }

    @Test
    fun sendsTheEditedAmountWithItsUnit() {
        val drink = EstimateItem("Mezzo Mix", 210, 1, "Zucker", quantity = 0.5, unit = "l")
        val estimate = Estimate(emptyList(), listOf(drink))

        val request = refineRequest(ui(estimate, ItemEdit(0, drink, "Mezzo Mix", AmountInput("1", " l ", "420")), correction = "light"), null)
        assertEquals(listOf(drink.copy(quantity = 1.0, calories = 420)), request.previous!!.items)

        // An invalid amount keeps the proposal's amount and unit; the calories stay those typed.
        val invalid = refineRequest(ui(estimate, ItemEdit(0, drink, "Mezzo Mix", AmountInput("0", "", "200")), correction = "x"), null)
        assertEquals(listOf(drink.copy(calories = 200)), invalid.previous!!.items)
    }

    @Test
    fun keepsTheProposalForEmptyFieldsAndSendsNoEmptyCorrection() {
        val ui = ui(proposal.copy(questions = emptyList()), ItemEdit(0, bread, " ", AmountInput(quantity = "", calories = "")), correction = "  ")
            .copy(description = "Brot")

        val request = refineRequest(ui, null)

        assertEquals(proposal.copy(questions = emptyList()), request.previous)
        assertNull(request.answers)
        assertNull(request.correction)
    }

    @Test
    fun sendsEachDishAsEditedAndTheRemovedOnes() {
        val ham = EstimateItem("Schinkenbrot", 300, 2, "Wurst")
        val coffee = EstimateItem("Kaffee", 5, 4, "")
        val estimate = Estimate(emptyList(), listOf(bread, ham, coffee))
        val ui = ui(estimate, ItemEdit.of(0, bread), ItemEdit(2, coffee, "Cappuccino", AmountInput.of(1.0, null, 120)), correction = "mit Milch")
            .copy(removed = listOf("Schinkenbrot"))

        val request = refineRequest(ui, null)

        assertEquals(listOf(bread, coffee.copy(title = "Cappuccino", calories = 120)), request.previous!!.items)
        assertEquals(listOf("Schinkenbrot"), request.removed)
    }
}
