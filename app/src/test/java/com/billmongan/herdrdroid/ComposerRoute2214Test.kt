package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.PaneDispatch
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.unreadQuestionCard
import com.billmongan.herdrdroid.ui.QUEUED_FOR_QUESTION
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.14 (card hd2214-question-card-render): where the message box's Send goes ([AppViewModel.sendComposerText]).
 * Only a question card the reads confirmed changes it; the "Reading it..." and couldn't-read cards and a stale
 * blocked status never hold Bill's text, and the Terminal view types into the pane.
 */
@RunWith(AndroidJUnit4::class)
class ComposerRoute2214Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val afterCancel = capture("ordinary-after-cancel.txt")
    private val liveAsk = capture("question.txt")

    @Test fun chatTextBehindTheCouldntReadCardSendsWhenNoQuestionIsOnScreen() = fixture("claude", afterCancel) {
        readSelectedPane()
        val pane = checkNotNull(vm.pane("p1"))
        // What Chat shows for a blocked pane with nothing parsed: the couldn't-read card.
        val shown = unreadQuestionCard("Claude")
        assertEquals(ComposerRoute.SENT, vm.sendComposerText(pane, "hello", shown, vm.cardTarget("p1"), terminalView = false))
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals(listOf("text:hello", "enter"), sent)
        assertEquals(0, vm.queued.size)
        assertNotEquals(QUEUED_FOR_QUESTION, vm.notice)
    }

    @Test fun chatTextBehindTheReadingCardSendsWhenNoQuestionIsOnScreen() = fixture("claude", afterCancel) {
        readSelectedPane()
        val reading = Prompt("Claude is asking a question. Reading it...", emptyList(), terminalReview = true, readingQuestion = true)
        assertEquals(ComposerRoute.SENT, vm.sendComposerText(checkNotNull(vm.pane("p1")), "go on", reading, null, terminalView = false))
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals(listOf("text:go on", "enter"), sent)
    }

    @Test fun terminalTextBehindTheCouldntReadCardSendsAsAMessage() = fixture("claude", afterCancel) {
        readSelectedPane()
        assertEquals(ComposerRoute.SENT, vm.sendComposerText(checkNotNull(vm.pane("p1")), "ls", unreadQuestionCard("Claude"),
            null, terminalView = true))
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertEquals(listOf("text:ls", "enter"), sent)
    }

    @Test fun chatTextWithALiveTypedRowAnswersThroughIt() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = displayed()
        assertTrue(card.choices.any { it.label == "Type something." })
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "purple", card, vm.cardTarget("p1"), terminalView = false)
        assertEquals(ComposerRoute.ANSWERING, route)
        assertEquals("not queued as a message", 0, vm.queued.size)
        drainWithTime { !vm.answerInFlight("p1") }
        // The answer path moves to the typed row first; nothing went in as a plain message with Enter.
        assertTrue("moved toward the typed row first: $sent", sent.isEmpty() || sent.first().startsWith("down"))
        assertFalse("no ordinary message: $sent", sent.zipWithNext().any { (a, b) -> a == "text:purple" && b == "enter" } &&
            sent.none { it.startsWith("down") })
    }

    @Test fun chatTextWithALiveQuestionWithoutATypedRowWaitsBehindIt() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = Prompt("Continue?", listOf(Choice("Yes", "1", true), Choice("No", "2", true)))
        assertEquals(ComposerRoute.QUEUED, vm.sendComposerText(checkNotNull(vm.pane("p1")), "later", card, vm.cardTarget("p1"), terminalView = false))
        assertEquals(1, vm.queued.size)
        assertEquals(QUEUED_FOR_QUESTION, vm.notice)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
    }

    // 2.2.15: a live question with a typed row is answered through it from the Terminal view too (as in Chat:
    // typed-answer path, read back, one Enter), never pasted into the pane without Enter.
    @Test fun terminalTextWithALiveTypedRowAnswersThroughIt() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = displayed()
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "purple", card, null, terminalView = true, terminal = readTerminal())
        assertEquals(ComposerRoute.ANSWERING, route)
        assertEquals(0, vm.queued.size)
        drainWithTime { !vm.answerInFlight("p1") }
        assertTrue("never pasted without Enter: $sent", sent.none { it == "TEXT:purple" })
        assertTrue("moved toward the typed row first: $sent", sent.isEmpty() || sent.first().startsWith("down"))
    }

    @Test fun terminalTextFromAStaleFrameWaitsForAFreshReadAndGoesOnce() = tallFixture {
        dynamicScreen = { afterCancel }
        vm.screen = Screen.Agent("p1")
        // No frame painted (a tall-Ask scan clears it): the text waits for a fresh verified read.
        vm.sendTerminalText("p1", null, "purple")
        drainUntil { sent.isNotEmpty() || vm.error != null }
        assertNull(vm.error)
        assertEquals(listOf("TEXT:purple"), sent)
    }

    // grok's review, finding 4: with no frame shown, typed text is held to the rule a key is: the fresh
    // read showing a dialog the user never saw refuses it, nothing is typed into that question.
    @Test fun terminalTextWithNoShownFrameIsRefusedWhenTheFreshReadHasADialog() = tallFixture {
        dynamicScreen = { liveAsk }
        vm.screen = Screen.Agent("p1")
        vm.sendTerminalText("p1", null, "purple")
        drainUntil { sent.isNotEmpty() || vm.sendNoticeFor("p1") != null }
        assertEquals("Couldn't send terminal input: wait for a verified read and try again.", vm.sendNoticeFor("p1"))
        assertTrue("nothing typed: $sent", sent.isEmpty())
    }

    @Test fun aCardTapRefusedOnlyAfterTheLaneStaysBusyPastTheWait() = fixture("claude", liveAsk) {
        readSelectedPane()
        val card = displayed()
        vm.answerLaneWaitMs = 300
        val dispatch = AppViewModel::class.java.getDeclaredField("paneDispatch").apply { isAccessible = true }.get(vm) as PaneDispatch
        val release = checkNotNull(dispatch.tryAcquire("fixture" to "p1"))
        try {
            vm.answerChoice("p1", card, card.choices.first(), target = vm.cardTarget("p1"))
            assertTrue(vm.answerInFlight("p1"))
            drainWithTime { !vm.answerInFlight("p1") }
            assertEquals("Another input is already being sent to this pane.", vm.notice)
            assertTrue(sent.isEmpty())
        } finally {
            release()
        }
    }

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/$name")).readText().trimEnd()

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun tallFixture(test: ClaudeTallAskScanVm2212Test.Fixture.() -> Unit) {
        val f = ClaudeTallAskScanVm2212Test.Fixture()
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
