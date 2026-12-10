package dev.welles.weighttracker.estimate

import dev.welles.weighttracker.data.Estimate
import dev.welles.weighttracker.data.QuestionAnswer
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
            calories = "450",
            quantity = "3",
        )

        val restored = SavedProposal.decode(SavedProposal.of(ui)!!.encode())!!.restore(EstimateUi(description = "Käsebrot"))

        assertEquals(ui, restored)
    }

    @Test
    fun aProposalSavedWithoutAQuantityIsOnePiece() {
        val old = """{"estimate":{"title":"Käsebrot","calories":400,"healthScore":3,"healthReason":"Viel Fett"},"answers":[],"answered":[],"correction":"","title":"Käsebrot","calories":"400"}"""

        assertEquals("1", SavedProposal.decode(old)!!.quantity)
    }

    @Test
    fun savesNothingWithoutAProposal() {
        assertNull(SavedProposal.of(EstimateUi(description = "Käsebrot")))
        assertNull(SavedProposal.decode("{kaputt"))
    }
}
