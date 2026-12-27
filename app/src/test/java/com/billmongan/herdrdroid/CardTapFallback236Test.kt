package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.CardMatrix2215
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.herdr.chosenRowFocused
import com.billmongan.herdrdroid.herdr.movesThenConfirms
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6 wanted item 2, H1 and H2's safety rules.
 *
 * The measured tap-to-keys counts live in [CardTap236MeasureTest] and [CardLatency230CountsTest], over every
 * agent's own capture. These hold the rules that make those counts safe:
 *  - Enter goes only under a guard of the screen whose own highlight is the tapped row, so a redraw between
 *    the arrows and the confirm can never approve another row;
 *  - the shape that decides the trips: a move-then-confirm card (Junie, Freehand) against a menu whose rows are
 *    answered by the key that names them;
 *  - a card that no longer fits the question on it is not answered from this tap's keys at all.
 */
@RunWith(AndroidJUnit4::class)
class CardTapFallback236Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private companion object {
        const val JUNIE = "captures/hd2217-junie/fixture-permission"
    }

    /** A numbered two-row menu, as a parsed card. */
    private fun menu() = Prompt(
        question = "Pick a colour",
        choices = listOf(Choice(label = "Blue", keys = "1", pressEnter = false),
                         Choice(label = "Orange", keys = "2", pressEnter = false)),
        selected = "1",
    )

    /** Junie's own captured permission dialog, parsed the way the app reads its captures. */
    private fun junie(): Prompt {
        val source = CardMatrix2215.sources().first { it.id == JUNIE }
        return checkNotNull(runBlocking { CardMatrix2215.card(source) })
    }

    @Test fun enterNeverGoesWithoutTheRowSeenFocused() {
        val shown = junie()
        val highlighted = shown.choices.first { it.keys == shown.selected }
        val other = shown.choices.first { it !== highlighted }
        // The screen's own highlight is a different row from the tapped one: nothing may be sent.
        assertFalse(chosenRowFocused(shown, shown, other))
        // The highlighted row itself earns its Enter.
        assertTrue(chosenRowFocused(shown, shown, highlighted))
    }

    @Test fun theTwoTripShapeBelongsToTheMoveThenConfirmCards() {
        assertTrue(junie().movesThenConfirms)
        assertFalse(menu().movesThenConfirms)
    }

    @Test fun aQuestionThatChangedIsNotAnsweredByThisTapsKeys() {
        val shown = menu()
        val other = menu().copy(question = "Pick another colour")
        assertFalse(cardAnswerStillFits(shown, other))
        assertTrue("the same question still fits", cardAnswerStillFits(shown, shown.copy(selected = "2")))
    }
}
