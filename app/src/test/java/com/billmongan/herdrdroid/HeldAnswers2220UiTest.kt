package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.OmpAsk
import com.billmongan.herdrdroid.herdr.QuestionReads
import com.billmongan.herdrdroid.herdr.QuestionState
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.TabsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTrace
import java.time.Duration

/**
 * 2.2.20: an answer that waited goes to the very question it was given to, not to a later one with the same words, and
 * one that waits or was dropped can be seen wherever the agent is shown.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class HeldAnswers2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()
    private val bare get() = res("reverify-2219/perm-before.visible.ansi")
    private val before = (1..12).joinToString("") { "● Looked at part $it of the folder.\r\n" }
    private val approval get() = before + bare
    /** The first one was answered at the computer, and the agent asks to run the same command a second time. */
    private val askedAgain: String get() {
        val rows = approval.split("\n")
        val rule = rows.indexOfFirst { "────────" in it }
        return (rows.take(rule) + listOf("    a.txt\r", "    b.txt\r", "\r", "● The list looks short, so once more.\r", "● Listing files in current directory, one per line\r", "  ⎿  $ ls -1\r", "\r") + rows.drop(rule)).joinToString("\n")
    }

    private fun <T> AppViewModel.put(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<T>).value = value
    }

    private fun run(frame: String = approval, agent: String = "claude", test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            f.test()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.show() {
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { reconnected() }
    }

    private fun SuccessiveCardAnswerTest.Fixture.offline() {
        rule.runOnUiThread { vm.put("link", Link.RECONNECTING) }
        rule.waitForIdle()
    }

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
        rule.waitForIdle()
    }

    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())
    private fun shown(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun saysItIsNew() {
        rule.onNodeWithText("This is a new request. Your choice is marked: tap to send.").assertIsDisplayed()
        rule.onNodeWithTag("held-answer-note", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        option("Yes").assertIsDisplayed()
    }

    @Test fun anExpiredYesRequiresAnotherTap() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        frame = askedAgain
        afterSend = "● Done.\n\n❯ "
        rule.runOnUiThread { swapConnection(); reconnected() }
        // 2.3.2: the marked line goes by itself after a few seconds, so tap it while it is still there.
        drainWithTime { rule.waitForIdle(); shown("held-answer-note") }
        assertEquals("the second question was never seen", emptyList<String>(), sent)
        readSelectedPane(); readSelectedPane()
        rule.waitForIdle()
        saysItIsNew()
        // One tap answers the one that is on the screen now.
        option("Yes").performClick()
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    /** 2.3.5: it said "Will send when connected", so you looked away. Its line stays until you have seen it. */
    @Test fun anAnswerThatWaitedForTheConnectionIsNotDroppedInSilence() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        frame = askedAgain
        afterSend = "● Done.\n\n❯ "
        rule.runOnUiThread { swapConnection(); reconnected() }
        drainWithTime { rule.waitForIdle(); shown("held-answer-note") }
        readSelectedPane(); readSelectedPane()
        rule.waitForIdle()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        rule.waitForIdle()
        assertTrue("its line went away by itself", shown("held-answer-note"))
        assertEquals(emptyList<String>(), sent)
        // One more tap sends it, once, and the line goes.
        rule.onNodeWithTag("held-answer-note").performScrollTo().performClick()
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
        assertTrue("the line stayed after the answer went", !shown("held-answer-note"))
    }

    /** Another agent is in the pane by the time the connection is back: the line says so, and nothing offers it the answer. */
    @Test fun anAnswerThatWaitedKeepsItsLineWhenAnotherAgentHasThePane() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        frame = askedAgain
        terminal = "t2"
        rule.runOnUiThread { swapConnection(); status(com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU); reconnected() }
        drainWithTime { vm.heldAnswer("fixture", "p1")?.phase == AnswerPhase.DROPPED }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        rule.waitForIdle()
        assertEquals(OCCUPANT_REFUSAL, vm.heldAnswer("fixture", "p1")?.note)
        assertTrue("its line went away by itself", shown("held-answer-note"))
        assertTrue("offered to the other agent", !shown("held-answer-again"))
        assertNull(vm.chatAnswerDraft("fixture", "p1"))
        assertEquals(emptyList<String>(), sent)
    }

    /** 2.3.5: the pane itself is gone. Nothing can take the answer, and the line that says so stays. */
    @Test fun anAnswerThatWaitedKeepsItsLineWhenItsPaneIsGone() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        val none = { rule.runOnUiThread { vm.put("panes", emptyList<com.billmongan.herdrdroid.herdr.Pane>()) } }
        rule.runOnUiThread { swapConnection(); reconnected() }
        drainWithTime { none(); vm.heldAnswer("fixture", "p1")?.phase == AnswerPhase.DROPPED }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        none(); rule.waitForIdle()
        assertEquals(QUESTION_GONE_NOTE, vm.heldAnswer("fixture", "p1")?.note)
        assertTrue("its line went away by itself", shown("held-answer-note"))
        assertTrue("nothing can take it", !shown("held-answer-again"))
        assertEquals(emptyList<String>(), sent)
    }

    /** 2.2.33: the choice is kept, and Send again gives it to the question that is on the screen. */
    @Test fun sendAgainGivesTheSameChoiceToTheQuestionOnTheScreen() = confirmMarked("held-answer-again")
    @Test fun tappingTheMarkedLineSendsOnceWithoutAnotherPrompt() = confirmMarked("held-answer-note")

    private fun confirmMarked(tag: String) = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        assertTrue("nothing to send again while it waits", !shown("held-answer-again"))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
        frame = askedAgain
        afterSend = "● Done.\n\n❯ "
        rule.runOnUiThread { swapConnection(); reconnected() }
        // 2.3.2: the marked line goes by itself after a few seconds, so tap it while it is still there.
        drainWithTime { rule.waitForIdle(); shown(tag) }
        assertEquals(emptyList<String>(), sent)
        readSelectedPane(); readSelectedPane()
        rule.waitForIdle()
        rule.onNodeWithTag(tag).performScrollTo().performClick()
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
        assertTrue("the marked request was consumed", !shown("held-answer-note"))
    }

    /** 2.2.33: the option under the tap reads otherwise on the screen by now: no key goes, and the card shows what is there. */
    @Test fun anOptionThatChangedOnTheScreenIsNotPressed() = run {
        show()
        frame = Regex("""(1\. (?:\u001B\[[0-9;]*m)*)Yes""").replace(approval) { it.groupValues[1] + "Remove the folder" }
        assertTrue("the screen changed", frame != approval)
        option("Yes").performClick()
        settle(4_000)
        readSelectedPane(); readSelectedPane()
        rule.waitForIdle()
        assertEquals("nothing pressed", emptyList<String>(), sent)
        assertEquals("Remove the folder", shown().choices.first().label)
        option("Remove the folder").assertIsDisplayed()
        // The card answers what it shows now.
        afterSend = "● Done.\n\n❯ "
        option("Remove the folder").performClick()
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    /** 2.2.33: no such button when the screen asks something else, or the answer may have gone. */
    @Test fun sendAgainIsNeverOfferedForAnotherQuestionOrASentAnswer() = run {
        show()
        val card = shown()
        val pane = checkNotNull(vm.pane("p1"))
        fun dropped(prompt: com.billmongan.herdrdroid.herdr.Prompt, why: String = "This is a new request. Your choice is marked: tap to send.") =
            HeldAnswer("fixture", pane, prompt, AnswerAct.Pick(prompt.choices.first()), "Yes").apply { phase = AnswerPhase.DROPPED; note = why }
        assertNotNull(vm.answerAgain(dropped(card)))
        assertNull("another question", vm.answerAgain(dropped(card.copy(question = "Remove everything?"))))
        assertNull("other options", vm.answerAgain(dropped(card.copy(choices = card.choices.reversed()))))
        assertNull("it may have gone", vm.answerAgain(dropped(card).apply { mayHaveGone = true }))
        assertNull("another agent in the pane", vm.answerAgain(dropped(card, OCCUPANT_REFUSAL)))
        offline()
        assertNull("no link", vm.answerAgain(dropped(card)))
        assertEquals(emptyList<String>(), sent)
    }

    /** Too few rows above the question to tell this one from the next. */
    @Test fun completeCommandCanWaitWithoutRowsAbove() = run(bare) {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), sent)
        rule.onNodeWithText(WILL_SEND_WHEN_CONNECTED).assertExists()
        afterSend = "● Done.\n\n❯ "
        rule.runOnUiThread { swapConnection(); reconnected() }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    /** The agent repeats itself: the rows above look the same whichever of its questions it is. */
    @Test fun aLoopThatAsksTheSameThingIsNoEvidence() {
        val round = "● Trying the push again.\r\n  ⎿  Denied, please try again.\r\n"
        run(round.repeat(8) + approval.split("\n").let { r -> r.drop(r.indexOfFirst { "────────" in it }).joinToString("\n") }) {
            show(); offline()
            option("Yes").performClick()
            rule.waitForIdle()
            ShadowSystemClock.advanceBy(Duration.ofSeconds(60))
            frame = round + frame
            rule.runOnUiThread { swapConnection(); reconnected() }
            settle()
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun anAnswerFromTheAlertDropsTheHeldOne() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        foreground(false)
        rule.runOnUiThread { reconnected() }
        alert(shown())
        assertEquals("the alert's own answer", 1, sent.size)
        assertTrue("the held answer is spent", vm.heldAnswer("fixture", "p1")?.phase != AnswerPhase.HELD)
        // The agent asks again later, with the same rows on the screen.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        foreground(true)
        settle()
        assertEquals(1, sent.size)
    }

    @Test fun anOldAnswerIsNotEvenTried() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11))
        rule.runOnUiThread { reconnected() }
        settle()
        assertEquals(emptyList<String>(), sent)
        rule.onNode(hasText("waited 10 minutes", substring = true)).assertIsDisplayed()
    }

    /** L1: a second tap while the first answer is still sending says so instead of going quiet. */
    @Test fun aSecondTapWhileSendingSaysToWait() = run {
        show(); offline()
        val card = shown()
        val pane = checkNotNull(vm.pane("p1"))
        val said = mutableListOf<String>()
        val first = HeldAnswer("fixture", pane, card, AnswerAct.Key("enter"), "Enter", feedback = { said += it })
        val second = HeldAnswer("fixture", pane, card, AnswerAct.Key("enter"), "Enter", feedback = { said += it })
        rule.runOnUiThread {
            vm.giveAnswer(first)
            // carry() runs inline to its first suspension, so pin the sending window the tap must hit.
            vm.heldAnswer("fixture", "p1")?.phase = AnswerPhase.SENDING
            vm.giveAnswer(second)
        }
        assertEquals(listOf("Already sending this answer."), said)
    }

    /** L2: answeredElsewhere spends a held answer, but never one with a live answer try. */
    @Test fun answeredElsewhereKeepsAnAnswerWithALiveTry() = run {
        show(); offline()
        val card = shown()
        val pane = checkNotNull(vm.pane("p1"))
        rule.runOnUiThread {
            vm.giveAnswer(HeldAnswer("fixture", pane, card, AnswerAct.Key("enter"), "Enter"))
            vm.heldAnswer("fixture", "p1")?.phase = AnswerPhase.HELD
            answerAttempt.set(AnswerAttempt())
            try {
                vm.answeredElsewhere("fixture", "p1")
                assertNotNull("an answer with a live try is kept", vm.heldAnswer("fixture", "p1"))
            } finally {
                answerAttempt.remove()
            }
            vm.answeredElsewhere("fixture", "p1")
            assertNull("with no live try the held answer is spent", vm.heldAnswer("fixture", "p1"))
        }
    }

    /** Oh My Pi's Submit sits on the card with the options and has no step that shows the answers first. */
    /** 2.2.32: the tapped option waits for the link; Submit, tapped after it, never goes ahead of it nor after it by itself. */
    @Test fun aChangedOptionThenSubmitWithNoLinkNeverSubmits() = run(res("screens/omp/live-2026-11-24-ask/ask-open-other.ansi"), "omp") {
        val card = shown()
        val pane = checkNotNull(vm.pane("p1"))
        val option = AnswerAct.Pick(card.choices.first())
        offline()
        for (act in listOf(option, AnswerAct.Pick(card.choices.single { it.keys == OmpAsk.SUBMIT }))) {
            rule.runOnUiThread { vm.giveCardAnswer("p1", pane, card, act, "answer") }
            rule.waitForIdle()
            assertEquals(AnswerPhase.HELD, vm.heldAnswer("fixture", "p1")?.phase)
            assertEquals(option, vm.heldAnswer("fixture", "p1")?.act)
        }
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun theLockClearsTheCardsAndKeepsTheAnswerUntilTheUnlock() = run {
        show(); offline()
        assertNotNull(vm.cardCache.get("fixture", "p1", vm.pane("p1")))
        option("Yes").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { vm.refreshAppLock(needsUnlock = true); reconnected() }
        assertNull("no card is kept behind the lock", vm.cardCache.get("fixture", "p1", vm.pane("p1")))
        settle()
        assertEquals("nothing goes while locked", emptyList<String>(), sent)
        afterSend = "● Done.\n\n❯ "
        locked(false)
        drainWithTime { sent.isNotEmpty() }
        assertEquals(listOf("enter"), sent)
    }

    @Test fun anAnswerGivenBeforeTheLockNeverGoesToALaterQuestion() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { vm.refreshAppLock(needsUnlock = true); reconnected() }
        frame = askedAgain
        locked(false)
        settle()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun disconnectingForgetsCardsAndAnswers() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { vm.disconnect() }
        assertNull(vm.heldAnswer("fixture", "p1"))
        assertNull(vm.cardCache.get("fixture", "p1", null))
    }

    @Test fun terminalViewShowsTheAnswerThatWaits() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("held-answer", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("held-answer-cancel").performClick()
        rule.waitForIdle()
        assertNull(vm.heldAnswer("fixture", "p1"))
        assertTrue(!shown("held-answer"))
    }

    @Test fun theAgentListMarksTheAnswerAndMovesNothing() = run {
        rule.runOnUiThread { vm.screen = Screen.Home }
        offline() // and no reads of the previews
        rule.mainClock.autoAdvance = false
        rule.setContent { TabsScreen(vm) }
        rule.mainClock.advanceTimeBy(200)
        val name = rule.onNode(hasText("claude", substring = true, ignoreCase = true) and hasClickAction())
        val was = name.getUnclippedBoundsInRoot()
        rule.runOnUiThread { vm.giveCardAnswer("p1", vm.pane("p1"), shown(), AnswerAct.Pick(shown().choices.first()), "Yes") }
        drainWithTime { vm.heldAnswer("fixture", "p1")?.phase == AnswerPhase.HELD }
        rule.mainClock.advanceTimeBy(200)
        assertTrue("a mark on the agent's row", shown("held-mark-p1"))
        assertEquals(was, name.getUnclippedBoundsInRoot())
        assertNull("no notice", vm.notice)
    }

    /** A dialog no parser knows, under output that never stops: it is not "reading" for ever. */
    @Test fun aQuestionUnderRunningOutputIsGivenUpOn() = run {
        fun odd(n: Int) = (n..n + 12).joinToString("") { "compiled file-${"abcdefghijklmnopqrstuvwxyz".drop(it % 20).take(5)}\n" } +
            "\n Choose how it folds\n\n   <inward>  <outward>\n\n Enter to select · Esc to cancel"
        repeat(30) { frame = odd(it); readSelectedPane() }
        assertEquals(QuestionState.FAILED, vm.openQuestion?.state)
    }

    /** The unread list reads up to half a minute apart; only the number of reads counts. */
    @Test fun readsHalfAMinuteApartCountTheSame() {
        val whole = "────────────\n Choose how it folds\n\n   <inward>  <outward>\n\n Enter to select · Esc to cancel"
        val r = QuestionReads()
        fun read(s: String, whole: Boolean) = r.onRead("p", s, "claude", null, confirmed = false, waits = true, whole = whole)
            .also { ShadowSystemClock.advanceBy(Duration.ofSeconds(30)) }
        assertEquals(QuestionState.READING, read(whole, true))
        assertEquals(QuestionState.FAILED, read(whole, true))
        r.forget("p")
        assertEquals(QuestionState.READING, read(whole, true))
        assertEquals(QuestionState.READING, read("$whole\n more", true))
        assertEquals(QuestionState.FAILED, read("$whole\n more", true))
    }
}
