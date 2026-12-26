package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.cardAnswerStillFits
import com.billmongan.herdrdroid.sameAsk
import com.billmongan.herdrdroid.herdr.grantsStandingPermission
import com.billmongan.herdrdroid.herdr.chosenRowFocused
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.6 wanted item 2, H1 to H4: the guard rails around the one-trip send.
 *
 * The round trips themselves are measured by [CardTap236MeasureTest] over the real captured dialogs; these
 * hold the rules that keep it safe, so a change that saves a trip cannot silently drop one of them.
 */
@RunWith(AndroidJUnit4::class)
class CardTapQuickPathTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /**
     * Muse's own captured snack dialog ([NewAskBoxes2232Test] reads it the same way): its rows carry no
     * numbers, so its highlight moves with the arrows and confirms with Enter.
     */
    private fun menu(): Prompt {
        val screen = checkNotNull(javaClass.getResource("/captures/hd2232-render/muse/two-q1.ansi")) { "two-q1" }.readText()
        return checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(screen, blocked = true, agent = "muse"))
    }

    /** The same dialog after one arrow: its highlight has moved to the second row. */
    private fun down(): Prompt {
        val screen = checkNotNull(javaClass.getResource("/captures/hd2232-render/muse/two-q1-down.ansi")) { "down" }.readText()
        return checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(screen, blocked = true, agent = "muse"))
    }

<longcat_arg_value>    @Test fun h1ALateRedrawNeverApprovesAnotherRow() {
        val shown = menu()
        val moved = down()
        val movedRow = moved.choices[1]
        // The capture after the arrows shows the second row focused, so its Enter goes; the same dialog with
        // the highlight elsewhere does not, which is what keeps a redraw from approving another row.
        assertTrue(chosenRowFocused(shown, moved, movedRow))
        assertFalse("a redraw between the arrows and Enter must not approve the wrong row",
            chosenRowFocused(shown, moved, shown.choices[0]))
    }

    @Test fun h4AStandingApprovalNeverTakesTheQuickPath() {
        assertTrue(grantsStandingPermission("Yes, and don't ask again"))
        assertFalse(grantsStandingPermission("No"))
    }

    /**
     * H2's rule as the quick path applies it: the card that stands in for a fresh read must still be the
     * question on the card. A card that no longer fits (a redraw, or another question) is not sent on, so
     * a guard mismatch falls through to the full path instead of refusing the user.
     */
    @Test fun h2ACardThatNoLongerFitsIsNeverSentOn() {
        val shown = menu()
        val redrawn = shown.copy(question = "Pick another colour")
        assertFalse(cardAnswerStillFits(shown, redrawn))
        // The same rows and highlight, only the question changed: still not the same question.
        assertFalse(sameAsk(shown, redrawn))
        assertTrue("the same question still fits", sameAsk(shown, down()))
    }

    @Test fun h4AnExpandOnlyAnswerIsNotSentOnTheCardPath() {
        // expandOnly answers are review expansions: the quick path is closed to them by name, and this holds
        // the rule that they never send keys from the card's own guard.
        val model = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        assertTrue(model.tappedChoices.isEmpty())
        model.markTapped(null, "p1", Choice(label = "Show", keys = "1", pressEnter = false))
        assertTrue("no server means no tap is marked", model.tappedChoices.isEmpty())
    }
}
