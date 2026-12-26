package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.chosenRowFocused
import com.billmongan.herdrdroid.herdr.menuKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6 wanted item 2, H1 and H2's safety rules, on dialogs made here rather than captured.
 *
 * The tap-to-keys counts over every real agent's capture are [CardTap236MeasureTest] and
 * [CardLatency230CountsTest]; these hold the two rules that keep the one-trip send safe, so a change that
 * saves a trip cannot quietly drop either of them:
 *  - a menu that moves then confirms never sends arrows and Enter in one command;
 *  - a choice is sent only when the screen just read shows that row focused.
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

    /** A card whose rows move with the arrows: Junie's own permission dialog shape. */
    private fun junieMenu() = menu().copy(junieDialog = true)

    @Test fun aMoveThenConfirmMenuComputesArrowsAndEnterApart() {
        val shown = junieMenu()
        val orange = shown.choices[1]
        // Its keys are the move and the confirm; the quick path splits them into two guarded trips.
        assertEquals(listOf("down", "enter"), menuKeys(shown, orange))
        // A card that does not move then confirm answers on the key that names its own row.
        assertEquals(listOf("2"), menuKeys(menu(), menu().choices[1]))
    }

    @Test fun enterNeverGoesWithoutTheRowSeenFocused() {
        val shown = menu()
        val orange = shown.choices[1]
        // A redraw between the arrows and Enter leaves the other row focused: nothing may be sent.
        assertFalse(chosenRowFocused(shown, shown.copy(selected = "1"), orange))
        // The same row still earns its Enter.
        assertTrue(chosenRowFocused(shown, shown.copy(selected = "2"), orange))
    }

    @Test fun aQuestionThatChangedHasNoKeysForThisTap() {
        // The keys belong to the question as it was read. A different question computes its own, so the
        // old tap's keys can never be reused against it.
        val shown = menu()
        val other = menu(question = "Pick another colour")
        assertFalse(cardAnswerStillFits(shown, other))
        assertEquals(listOf("down", "enter"), menuKeys(other, other.choices[1]))
    }

    @Test fun aTypedRowHasNoArrowKeysAtAll() {
        // A row that opens a typed answer is never moved onto or pressed with arrows and Enter: the quick
        // path's whole-trip send has nothing to send for it, and the full path types instead.
        val typed = menu().copy(
            choices = listOf(Choice(label = "Type your own answer", keys = "9", pressEnter = false)),
            selected = "1",
        )
        assertNull(menuKeys(typed, typed.choices.single()))
    }
}
