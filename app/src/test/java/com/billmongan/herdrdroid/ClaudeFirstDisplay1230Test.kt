package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ClaudeTallAskScanVm2212Test.Fixture
import com.billmongan.herdrdroid.questions.EntryState
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold first display of a Claude AskUserQuestion with no cached card: what the Chat draws on its first
 * composition, after the first read and after the second, and what the Questions feed confirms on its
 * first round. Synthetic [ClaudeAskSim] screens only, through [Fixture]; no capture or device data.
 *
 * Control coverage for hd-question-1230. It pins the timeline so a future change cannot quietly move the
 * answerable card later than the reads the open-pane loop actually performs; it does not claim to
 * reproduce a specific field report without that screen.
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

    private fun Fixture.chatCard() =
        vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText)

    @Test fun theFirstCompositionAfterOpeningShowsNoAsk() = fixture {
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        val first = chatCard()
        assertTrue("nothing was read yet, so the ask cannot be drawn: $first",
            first == null || first.question != "Which garden path should we take?")
    }

    @Test fun coldChatReachesAnAnswerableCardWithinTwoReads() = fixture {
        val screen = askScreen()
        dynamicScreen = { screen }
        recentScreen = { screen }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1") }
        val afterOne = chatCard()
        runBlocking { vm.readPane("p1") }
        val afterTwo = chatCard()
        assertNotNull("the second read must draw the card", afterTwo)
        assertTrue("the card must be answerable after two reads, not terminal review: $afterTwo",
            afterTwo!!.choices.isNotEmpty() && !afterTwo.terminalReview)
        assertEquals("Which garden path should we take?", afterTwo.question)
        // Document, do not assert: the first settled read may still be a non-answerable preview.
        println("ClaudeFirstDisplay1230 afterOne answerable=" +
            (afterOne != null && afterOne.choices.isNotEmpty() && !afterOne.terminalReview) + " card=$afterOne")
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
