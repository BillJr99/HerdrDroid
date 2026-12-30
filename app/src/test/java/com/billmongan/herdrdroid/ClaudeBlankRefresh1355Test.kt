package com.billmongan.herdrdroid

import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ClaudeTallAskScanVm2212Test.Fixture
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A confirmed Claude AskUserQuestion survives one blank refresh as a visible but non-answerable
 * preview, becomes answerable again when a fresh read confirms it, and clears once a genuine
 * resolved screen replaces it. Synthetic screens only, driven through [Fixture]; complements
 * claude-reconnect-1140 (which pins the connection/session identity half).
 */
@RunWith(AndroidJUnit4::class)
class ClaudeBlankRefresh1355Test {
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

    private fun askScreen(): String {
        val sim = ClaudeAskSim(
            listOf(SimQ("Path", "Which garden path should we take?", false,
                listOf("Gravel" to "Loose stones.", "Brick" to "Laid in sand."))),
        )
        return sim.screen()
    }

    private fun Fixture.openAndConfirm(screen: String) {
        dynamicScreen = { screen }
        recentScreen = { screen }
        vm.screen = Screen.Agent("p1")
        vm.openPane("p1")
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }
    }

    /** Send a tap for [prompt] through the real answer path; true when keys went out. */
    private fun Fixture.answer(prompt: Prompt): Boolean {
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerChoice("p1", prompt, prompt.choices.first(), target = target, feedback = {})
        settle()
        return sent.isNotEmpty()
    }

    @Test fun oneBlankRefreshKeepsThePreviewButCannotAnswerIt() = fixture {
        val screen = askScreen()
        openAndConfirm(screen)
        val confirmed = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse("the dialog is fully read before the blank refresh", confirmed.terminalReview)
        assertTrue(confirmed.choices.isNotEmpty())

        // A redraw can return nothing readable more than once: the kept card stays on screen.
        dynamicScreen = { "" }
        recentScreen = { "" }
        var kept = vm.instantCard("p1")
        for (blank in 1..3) {
            runBlocking { vm.readPane("p1") }
            kept = vm.instantCard("p1")
            assertNotNull("blank refresh $blank must retain the visible preview", kept)
            assertEquals(confirmed.question, kept!!.prompt.question)
        }

        // ...but the same blank live read cannot authorise an answer.
        assertFalse("a blank screen must not authorise an answer", answer(kept!!.prompt))
    }

    @Test fun theRetainedPreviewRecoversWhenAFreshReadConfirmsTheAsk() = fixture {
        val screen = askScreen()
        openAndConfirm(screen)
        dynamicScreen = { "" }
        recentScreen = { "" }
        runBlocking { vm.readPane("p1") }
        val retained = checkNotNull(vm.instantCard("p1"))

        // The screen fills in again and a fresh read re-confirms the same question.
        openAndConfirm(screen)
        val recovered = checkNotNull(vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Claude", vm.paneText))
        assertFalse(recovered.terminalReview)
        assertEquals(retained.prompt.question, recovered.question)
        assertTrue("a fresh confirming read makes the card answerable again", answer(recovered))
    }

    @Test fun aGenuineResolvedScreenClearsTheRetainedPreview() = fixture {
        val screen = askScreen()
        openAndConfirm(screen)
        checkNotNull(vm.cardCache.get("fixture-g8", "p1", vm.pane("p1")))

        // No dialog, and the agent has moved on: not a momentary redraw.
        setPaneStatus(Status.WORKING, "working")
        val resolved = "● Working on the plan."
        dynamicScreen = { resolved }
        recentScreen = { resolved }
        runBlocking { vm.readPane("p1"); vm.readPane("p1") }

        assertNull("a genuinely resolved screen drops the retained preview", vm.instantCard("p1"))
        assertNull(vm.cardCache.get("fixture-g8", "p1", vm.pane("p1")))
        val parsed = vm.cardParse("p1", vm.paneText)
        assertTrue("nothing question-like remains: $parsed", parsed == null || parsed.terminalReview || parsed.choices.isEmpty())
    }
}
