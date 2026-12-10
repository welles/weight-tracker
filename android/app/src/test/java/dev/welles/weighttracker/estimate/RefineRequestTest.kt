package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.EstimateImage
import dev.welles.weighttracker.data.QuestionAnswer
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
            calories = "450",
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
        val ui = EstimateUi(estimate = proposal.copy(questions = emptyList()), answered = answered, correction = "ohne Butter", title = "Käsebrot", calories = "380")

        val request = refineRequest(ui, null)

        assertNull(request.description)
        assertNull(request.images)
        assertEquals(answered, request.answers)
        assertEquals("ohne Butter", request.correction)
    }

    @Test
    fun sendsTheEditedQuantityWithTheCaloriesOfTheWholeDish() {
        val cookies = Estimate(emptyList(), "Plätzchen", 500, 2, "Zucker", quantity = 10)
        assertEquals(50, cookies.unitCalories)

        val request = refineRequest(EstimateUi(estimate = cookies, correction = "mit Schokolade", title = "Plätzchen", calories = "60", quantity = "12"), null)
        assertEquals(cookies.copy(quantity = 12, calories = 720), request.previous)

        // An invalid quantity keeps the proposal's; the calories of one piece stay those typed.
        val invalid = refineRequest(EstimateUi(estimate = cookies, correction = "x", title = "Plätzchen", calories = "55", quantity = "0"), null)
        assertEquals(cookies.copy(calories = 550), invalid.previous)
    }

    @Test
    fun keepsTheProposalForEmptyFieldsAndSendsNoEmptyCorrection() {
        val ui = EstimateUi(description = "Brot", estimate = proposal.copy(questions = emptyList()), correction = "  ", title = " ", calories = "")

        val request = refineRequest(ui, null)

        assertEquals(proposal.copy(questions = emptyList()), request.previous)
        assertNull(request.answers)
        assertNull(request.correction)
    }
}
