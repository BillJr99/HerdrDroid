package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
 * 2.2.20 (asked for: "cache the question cards in memory so they can appear immediately when I switch to
 * them and also cache my response in case you can't send right away and then seamlessly send asynchronously"):
 * the open agent's card and its answers, drawn and tapped as the user does.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class InstantCards2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()
    /** What the agent did before it asked: an answer that waited goes only when these rows are still above the question. */
    private val before = (1..12).joinToString("") { "● Looked at part $it of the folder.\r\n" }
    private val approval get() = before + res("reverify-2219/perm-before.visible.ansi")
    private val otherApproval get() = approval.replace("ls -1", "rm -r old")
    private val answered = "● Done.\n\n❯ "
    private val multi get() = res("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")

    private fun <T> AppViewModel.put(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<T>).value = value
    }

    private fun run(frame: String = approval, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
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

    /** Time passes: long enough for several tries of a held answer. */
    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
        rule.waitForIdle()
    }

    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())
    private fun shown(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun aKnownQuestionIsOnScreenInTheFirstFrame() = run {
        rule.runOnUiThread { vm.screen = Screen.Home; vm.openPane("p1") }
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        val before = recentReads + guardedVisibleReads
        var passes = 0
        while (passes < 5 && rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            readSelectedPane(); passes++
            rule.waitForIdle()
        }
        assertEquals("screen reads before the card was drawn", 0, recentReads + guardedVisibleReads - before)
        assertEquals("polls before the card was drawn", 0, passes)
        option("Yes").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("card-checking", useUnmergedTree = true).assertIsDisplayed()
        // The fresh read confirms it in place.
        val was = option("Yes").getUnclippedBoundsInRoot()
        readSelectedPane(); readSelectedPane()
        rule.waitForIdle()
        assertEquals(was, option("Yes").getUnclippedBoundsInRoot())
        assertTrue("the checking mark goes", !shown("card-checking"))
    }

    /** A card known only from a background read: the tap waits for the live question and goes only to the same one. */
    private fun tapOnBackgroundCard(live: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", live)
        try {
            f.reconnected(); f.foreground(true)
            rule.runOnUiThread {
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                val p = checkNotNull(f.vm.pane("p1"))
                f.vm.onPaneText("fixture", p, com.billmongan.herdrdroid.herdr.Occupant.of(p), approval, android.os.SystemClock.elapsedRealtime())
                f.vm.openPane("p1")
            }
            f.show()
            rule.onNodeWithTag("card-checking", useUnmergedTree = true).assertIsDisplayed()
            f.afterSend = answered
            option("Yes").performClick()
            f.settle()
            f.test()
        } finally { rule.runOnUiThread { f.vm.clearForTest() } }
    }

    @Test fun aTapOnABackgroundCardGoesToTheSameLiveQuestion() = tapOnBackgroundCard(approval) { assertEquals(listOf("enter"), sent) }

    @Test fun aTapOnABackgroundCardNeverAnswersAnotherQuestion() = tapOnBackgroundCard(otherApproval) { assertEquals(emptyList<String>(), sent) }

    @Test fun anAnswerTappedOfflineIsSentOnceAfterTheReconnect() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), sent)
        rule.onNodeWithText("Will send when connected").assertIsDisplayed()
        assertNull("no notice for a normal wait", vm.notice)
        afterSend = answered
        rule.runOnUiThread { swapConnection(); reconnected() }
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aQuestionThatChangedWhileOfflineGetsNothing() = changedWhileOffline()

    /** 2.3.4: the line about the coordinator makes the card taller; what changed stays in view. */
    @Test fun whatChangedIsInViewWithALineAboutTheCoordinator() = changedWhileOffline {
        rule.runOnUiThread { vm.coordinatorSync.files["fixture"] = com.billmongan.herdrdroid.cogload.CoordinatorFile(name = "gone") }
        rule.waitForIdle()
        assertTrue(shown("question-advice"))
    }

    private fun changedWhileOffline(before: SuccessiveCardAnswerTest.Fixture.() -> Unit = {}) = run {
        show(); before(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        frame = otherApproval
        rule.runOnUiThread { reconnected() }
        // The card says it for a minute, and settle() lets more than that pass.
        drainWithTime { rule.waitForIdle(); shown("card-carried") || shown("held-answer-note") }
        assertEquals(emptyList<String>(), sent)
        // 2.3.4: it says what is different, in both notes. assertIsDisplayed says the same for a node that is missing and one out of view.
        val note = rule.onNode(hasText(" is different now.", substring = true))
        note.assertExists(rule.onAllNodes(hasTestTag("card-carried") or hasTestTag("held-answer-note"), useUnmergedTree = true).printToString())
        note.assertIsDisplayed()
        rule.onNodeWithText("Will send when connected").assertDoesNotExist()
        option("Yes").assertIsEnabled()
    }

    @Test fun aQuestionThatIsGoneGetsNothingAndSaysSo() = run {
        show(); offline()
        option("Yes").performClick()
        frame = answered
        rule.runOnUiThread { reconnected() }
        settle()
        assertEquals(emptyList<String>(), sent)
        assertTrue("${vm.lastToast}", "no longer on the screen" in vm.lastToast.orEmpty())
    }

    /** 2.3.6 (the user: "it sits with the button greyed out like it is thinking about sending"). */
    @Test fun theTappedRowSaysSendingAndThenSentWhileTheAgentStillDrawsTheQuestion() = run {
        show()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var waiting = false
        vm.submitReceiptPause = { waiting = true; gate.await() }
        var atTheCheck: String? = null
        beforeCheck = { atTheCheck = vm.heldTitle(vm.heldAnswer("fixture", "p1")) }
        option("Yes").performClick()
        drainWithTime { waiting }
        rule.waitForIdle()
        assertEquals("not called sent before the computer took it", "Sending\u2026", atTheCheck)
        rule.onNodeWithTag("card-title", useUnmergedTree = true).assertTextContains("Sent, waiting for Claude", substring = true)
        option("Yes").assertTextContains("\u2713 Sent", substring = true)
        rule.onNodeWithText("\u2713 Sending\u2026", substring = true).assertDoesNotExist()
        assertEquals("one tap, one set of keys", listOf("enter"), sent)
        frame = answered
        gate.complete(Unit)
        settle()
        assertEquals(listOf("enter"), sent)
        assertNull(vm.heldAnswer("fixture", "p1"))
    }

    @Test fun aLinkLostAfterTheKeysIsNeverSentAgain() = run {
        show()
        dropLinkOnKeys = "enter"
        option("Yes").performClick()
        drainWithTime { !vm.answerInFlight("p1") }
        rule.waitForIdle()
        // 2.2.32: nothing can tell yet, so the card says only that the app checks.
        rule.onNodeWithTag("card-title", useUnmergedTree = true).assertTextContains("Checking", substring = true)
        // The same question is still there after the reconnect: still nothing more goes.
        rule.runOnUiThread { reconnected() }
        drainWithTime { rule.waitForIdle(); vm.heldAnswer("fixture", "p1")?.phase == AnswerPhase.DROPPED }
        rule.waitForIdle()
        // 2.2.20: both the title and the tapped option say it may have gone, not "not sent".
        rule.onNodeWithTag("card-title", useUnmergedTree = true).assertTextContains("May have been sent", substring = true)
        option("Yes").assertTextContains("may have been sent", substring = true)
        assertEquals(listOf("enter"), sent)
    }

    /** 2.3.2: a dropped tap with no words of his own goes by itself after a few seconds on the open question. */
    @Test fun aDroppedTapGoesByItselfAfterAWhile() = run {
        show()
        frame = otherApproval
        option("Yes").performClick()
        drainWithTime { rule.waitForIdle(); shown("held-answer-note") }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        rule.waitForIdle()
        drainWithTime { vm.heldAnswer("fixture", "p1") == null }
        rule.onNodeWithTag("held-answer-note", useUnmergedTree = true).assertDoesNotExist()
    }

    /** 2.3.2: typed words stay until he taps OK, even after the same wait. */
    @Test fun aDroppedTypedAnswerKeepsItsWords() = run(multi) {
        show(); offline()
        option("Type something else").performClick()
        rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Custom tab two")
        rule.onNodeWithTag("chat-typed-answer-send").performClick()
        rule.waitForIdle()
        frame = approval
        rule.runOnUiThread { reconnected() }
        drainWithTime { rule.waitForIdle(); shown("held-answer-note") }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        rule.waitForIdle()
        checkNotNull(vm.heldAnswer("fixture", "p1")) { "typed words stay until he taps OK" }
        rule.onNodeWithTag("held-answer-note", useUnmergedTree = true).assertExists()
    }

    /** 2.3.2: on another pane the dropped line stays, which is the case its own comment is about. */
    @Test fun aDroppedTapWaitsWhileHeIsElsewhere() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        frame = otherApproval
        rule.runOnUiThread { reconnected() }
        drainWithTime { rule.waitForIdle(); shown("held-answer-note") }
        rule.runOnUiThread { vm.screen = Screen.Home }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        rule.waitForIdle()
        checkNotNull(vm.heldAnswer("fixture", "p1")) { "the line stays while he is on another pane" }
        rule.onNodeWithTag("held-answer-note", useUnmergedTree = true).assertExists()
    }

    /** 2.3.2: the lock keeps the scroll places, so unlocking does not jump every chat to the bottom. */
    @Test fun theLockKeepsTheScrollPlaces() = run {
        show()
        val pane = checkNotNull(vm.pane("p1"))
        val before = vm.viewPlaces.of("fixture", "p1", pane)
        rule.runOnUiThread { vm.refreshAppLock(needsUnlock = true) }
        assertSame("the place survives the lock", before, vm.viewPlaces.of("fixture", "p1", pane))
    }

    /** 2.3.2: a reconnect that mints a new terminal id keeps the place while the session and agent match. */
    @Test fun aNewTerminalIdKeepsThePlace() = run {
        show()
        val pane = checkNotNull(vm.pane("p1"))
        val seeded = pane.copy(terminalId = "t1", sessionId = pane.sessionId ?: "s1")
        val before = vm.viewPlaces.of("fixture", "p1", seeded)
        assertSame("the same session on a new terminal id", before, vm.viewPlaces.of("fixture", "p1", seeded.copy(terminalId = "t2")))
        assertNotSame("a new session still starts afresh", before, vm.viewPlaces.of("fixture", "p1", seeded.copy(sessionId = "s2")))
    }

    @Test fun cancelDropsAHeldAnswer() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("held-answer-cancel").performClick()
        rule.runOnUiThread { reconnected() }
        settle()
        assertEquals(emptyList<String>(), sent)
        rule.onNodeWithText("Will send when connected").assertDoesNotExist()
    }

    @Test fun anotherTapWhileHeldChangesTheAnswer() = run {
        show(); offline()
        option("Yes").performClick()
        rule.waitForIdle()
        option("No").performClick()
        rule.waitForIdle()
        afterSend = answered
        rule.runOnUiThread { reconnected() }
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("down enter"), sent)
    }

    @Test fun leavingTheScreenWhileSendingStillSends() = run {
        show()
        slowReads = 1; delayReadsMs = 300
        afterSend = answered
        option("Yes").performClick()
        rule.runOnUiThread { vm.screen = Screen.Home }
        drainWithTime { sent.isNotEmpty() }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    /** 2.2.32: the first tick waits; one answer is kept per pane, so nothing after it is taken and Next can't go without it. */
    @Test fun ticksThenNextWithNoLinkKeepTheFirstTickOnly() = run(multi) {
        show(); offline()
        for (tap in listOf("Option A", "Option B")) { option(tap).performClick(); rule.waitForIdle() }
        // 2.3.5: the keys show only when asked for, in the card's menu.
        rule.onNodeWithTag("card-menu").performScrollTo().performClick()
        rule.onNodeWithTag("card-keys").performClick(); rule.waitForIdle()
        option("Enter -> Next").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Will send when connected").assertExists()
        val held = checkNotNull(vm.heldAnswer("fixture", "p1"))
        assertTrue("${held.choice}", "Option A" in held.choice?.label.orEmpty())
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aTypedAnswerToAFormKeepsItsWords() = run(multi) {
        show(); offline()
        option("Type something else").performClick()
        rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Custom tab two")
        rule.onNodeWithTag("chat-typed-answer-send").performClick()
        rule.waitForIdle()
        // 2.2.32: it waits for the link with its words, like any other answer.
        rule.onNodeWithText("Will send when connected").assertExists()
        assertEquals("Custom tab two", (vm.heldAnswer("fixture", "p1")?.act as? AnswerAct.Typed)?.text)
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun anotherAgentInThePaneNeverGetsTheAnswer() = run {
        show(); offline()
        option("Yes").performClick()
        terminal = "t2"
        rule.runOnUiThread { status(Status.NEEDS_YOU); reconnected() }
        settle()
        assertEquals(emptyList<String>(), sent)
        // 2.3.5: it waited, so its line stays on the card until it is read; a toast could be missed.
        assertEquals(OCCUPANT_REFUSAL, vm.heldAnswer("fixture", "p1")?.note)
    }

    @Test fun anApprovalThatCannotBeReadInFullIsNotSent() = run {
        show(); offline()
        option("Yes").performClick()
        // The pane is short now: the command's rows are off the top.
        frame = approval.lines().drop(32).joinToString("\n")
        rule.runOnUiThread { reconnected() }
        settle(8_000)
        assertEquals(emptyList<String>(), sent)
        rule.onNodeWithText("Will send when connected").assertDoesNotExist()
    }

    @Test fun aQuestionAnsweredElsewhereIsNotShownFromMemory() = run {
        rule.runOnUiThread {
            vm.screen = Screen.Home
            status(Status.WORKING); pollTerminalPaneStatus()
            status(Status.NEEDS_YOU); pollTerminalPaneStatus()
            vm.openPane("p1")
        }
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        assertTrue("an old card is not drawn", !shown("choice-label-focused"))
    }

    /** Seen on the emulator: output above pushed the card down and a finger aimed at one option pressed the other. */
    @Config(qualifiers = "w360dp-h900dp")
    @Test fun newOutputAboveDoesNotMoveTheCardInTheScreenChat() {
        fun output(n: Int) = (1..n).joinToString("") { "● Step $it of the build finished.\n\n" } + approval
        run(output(30)) {
            show()
            readTerminal(); rule.waitForIdle()
            rule.onRoot().performTouchInput {
                down(Offset(width / 2f, height * 0.4f)); repeat(6) { advanceEventTime(16); moveBy(Offset(0f, 12f)) }
                advanceEventTime(300); up()
            }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
            val was = option("No").getUnclippedBoundsInRoot()
            frame = output(33)
            readSelectedPane(); readTerminal()
            rule.waitForIdle()
            assertEquals("the option stays under the finger", was.top.value, option("No").getUnclippedBoundsInRoot().top.value, 2f)
            rule.onRoot().performTouchInput { click(Offset(width / 2f, (was.top.value + was.bottom.value) / 2 * density)) }
            afterSend = answered
            settle()
            assertTrue("aimed at No, sent $sent", sent.isEmpty() || sent == listOf("down enter"))
        }
    }

    /** The same while the chat follows its end: redraws, a running timer and new output never move the options. */
    @Config(qualifiers = "w360dp-h900dp")
    @Test fun redrawsNeverMoveTheOptionsInTheScreenChat() {
        fun output(n: Int) = (1..n).joinToString("") { "● Step $it of the build finished.\n\n" } + "✻ Working (${n}s)\n\n" + approval
        run(output(30)) {
            show()
            readTerminal(); settle()
            val was = option("No").getUnclippedBoundsInRoot().top.value
            for (n in 31..40) {
                frame = output(n)
                readSelectedPane(); readTerminal()
                rule.waitForIdle()
                assertEquals("redraw $n", was, option("No").getUnclippedBoundsInRoot().top.value, 2f)
            }
        }
    }
}
