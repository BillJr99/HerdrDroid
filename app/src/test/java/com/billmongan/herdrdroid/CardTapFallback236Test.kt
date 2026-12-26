package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.chosenRowFocused
import com.billmongan.herdrdroid.herdr.movesThenConfirms
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6 wanted item 2, H1 and H2's safety rules.
 *
 * The measured tap-to-keys counts live in [CardTap236MeasureTest] and [CardLatency230CountsTest], over every
 * agent's own capture. These hold the two rules that make those counts safe:
 *  - Enter goes only under a guard of the screen that shows the chosen row focused, so a redraw between the
 *    arrows and the confirm can never approve another row;
 *  - a card that no longer fits the question on it is never answered from the tap's own keys.
 */
@RunWith(AndroidJUnit4::class)
class CardTapFallback236Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun menu(question: String = "Pick a colour", selected: String = "1") = Prompt(
        question = question,
        choices = listOf(Choice(label = "Blue", keys = "1", pressEnter = false),
                         Choice(label = "Orange", keys = "2", pressEnter = false)),
        selected = selected,
    )

    /** Junie's permission dialog: its rows have no numbers, so its highlight moves with the arrows. */
    private fun junieMenu() = menu().copy(junieDialog = true)

    @Test fun enterNeverGoesWithoutTheRowSeenFocused() {
        val shown = menu()
        val orange = shown.choices[1]
        // A redraw between the arrows and Enter leaves the other row focused: nothing may be sent.
        assertFalse(chosenRowFocused(shown, shown.copy(selected = "1"), orange))
        // The same row still earns its Enter.
        assertTrue(chosenRowFocused(shown, shown.copy(selected = "2"), orange))
    }

    @Test fun aMoveThenConfirmCardKeepsItsOwnShape() {
        // The property that makes the two-trip rule apply, held here so it cannot be lost quietly: Junie's
        // and Freehand's rows move with the arrows and confirm with Enter, while an ordinary numbered menu
        // sends the key that names its own row.
        assertTrue(junieMenu().movesThenConfirms)
        assertFalse(menu().movesThenConfirms)
    }

    @Test fun aQuestionThatChangedIsNotAnsweredByThisTapsKeys() {
        // The keys belong to the question as it was read; a different question does not fit it, so the full
        // path re-reads rather than pressing a key computed for the old one.
        val shown = menu()
        val other = menu(question = "Pick another colour")
        assertFalse(cardAnswerStillFits(shown, other))
        assertTrue("the same question still fits", cardAnswerStillFits(shown, shown.copy(selected = "2")))
    }
}
