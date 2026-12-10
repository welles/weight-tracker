package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateImage
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.ui.AmountInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefineRequestTest {
    private val proposal = Estimate(listOf("Wie viel Käse?", "Welches Brot?"), "Käsebrot", 400, 3, "Viel Fett", "2 Scheiben")

    @Test
    fun sendsAnswersCorrectionAndTheEditedProposal() {
        val ui = EstimateUi(
            description = " Käsebrot ",
            estimate = proposal,
            answers = listOf(" 2 Scheiben ", ""),
            correction = " doppelte Menge ",
            title = " Gouda-Brot ",
            amount = AmountInput(calories = "450"),
        )
        val images = listOf(EstimateImage("abc"))

        val request = refineRequest(ui, images)

        assertEquals("Käsebrot", request.description)
        assertEquals(images, request.images)
        assertEquals(listOf(QuestionAnswer("Wie viel Käse?", "2 Scheiben"), QuestionAnswer("Welches Brot?", "")), request.answers)
        assertEquals(proposal.copy(title = "Gouda-Brot", calories = 450), request.previous)
        assertEquals("doppelte Menge", request.correction)
    }

    @Test
    fun resendsTheLastAnswersWithoutNewQuestions() {
        val answered = listOf(QuestionAnswer("Wie viel Käse?", "2 Scheiben"))
        val ui = EstimateUi(estimate = proposal.copy(questions = emptyList()), answered = answered, correction = "ohne Butter", title = "Käsebrot", amount = AmountInput(calories = "380"))

        val request = refineRequest(ui, null)

        assertNull(request.description)
        assertNull(request.images)
        assertEquals(answered, request.answers)
        assertEquals("ohne Butter", request.correction)
    }

    @Test
    fun sendsTheEditedAmountWithItsUnit() {
        val drink = Estimate(emptyList(), "Mezzo Mix", 210, 1, "Zucker", quantity = 0.5, unit = "l")

        val request = refineRequest(EstimateUi(estimate = drink, correction = "light", title = "Mezzo Mix", amount = AmountInput("1", " l ", "420")), null)
        assertEquals(drink.copy(quantity = 1.0, calories = 420), request.previous)

        // An invalid amount keeps the proposal's amount and unit; the calories stay those typed.
        val invalid = refineRequest(EstimateUi(estimate = drink, correction = "x", title = "Mezzo Mix", amount = AmountInput("0", "", "200")), null)
        assertEquals(drink.copy(calories = 200), invalid.previous)
    }

    @Test
    fun keepsTheProposalForEmptyFieldsAndSendsNoEmptyCorrection() {
        val ui = EstimateUi(description = "Brot", estimate = proposal.copy(questions = emptyList()), correction = "  ", title = " ", amount = AmountInput(quantity = "", calories = ""))

        val request = refineRequest(ui, null)

        assertEquals(proposal.copy(questions = emptyList()), request.previous)
        assertNull(request.answers)
        assertNull(request.correction)
    }
}
