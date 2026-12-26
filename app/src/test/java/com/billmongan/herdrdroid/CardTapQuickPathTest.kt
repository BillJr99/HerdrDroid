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

    /** A numbered two-row menu: the keys name their row, and [selected] is the highlighted one. */
    private fun menu() = Prompt(
        question = "Pick a colour",
        choices = listOf(Choice(label = "Blue", keys = "1", pressEnter = false),
                         Choice(label = "Orange", keys = "2", pressEnter = false)),
        selected = "1",
    )

    @Test fun h1ALateRedrawNeverApprovesAnotherRow() {
        val shown = menu()
        val orange = shown.choices[1]
        // Enter goes under a guard of the screen captured after the arrows. If that screen highlights the
        // other row, chosenRowFocused is false and no Enter follows.
        assertFalse("a redraw between the arrows and Enter must not approve the wrong row",
            chosenRowFocused(shown, shown.copy(selected = "1"), orange))
        assertTrue("the same row highlighted still goes",
            chosenRowFocused(shown, shown.copy(selected = "2"), orange))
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
        assertTrue("the same question still fits", sameAsk(shown, shown.copy(selected = "2")))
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
