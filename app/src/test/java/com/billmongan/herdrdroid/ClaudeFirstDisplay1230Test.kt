package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ClaudeTallAskScanVm2212Test.Fixture
import com.billmongan.herdrdroid.questions.EntryState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold first display of a Claude AskUserQuestion with no cached card: the first composition after opening a pane
 * has nothing to draw, the first settled read draws the answerable card, and the Questions feed confirms the same
 * dialog on its first round. Synthetic [ClaudeAskSim] screens only, through [Fixture]; no capture or device data.
 *
 * Control coverage for hd-question-1230. It pins the timeline so a future change cannot quietly move the card later
 * than the first settled read; it does not claim to reproduce a specific field report without that screen.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeFirstDisplay1230Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun fixture(test: Fixture.() -> Unit) {
        val f = Fixture()
        try {
            f.test()
        } finally {
            f.vm.questionsFeed.hide()
            f.vm.viewModelScope.cancel()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    private fun askScreen(question: String = "Which garden path should we take?"): String {
        val sim = ClaudeAskSim(
            listOf(SimQ("Path", question, false, listOf("Gravel" to "Loose stones.", "Brick" to "Laid in sand."))),
        )
        return sim.screen()
    }

    @Test fun theFirstCompositionAfterOpeningHasNoCardYet() = fixture {
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        assertNull("nothing was read yet, so there is no card to draw",
            vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
    }

    @Test fun coldChatDrawsTheAnswerableCardOnTheFirstSettledRead() = fixture {
        val screen = askScreen()
        dynamicScreen = { screen }
        recentScreen = { screen }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1") }
        val card = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText)
        assertNotNull("the first settled read must draw the card", card)
        assertTrue("the drawn card must be answerable, not terminal review", card!!.choices.isNotEmpty() && !card.terminalReview)
        assertEquals("Which garden path should we take?", card.question)
    }

    @Test fun coldQuestionsRoundConfirmsTheAskWithoutAnyCache() = fixture {
        val screen = askScreen()
        dynamicScreen = { screen }
        recentScreen = { screen }
        vm.screen = Screen.Questions
        runBlocking { vm.questionsFeed.refreshNow() }
        val entry = vm.questionsFeed.entries.singleOrNull { it.source.pane.id == "p1" }
        assertNotNull("the Questions feed must list the pane after its first round", entry)
        assertEquals(EntryState.READY, entry!!.state)
        assertEquals("Which garden path should we take?", entry.prompt?.question)
    }
}
