package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.QuestionAnswer
import dev.welles.weighttracker.ui.AmountInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedProposalTest {
    @Test
    fun restoresTheProposalWithItsEdits() {
        val ui = EstimateUi(
            description = "Käsebrot",
            estimate = Estimate(listOf("Wie viel Käse?"), "Käsebrot", 400, 3, "Viel Fett"),
            answers = listOf("2 Scheiben"),
            answered = listOf(QuestionAnswer("Welches Brot?", "Vollkorn")),
            correction = "ohne Butter",
            title = "Gouda-Brot",
            amount = AmountInput("3", "Scheiben", "450", 150.0),
            round = 2,
        )

        val restored = SavedProposal.decode(SavedProposal.of(ui)!!.encode())!!.restore(EstimateUi(description = "Käsebrot"))

        assertEquals(ui, restored)
    }

    @Test
    fun aProposalSavedWithoutAnAmountIsOnePieceOfItsCalories() {
        val old = """{"estimate":{"title":"Käsebrot","calories":400,"healthScore":3,"healthReason":"Viel Fett"},"answers":[],"answered":[],"correction":"","title":"Käsebrot","calories":"400"}"""

        assertEquals(AmountInput("1", "", "400", 400.0), SavedProposal.decode(old)!!.restore(EstimateUi()).amount)
    }

    @Test
    fun keepsARateLeftOutOnPurpose() {
        val ui = EstimateUi(estimate = Estimate(emptyList(), "Saft", 300, 3, ""), title = "Saft", amount = AmountInput("15", "l", "300", null))

        assertEquals(ui.amount, SavedProposal.decode(SavedProposal.of(ui)!!.encode())!!.restore(EstimateUi()).amount)
    }

    @Test
    fun savesNothingWithoutAProposal() {
        assertNull(SavedProposal.of(EstimateUi(description = "Käsebrot")))
        assertNull(SavedProposal.decode("{kaputt"))
    }
}
