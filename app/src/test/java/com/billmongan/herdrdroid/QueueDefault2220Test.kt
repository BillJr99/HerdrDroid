package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 2.2.20 ("Send when ready should be the default ... no need for toast just let me long press a queued
 * message"): Send to a busy agent queues the message without asking, and its row's long press does the rest.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QueueDefault2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private companion object {
        fun res(path: String) = checkNotNull(QueueDefault2220Test::class.java.getResource(path)).readText().replace("\r", "").trimEnd()
        val busy = res("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi")
        val idle = res("/captures/claude-2214-composer/ordinary-after-cancel.txt")
        val question = res("/captures/claude-2214-composer/question.txt")
        const val TITLE = "Queued: sends when ready"
        const val ON_ITS_WAY = "already on its way"
        const val WAITING = "Queued, waiting to connect"
        const val QUEUE = "Queue (send when ready)"
    }

    @org.junit.Before fun plainSeal() {
        // The Android Keystore is not in Robolectric (as in ComposerDraft227Test).
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun screen(agent: String = "claude", status: Status = Status.WORKING, frame: String = busy, terminal: Boolean = false,
                       test: SendNowVm227Test.Fixture.() -> Unit) {
        lateinit var f: SendNowVm227Test.Fixture
        try {
            rule.runOnUiThread {
                f = SendNowVm227Test.Fixture(agent, frame)
                // No log read or sweep may go past the fake to a real connection.
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                // Behind with Watching on: the queue reads no list itself, so each [passes] step brings Watching's.
                f.state("foreground", false)
                f.state("watching", true)
                f.vm.holdReconnectForTest()
                f.status(status)
                f.vm.openPane("p1")
                f.shown()
            }
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            if (terminal) {
                rule.onNodeWithContentDescription("More").performClick()
                rule.onNodeWithText("Terminal view").performClick()
            }
            f.up()
            f.test()
        } finally { rule.runOnUiThread { f.vm.clearForTest() } }
    }

    private fun SendNowVm227Test.Fixture.up() { rule.runOnUiThread { state("link", Link.CONNECTED) }; rule.waitForIdle() }

    /** Several passes of the queue's own check. */
    private fun SendNowVm227Test.Fixture.passes(n: Int = 3) = repeat(n) {
        up()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_200))
        watchReads()
        Thread.sleep(10)
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    /** The pane list as Watching reads it. */
    private fun SendNowVm227Test.Fixture.watchReads() {
        val read = vm.viewModelScope.launch { vm.refreshPanes() }
        val end = System.nanoTime() + 5_000_000_000L
        while (!read.isCompleted && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(1) }
        assertTrue("the list was read", read.isCompleted)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun SendNowVm227Test.Fixture.until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000L
        var step = 0
        while (!done()) {
            if (System.nanoTime() >= end) fail("$what: writes=$writes queued=${vm.queued} pending=${vm.pendingSends}")
            up()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            if (++step % 10 == 0) watchReads()
            Thread.sleep(2)
        }
        rule.waitForIdle()
    }

    private fun SendNowVm227Test.Fixture.type(text: String) { rule.runOnUiThread { vm.setComposerDraft("p1", text) }; up() }

    /** Types [text] in the message box and taps the blue button, whichever form it has. */
    private fun SendNowVm227Test.Fixture.tapBlue(text: String) {
        type(text)
        tapSendButton()
    }

    private fun tapSendButton() {
        val round = rule.onAllNodes(hasContentDescription("Send") and hasClickAction())
        if (round.fetchSemanticsNodes().isNotEmpty()) round.onFirst().performClick()
        else rule.onNode((hasText("Send") or hasText("Queue")) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    /** Leaves [text] for when the agent is ready: Queue in the send menu (2.2.32), or the button when it queues by itself. */
    private fun SendNowVm227Test.Fixture.send(text: String) {
        type(text)
        val arrow = rule.onAllNodes(hasContentDescription("Send options"))
        if (arrow.fetchSemanticsNodes().isEmpty()) return tapBlue(text)
        arrow.onFirst().performClick()
        val queue = rule.onAllNodes(hasText(QUEUE) and hasAnyAncestor(isPopup()))
        if (queue.fetchSemanticsNodes().isNotEmpty()) { queue.onFirst().performClick(); rule.waitForIdle() }
        else { arrow.onFirst().performClick(); tapBlue(text) }
    }

    private fun row(text: String) = rule.onNode(hasText(text) and
        androidx.compose.ui.test.SemanticsMatcher("has a long press") { it.config.getOrNull(SemanticsActions.OnLongClick) != null })
    private fun hold(text: String) { row(text).performSemanticsAction(SemanticsActions.OnLongClick); rule.waitForIdle() }
    private fun menu(label: String) = rule.onNode(hasText(label) and hasAnyAncestor(isPopup()))
    private fun SendNowVm227Test.Fixture.becomes(status: Status, frame: String = idle) = rule.runOnUiThread { this.frame = frame; status(status); shown() }
    private fun SendNowVm227Test.Fixture.prompts() = writes.filter { it.startsWith("prompt:") || it.startsWith("text:") || it.startsWith("submit:") }

    private fun assertInlineOnly(text: String) {
        rule.onAllNodesWithText(text).assertCountEquals(1)
        rule.onNode(hasText(text) and hasAnyAncestor(hasTestTag("chat-queue"))).assertExists()
        listOf("Send immediately", "Send when ready", "Remove").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun busyCodexOffersFreshCheckBeforeAnyWrite() = screen(agent = "codex", frame = "Codex is working") {
        send("later on codex")
        assertInlineOnly("later on codex")
        hold("later on codex")
        menu("Send when ready").assertDoesNotExist()
        menu("Send immediately").performClick()
        rule.onAllNodesWithText("later on codex").assertCountEquals(1)
        assertFalse(vm.queued.single().steerWhenReady)
        assertNull(vm.notice)
        assertNotNull(vm.sendNowConfirm)
        assertTrue(writes.isEmpty())
    }

    @Test fun chatQueueShowsOneBubbleWithGuardedActionsEvenForBusyPi() = screen(agent = "pi", frame = "pi is working") {
        send("later on pi")
        rule.onAllNodesWithText("later on pi").assertCountEquals(1)
        rule.onNode(hasText("later on pi") and hasAnyAncestor(hasTestTag("chat-queue"))).assertExists()
        rule.onNodeWithText(TITLE).assertDoesNotExist()
        hold("later on pi")
        listOf("Send immediately", "Edit", "Copy", "Share", "Remove").forEach { menu(it).assertExists() }
        menu("Send immediately").performClick()
        passes(2)
        rule.onNodeWithText("can't take a message while it works", substring = true).assertExists()
        assertTrue(writes.isEmpty())
        assertEquals(listOf("later on pi"), vm.queued.map { it.text })
    }

    @Test fun waitingMessageOffersAccessibleActionsAndUndoKeepsNewTyping() = screen {
        send("remember me")
        type("new draft")
        val actions = row("remember me").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertEquals(listOf("Send immediately", "Edit", "Remove"), actions.map { it.label })
        rule.runOnUiThread { assertTrue(actions.last().action()) }
        rule.waitForIdle()
        rule.onNodeWithText("remember me").assertDoesNotExist()
        rule.onNodeWithText("Undo").performClick()
        rule.waitForIdle()
        assertEquals("new draft\nremember me", vm.composerDraft("p1"))
        assertTrue(vm.queued.isEmpty())
        assertTrue(writes.isEmpty())
        rule.onNodeWithText("Undo").assertDoesNotExist()
    }

    @Test fun queueHintAppearsOnlyForTheFirstWait() = screen {
        val prefs = ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSharedPreferences("queue-hints", 0)
        prefs.edit().remove("longPress").apply()
        send("first wait")
        val hint = rule.onNodeWithText("Long-press a waiting message for options.")
        hint.assertExists()
        hold("first wait")
        menu("Remove").performClick()
        rule.waitForIdle()
        send("another wait")
        hint.assertDoesNotExist()
    }

    @Test fun transcriptQueueIsPartOfChatAndRemoveKeepsTheOtherBubble() = screen {
        rule.runOnUiThread {
            vm.transcriptPane = "p1"
            state("transcriptState", TranscriptMode.ON)
            state("transcriptItems", emptyList<com.billmongan.herdrdroid.transcript.Item>())
        }
        rule.onNodeWithText("No messages in this session yet.").assertExists()
        send("first bubble")
        send("second bubble")
        assertInlineOnly("second bubble")
        rule.onNodeWithText("No messages in this session yet.").assertDoesNotExist()
        rule.onNode(hasText("second bubble") and hasAnyAncestor(hasTestTag("chat-queue"))).assertExists()
        hold("first bubble")
        menu("Remove").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("first bubble").assertDoesNotExist()
        rule.onAllNodesWithText("second bubble").assertCountEquals(1)
        assertEquals(listOf("second bubble"), vm.queued.map { it.text })
        assertTrue(writes.isEmpty())
    }

    @Test fun sendToABusyAgentQueuesWithNoDialogAndNoNoteThenGoesOnce() = screen {
        send("look at this next")
        assertInlineOnly("look at this next")
        assertEquals(listOf("look at this next"), vm.queued.map { it.text })
        assertTrue("nothing typed while it works: $writes", writes.isEmpty())
        assertNull("no toast", vm.notice)
        assertEquals(0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        rule.onNodeWithText("Waiting").assertExists()
        assertEquals("the box is free for the next message", "", vm.composerDraft("p1"))
        passes(2)
        assertTrue(writes.isEmpty())
        becomes(Status.IDLE)
        until("sent once ready") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:look at this next"), prompts())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun sendToAnIdleAgentStillGoesAtOnce() = screen(status = Status.IDLE, frame = idle) {
        send("right away")
        assertTrue(vm.queued.isEmpty())
        until("sent") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:right away"), prompts())
    }

    /** 2.2.32: the blue button reaches a working agent now, and Queue is in the menu. */
    @Test fun theBlueButtonSteersAWorkingClaude() = screen {
        tapBlue("change course")
        until("steered") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:change course"), prompts())
        assertTrue(vm.queued.isEmpty())
        assertEquals("no question", 0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    @Test fun theBlueButtonSteersAWorkingPi() = screen(agent = "pi", frame = "pi is working") {
        tapBlue("look here first")
        until("steered") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:look here first"), prompts())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun theBlueButtonSteersAWorkingCodex() = screen(agent = "codex", frame = "Codex is working") {
        tapBlue("two lines\nof guidance")
        until("steered") { prompts().isNotEmpty() }
        assertEquals(1, prompts().size)
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun queueInTheMenuWaitsForTheTurnToEnd() = screen {
        type("after this")
        rule.onNodeWithContentDescription("Send options").performClick()
        menu(QUEUE).performClick()
        passes(2)
        assertTrue("nothing typed while it works: $writes", writes.isEmpty())
        assertInlineOnly("after this")
        assertEquals("", vm.composerDraft("p1"))
        becomes(Status.IDLE)
        until("sent once ready") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:after this"), prompts())
    }

    /** A Codex row the user queued on purpose is not steered by the queue's own passes. */
    @Test fun queueInTheMenuKeepsACodexMessageForTheNextTurn() = screen(agent = "codex",
        frame = res("/screens/codex/live-2026-11-26-busy/empty.ansi")) {
        type("after this turn")
        rule.onNodeWithContentDescription("Send options").performClick()
        menu(QUEUE).performClick()
        rule.runOnUiThread { state("foreground", true); vm.queuePass() }
        passes(2)
        assertTrue("not steered: $writes", writes.isEmpty())
        assertEquals(listOf("after this turn"), vm.queued.map { it.text })
    }

    /** Grok holds a typed message until its turn ends, and its only faster key cancels the turn: the app's queue keeps it. */
    @Test fun onePressSurvivesAnIdleToWorkingChange() = screen(agent = "grok", status = Status.IDLE, frame = idle) {
        type("one tap")
        rule.onNode(hasContentDescription("Send") and hasClickAction()).performTouchInput { down(center) }
        becomes(Status.WORKING, "grok is working")
        rule.waitForIdle()
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("one tap"), vm.queued.map { it.text })
        assertTrue(vm.composerDraft("p1").isEmpty())
        assertTrue(writes.isEmpty())
        becomes(Status.IDLE)
        until("delivered once") { prompts().isNotEmpty() }
        passes()
        assertEquals(1, prompts().size)
    }

    @Test fun anAgentWithNoSteerPathKeepsSendAndWaits() = screen(agent = "grok", frame = "grok is working") {
        type("later on grok")
        rule.onNode(hasText("Send") and hasClickAction()).performClick()
        rule.waitForIdle()
        assertInlineOnly("later on grok")
        passes(2)
        assertTrue("nothing typed: $writes", writes.isEmpty())
    }

    /** Agents refuse or misread most slash commands mid-turn, so one still waits. */
    @Test fun aSlashCommandStillWaitsForAWorkingAgent() = screen {
        type("/compact")
        rule.onNode(hasText("Send") and hasClickAction()).performClick()
        rule.waitForIdle()
        assertEquals(listOf("/compact"), vm.queued.map { it.text })
        assertTrue(writes.isEmpty())
    }

    /** A question that is open on the fresh read holds a steered message: nothing is typed, and it goes after the answer. */
    @Test fun aSteerThatMeetsAQuestionIsKeptAndGoesAfterIt() = screen {
        rule.runOnUiThread { frame = question }
        tapBlue("not into the dialog")
        passes(1)
        assertTrue("never typed into the prompt: $writes", writes.isEmpty())
        rule.onAllNodesWithText("not into the dialog").assertCountEquals(1)
        becomes(Status.IDLE)
        until("after the answer") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:not into the dialog"), prompts())
    }

    @Test fun severalMessagesGoInTheOrderWritten() = screen {
        listOf("first", "second", "third").forEach { send(it) }
        assertEquals(listOf("first", "second", "third"), vm.queued.map { it.text })
        becomes(Status.IDLE)
        // A new message while others still wait goes behind them, though the agent is idle now.
        send("fourth")
        until("all sent") { prompts().size >= 4 }
        passes()
        assertEquals(listOf("first", "second", "third", "fourth").map { "prompt:$it" }, prompts())
    }

    @Test fun theLongPressHasALabelForTalkBackAnd48dpAndTheActions() = screen {
        send("options please")
        val node = row("options please")
        assertEquals("Message options", node.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        node.assertHeightIsAtLeast(48.dp)
        hold("options please")
        listOf("Send immediately", "Edit", "Copy", "Remove").forEach { menu(it).assertExists() }
        menu("Remove").performClick()
        becomes(Status.IDLE)
        passes()
        assertTrue(vm.queued.isEmpty())
        assertTrue("removed, so never sent: $writes", writes.isEmpty())
    }

    @Test fun editTakesTheMessageBackIntoTheBoxBelowWhatIsTyped() = screen {
        send("fix me")
        rule.runOnUiThread { vm.setComposerDraft("p1", "typed since") }
        hold("fix me")
        menu("Edit").performClick()
        rule.waitForIdle()
        assertTrue(vm.queued.isEmpty())
        assertEquals("typed since\nfix me", vm.composerDraft("p1"))
        becomes(Status.IDLE)
        passes()
        assertTrue(writes.isEmpty())
    }

    @Test fun removeOnAMessageBeingSentSaysSoOnItsRowAndItGoesOnce() = screen {
        send("leaving now")
        becomes(Status.IDLE)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        promptGate = gate
        rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single()) }
        until("being typed") { prompting }
        // Every action at that moment: a second send, then Remove.
        rule.runOnUiThread { vm.queued.singleOrNull()?.let { vm.sendQueuedNow(it) } }
        hold("leaving now")
        menu("Remove").performClick()
        rule.waitForIdle()
        assertEquals("the row does not pretend it was removed", 1, vm.queued.size)
        rule.onNodeWithText(ON_ITS_WAY, substring = true).assertExists()
        assertNull(vm.notice)
        gate.complete(Unit)
        until("sent") { vm.queued.isEmpty() }
        passes()
        assertEquals(listOf("prompt:leaving now"), prompts())
    }

    @Test fun removeOnARowThatLeftMeanwhileSaysSoOnTheSentMessage() = screen {
        send("gone already")
        val old = vm.queued.single()
        becomes(Status.IDLE)
        until("sent") { prompts().isNotEmpty() }
        passes(1)
        assertTrue(vm.queued.isEmpty())
        rule.runOnUiThread { vm.cancelQueued(old) }
        assertNull("said on the message, not in a passing note", vm.notice)
        assertTrue(vm.pendingSends.toString(), vm.pendingSends.single().toString().contains(ON_ITS_WAY))
        assertEquals(1, prompts().size)
    }

    @Test fun messagesSentDuringAQuestionWaitInOrderUntilTheTerminalClosesIt() =
        screen(status = Status.NEEDS_YOU, frame = question) {
            rule.onNodeWithText("Send after the question").assertExists()
            tapBlue("first follow-up")
            tapBlue("second follow-up")
            passes()
            assertTrue("never typed into the prompt: $writes", writes.isEmpty())
            assertEquals("", vm.composerDraft("p1"))
            assertEquals(listOf("first follow-up", "second follow-up"), vm.queued.map { it.text })
            rule.runOnUiThread {
                val restored = AppViewModel(ApplicationProvider.getApplicationContext())
                try {
                    assertEquals(listOf("first follow-up", "second follow-up"), restored.queued.map { it.text })
                    assertTrue(restored.queued.all { it.occupant?.terminalId == terminal && it.stuck })
                } finally { restored.clearForTest() }
            }
            becomes(Status.IDLE)
            until("both messages after the answer") { prompts().size >= 2 }
            passes()
            assertEquals(listOf("prompt:first follow-up", "prompt:second follow-up"), prompts())
        }

    @Test fun aQuestionHoldsTheMessageAndSendImmediatelySaysWhyOnTheRow() = screen {
        send("not into the dialog")
        becomes(Status.NEEDS_YOU, question)
        passes()
        assertTrue("never typed into the prompt: $writes", writes.isEmpty())
        // The queued bubble now scrolls with Chat. Bring it back above the open question before tapping.
        row("not into the dialog").performScrollTo().assertIsDisplayed()
        hold("not into the dialog")
        menu("Send immediately").assertIsEnabled().performClick()
        val why = "Answer the pending question before sending."
        until("queued row explains the hold") { vm.queued.singleOrNull()?.note == why }
        assertTrue(writes.isEmpty())
        assertNull("no passing note", vm.notice)
        assertEquals("not into the dialog", vm.queued.single().text)
        val held = vm.queued.single()
        rule.onNode(hasText(held.text) and hasText(why)).performScrollTo().assertIsDisplayed()
        becomes(Status.IDLE)
        until("delivery receipt after the answer") {
            vm.deliveryHistoryShown(held.serverId, held.paneId).any {
                it.id == held.id && it.text == held.text && it.state == DeliveryState.DELIVERED
            }
        }
        passes()
        assertEquals(listOf("prompt:not into the dialog"), prompts())
        assertTrue(vm.queued.none { it.id == held.id })
        row(held.text).assertDoesNotExist()
    }

    @Test fun sendImmediatelyChecksThePaneEvenWhenTheTerminalStillShowsAQuestion() =
        screen(status = Status.NEEDS_YOU, frame = question, terminal = true) {
            rule.onNode(hasSetTextAction() and hasText("Send after the question")).performTextInput("queued follow-up")
            tapSendButton()
            assertEquals("queued follow-up", vm.queued.single().text)
            rule.onNodeWithText("Send immediately").assertDoesNotExist()
            hold("queued follow-up")
            val sendNow = menu("Send immediately").assertIsEnabled()
            rule.onNodeWithText("Answer the question first", substring = true).assertExists()
            assertTrue(writes.isEmpty())
            frame = idle // Only the tap's fresh read sees this. Leave the displayed card and status alone.
            sendNow.performClick()
            until("queued message sent") { writes.isNotEmpty() }
            passes()
            // The screen cleared, but NEEDS_YOU still requires a guarded pane run.
            assertEquals(listOf("submit:queued follow-up"), writes)
        }

    private fun forceHeldMessage(fresh: String) = screen(status = Status.NEEDS_YOU, frame = question) {
        rule.runOnUiThread {
            state("pendingSends", listOf(AppViewModel.PendingSend(7, "p1", "held follow-up", System.currentTimeMillis(), 0,
                waiting = true, held = "a draft is in the pane", serverId = "fixture", recipient = vm.pane("p1"))))
        }
        rule.onNodeWithText("Force send immediately").assertDoesNotExist()
        rule.onNodeWithText("Answer the question first", substring = true).assertExists()
        hold("held follow-up")
        val sendNow = menu("Force send immediately").assertIsEnabled()
        assertTrue(writes.isEmpty())
        frame = fresh
        sendNow.performClick()
        if (fresh == question) {
            val why = waitingToSend("a question is open in it; answer it first")
            until("held row explains the hold") { vm.pendingSends.singleOrNull()?.said == why }
            assertEquals("held follow-up", vm.pendingSends.single().text)
            rule.onNode(hasText("held follow-up") and hasText(why)).assertExists()
            assertTrue("no keys or text into a question: $writes", writes.isEmpty())
        } else {
            until("held message sent") { writes.isNotEmpty() }
            passes()
            assertEquals(listOf("submit:held follow-up"), writes)
        }
    }

    @Test fun forceSendKeepsTheHeldMessageWhenTheQuestionIsStillOpen() = forceHeldMessage(question)
    @Test fun forceSendSendsTheHeldMessageOnceWhenTheCardIsStale() = forceHeldMessage(idle)

    @Test fun aMessageNeverGoesToAnotherAgentAndComesBackToTheBox() = screen {
        send("for claude only")
        rule.runOnUiThread { agent = "codex"; terminal = "t2" }
        becomes(Status.IDLE)
        passes(4)
        assertTrue("never typed to codex: $writes", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals("for claude only", vm.composerDraft("p1"))
    }

    @Test fun automaticReturnSurvivesTwoRestartsAndRespectsEditsAndClear() = screen {
        send("first")
        send("second")
        rule.runOnUiThread { vm.setComposerDraft("p1", "draft"); agent = "codex"; terminal = "t2" }
        becomes(Status.IDLE)
        passes(4)
        assertEquals("draft\nfirst\nsecond", vm.composerDraft("p1"))
        assertReturned("p1", "draft\nfirst\nsecond")
        rule.runOnUiThread { vm.setComposerDraft("p1", "edited") }
        assertReturned("p1", "edited")
        rule.runOnUiThread { vm.clearComposerDraft("p1") }
        assertReturned("p1", null)
    }

    private fun assertReturned(pane: String, expected: String?) = rule.runOnUiThread {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val store = app.getSharedPreferences("composer-drafts", android.content.Context.MODE_PRIVATE)
        repeat(2) {
            // The ordinary draft has expired by the second restart.
            if (it == 1) store.edit().remove("sealed").commit()
            val next = AppViewModel(app)
            try {
                assertTrue(next.queued.isEmpty())
                assertEquals(expected, next.composerDrafts["fixture|$pane"])
            } finally { next.clearForTest() }
        }
    }

    @Test fun aClearedClaudeStillGetsItsQueuedMessage() = screen {
        send("after the clear")
        // /clear and a restarted terminal keep the agent: today's rule.
        rule.runOnUiThread { terminal = "t2" }
        becomes(Status.IDLE)
        until("sent") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:after the clear"), prompts())
    }

    @Test fun aHeldMessageIsNotForceSentToAnotherAgent() = screen(status = Status.IDLE, frame = idle) {
        val claude = checkNotNull(vm.pane("p1"))
        rule.runOnUiThread {
            state("pendingSends", listOf(AppViewModel.PendingSend(7, "p1", "held for claude", System.currentTimeMillis(), 0,
                waiting = true, held = "a draft is in the pane", serverId = "fixture", recipient = claude)))
            agent = "codex"; terminal = "t2"
        }
        becomes(Status.IDLE)
        up()
        rule.runOnUiThread { vm.forceSendPending(7) }
        passes(1)
        assertTrue("never typed to codex: $writes", writes.isEmpty())
        assertTrue(vm.pendingSends.isEmpty())
        assertEquals("held for claude", vm.composerDraft("p1"))
    }

    @Test fun aRefusedSendShowsOnTheRow() = screen {
        send("will be refused")
        becomes(Status.IDLE)
        failSends = true
        up()
        rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single()) }
        until("refused") { vm.queued.singleOrNull()?.let { it.tries > 0 && !it.sending } == true }
        // 2.2.32: it waits and is tried again by itself, with no refusal on it.
        rule.onNodeWithText("will be refused").assertExists()
        rule.onNodeWithText("Not sent", substring = true).assertDoesNotExist()
        rule.runOnUiThread { assertFalse(vm.queued.single().needsTap) }
    }

    // -- No link ("waiting to connect should just show up as queued no need for a toast box") --

    private fun SendNowVm227Test.Fixture.down(link: Link = Link.OFFLINE) { rule.runOnUiThread { state("link", link) }; rule.waitForIdle() }

    /** As [send], with no link. */
    private fun SendNowVm227Test.Fixture.sendOffline(text: String, link: Link = Link.OFFLINE) {
        rule.runOnUiThread { vm.setComposerDraft("p1", text) }
        down(link)
        rule.onAllNodes((hasContentDescription("Send") or hasText("Send") or hasText("Execute")) and hasClickAction()).onFirst().performClick()
        rule.waitForIdle()
        down(link)
    }

    /** No toast, banner, pane notice or dialog says anything. */
    private fun SendNowVm227Test.Fixture.quiet() {
        assertNull("no note", vm.notice)
        assertNull("no error", vm.error)
        assertNull("no pane notice", vm.sendNoticeFor("p1"))
        assertEquals("no dialog", 0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        assertEquals("no banner about the message", 0, rule.onAllNodes(hasText("What you sent", substring = true)).fetchSemanticsNodes().size)
    }

    private fun SendNowVm227Test.Fixture.waitsThenGoes(text: String) {
        assertEquals(listOf(text), vm.queued.map { it.text })
        assertTrue(vm.pendingSends.toString(), vm.pendingSends.isEmpty())
        rule.onNodeWithText("Sending").assertExists()
        quiet()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
        assertTrue("nothing typed without a link: $writes", writes.isEmpty())
        until("sent once connected") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:$text"), prompts())
        assertTrue(vm.queued.isEmpty())
        quiet()
    }

    @Test fun aMessageWhileReconnectingIsAQueuedRowAndGoesOnceConnected() = screen(status = Status.IDLE, frame = idle) {
        sendOffline("while reconnecting", Link.RECONNECTING)
        assertEquals("the box is free", "", vm.composerDraft("p1"))
        hold("while reconnecting")
        listOf("Send immediately", "Edit", "Copy", "Share", "Remove").forEach { menu(it).assertExists() }
        menu("Copy").performClick()
        waitsThenGoes("while reconnecting")
    }

    @Test fun aMessageWhileOfflineIsAQueuedRowAndGoesOnceConnected() = screen(status = Status.IDLE, frame = idle) {
        sendOffline("while offline")
        waitsThenGoes("while offline")
    }

    @Test fun aMessageFromTerminalViewWaitsTheSameWay() = screen(status = Status.IDLE, frame = idle, terminal = true) {
        down()
        rule.runOnUiThread {
            assertEquals(AppViewModel.ComposerRoute.QUEUED, vm.sendComposerText(checkNotNull(vm.pane("p1")), "from terminal", null, null, terminalView = true))
        }
        rule.waitForIdle()
        waitsThenGoes("from terminal")
    }

    @Test fun sendAsSubagentWaitsTheSameWay() = screen(status = Status.IDLE, frame = idle) {
        down()
        rule.runOnUiThread { vm.sendAsSubagent(vm.pane("p1"), "look into it", null, terminalView = false) }
        rule.waitForIdle()
        down()
        assertEquals(1, vm.queued.size)
        rule.onNodeWithText("Sending").assertExists()
        quiet()
        assertTrue(writes.isEmpty())
    }

    @Test fun messagesWrittenOfflineGoInOrder() = screen(status = Status.IDLE, frame = idle) {
        listOf("one", "two").forEach { sendOffline(it) }
        until("both") { prompts().size >= 2 }
        passes()
        assertEquals(listOf("prompt:one", "prompt:two"), prompts())
    }

    @Test fun aMessageWrittenOfflineWaitsForAWorkingAgentToo() = screen(status = Status.IDLE, frame = idle) {
        sendOffline("not mid-turn")
        becomes(Status.WORKING, busy)
        passes()
        assertTrue("the agent works: $writes", writes.isEmpty())
        rule.onNodeWithText("Waiting").assertExists()
        becomes(Status.IDLE)
        until("once idle") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:not mid-turn"), prompts())
    }

    /** Send immediately with no link is not refused: the row goes on waiting, and even one that had failed goes by itself. */
    @Test fun sendImmediatelyOfflineKeepsTheRowQuietAndItGoesOnceConnected() = screen(status = Status.IDLE, frame = idle) {
        sendOffline("tapped offline")
        rule.runOnUiThread { state("queued", vm.queued.map { it.copy(needsTap = true, note = "Not sent: refused. Still queued.") }) }
        rule.waitForIdle()
        hold("tapped offline")
        menu("Send immediately").performClick()
        rule.waitForIdle()
        assertNull(vm.queued.single().note)
        waitsThenGoes("tapped offline")
    }

    /** The Force send question was open when the link went: its answer sends once connected. */
    @Test fun theForceSendAnswerOfflineKeepsTheRowQuiet() = screen {
        send("force me")
        hold("force me")
        menu("Send immediately").performClick()
        rule.waitForIdle()
        assertNotNull(vm.sendNowConfirm)
        down()
        rule.runOnUiThread { vm.confirmSendNow() }
        rule.waitForIdle()
        assertNull(vm.queued.single().note)
        rule.onNodeWithText("Sending").assertExists()
        quiet()
    }

    /** A message sent by the app itself (a retry after an error) has the same row and actions. */
    @Test fun aMessageTheAppSendsOfflineHasTheSameRow() = screen(status = Status.IDLE, frame = idle) {
        down()
        rule.runOnUiThread { vm.sendMessage(checkNotNull(vm.pane("p1")), "from a retry") }
        rule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        down()
        rule.onNodeWithText("Sending").assertExists()
        assertInlineOnly("from a retry")
        hold("from a retry")
        menu("Send immediately").performClick()
        rule.waitForIdle()
        assertNull("not refused", vm.pendingSends.single().said)
        hold("from a retry")
        listOf("Send immediately", "Edit", "Copy", "Share", "Remove").forEach { menu(it).assertExists() }
        quiet()
        assertTrue(writes.isEmpty())
    }

    /** A model change asked for with no link: a queued row, no note, and Remove drops it. */
    @Test fun aModelChangeOfflineIsAQueuedRowThatRemoveDrops() = screen(status = Status.IDLE, frame = idle) {
        down()
        rule.runOnUiThread { vm.runCommand("p1", "/model opus") }
        rule.waitForIdle()
        rule.onNodeWithText(WAITING).assertExists()
        rule.onNodeWithText("Change the model to opus").assertExists()
        quiet()
        assertTrue(vm.menuActionWaiting("p1"))
        rule.onNodeWithText("Remove").assertDoesNotExist()
        hold("Change the model to opus")
        menu("Remove").performClick()
        rule.waitForIdle()
        assertFalse(vm.menuActionWaiting("p1"))
        rule.onNodeWithText("Change the model to opus").assertDoesNotExist()
        passes()
        assertTrue("dropped: $writes", writes.isEmpty())
    }

    @Test fun aMessageWrittenOverABackgroundDrawerWaitsUntilItIsClosed() {
        // As SuccessiveCardAnswerTest's synthetic OpenCode drawer.
        val drawer = "Press ctrl+b to move running work to the background\nSubagents     Shell     Terminals\n" +
            "No background work\nesc     show inactive ctrl+a tabs"
        screen(agent = "opencode", status = Status.IDLE, frame = drawer) {
            send("after the drawer")
            assertEquals(listOf("after the drawer"), vm.queued.map { it.text })
            rule.onNodeWithText("Waiting").assertExists()
            passes()
            assertTrue("never typed into the drawer: $writes", writes.isEmpty())
            assertNull(vm.notice)
            becomes(Status.IDLE)
            until("sent after the drawer closed") { prompts().isNotEmpty() }
            passes()
            assertEquals(listOf("prompt:after the drawer"), writes)
            assertTrue(vm.queued.isEmpty())
        }
    }

    /** pi, Oh My Pi and OpenCode take no input while they work: the menu action types nothing and the row says so. */
    @Test fun sendImmediatelyOnAWorkingAgentThatTakesNoInputSaysSoOnTheRow() = screen(agent = "pi", frame = "pi is working") {
        send("after this step")
        hold("after this step")
        menu("Send immediately").performClick()
        passes(2)
        assertTrue("nothing typed: $writes", writes.isEmpty())
        rule.onNodeWithText("can't take a message while it works", substring = true).assertExists()
        assertNull(vm.notice)
        hold("after this step")
        menu("Copy").assertExists()
        menu("Send immediately").assertExists()
        assertEquals(listOf("after this step"), vm.queued.map { it.text })
    }

    @Test fun terminalViewQueuesTooAndShowsTheRow() = screen(terminal = true) {
        val pane: Pane = checkNotNull(vm.pane("p1"))
        rule.runOnUiThread {
            assertEquals(AppViewModel.ComposerRoute.QUEUED, vm.sendComposerText(pane, "from terminal", null, null, terminalView = true))
        }
        rule.waitForIdle()
        rule.onNodeWithText(TITLE).assertExists()
        rule.onNodeWithText("Send immediately").assertDoesNotExist()
        rule.onNodeWithText("Remove").assertDoesNotExist()
        hold("from terminal")
        listOf("Send immediately", "Edit", "Copy", "Remove").forEach { menu(it).assertExists() }
        menu("Edit").performClick()
        rule.waitForIdle()
        assertTrue(vm.queued.isEmpty())
        rule.onNodeWithText("from terminal").assertExists()
        assertTrue(writes.isEmpty())
        assertNull(vm.notice)
    }

    @Test fun recoveryPreservesCommandIdentityAndNeverOverwritesAnUnreadableQueue() = screen {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val prefs = app.getSharedPreferences("composer-drafts", android.content.Context.MODE_PRIVATE)
        val store = QueuedPromptStore(prefs)
        val target = checkNotNull(vm.pane("p1"))
        val command = AppViewModel.QueuedPrompt(1, "fixture", "p1", "! ls", target, occupant = target, command = true, sentAt = 1_790_000_000_000)
        val path = "Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt"
        assertTrue(store.save(listOf(command, command.copy(id = 2, text = path))))
        val locked = QueuedPromptStore(prefs)
        val open = DraftSeal.open
        try {
            DraftSeal.open = { error("locked") }
            assertTrue(runCatching { locked.load() }.isFailure)
        } finally { DraftSeal.open = open }
        assertFalse(locked.save(emptyList()))
        val back = store.load().single()
        assertTrue(back.command && back.stuck)
        assertTrue(checkNotNull(back.occupant).sameCardOccupant(target))
        assertTrue(checkNotNull(back.writtenFor).sameCardOccupant(target))
        assertEquals("! ls", back.text)
        assertEquals("a receipt after a restart is judged by when it was sent", 1_790_000_000_000, back.sentAt)
    }

    @Test fun queuedRowsSurviveDraftExpiryAndTwoRestartsUntilRemoved() = screen {
        send("first")
        send("second")
        rule.runOnUiThread {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            val prefs = app.getSharedPreferences("composer-drafts", android.content.Context.MODE_PRIVATE)
            val expired = org.json.JSONObject().put("at", System.currentTimeMillis() - 7 * 3600_000L)
                .put("drafts", org.json.JSONObject().put("fixture|p1", "expired"))
            prefs.edit().putString("sealed", android.util.Base64.encodeToString(expired.toString().toByteArray(), android.util.Base64.NO_WRAP)).commit()
            fun restart(check: (AppViewModel) -> Unit) {
                val next = AppViewModel(app)
                try { check(next) } finally { next.clearForTest() }
            }
            restart { next ->
                assertEquals(listOf("first", "second"), next.queued.map { it.text })
                assertTrue(next.queued.all { it.stuck && it.serverId == "fixture" && it.paneId == "p1" })
                assertTrue(next.cancelQueued(next.queued.first()))
            }
            restart { next ->
                assertEquals("second", next.queued.single().text)
                assertTrue(next.cancelQueued(next.queued.single()))
            }
            restart { assertTrue(it.queued.isEmpty()) }
        }
    }

    @Test fun automaticHandoffSurvivesDeathDuringTheReadAndClearsOnDelivery() = screen {
        send("do not lose me")
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        var during: AppViewModel.QueuedPrompt? = null
        duringRead = {
            val prefs = app.getSharedPreferences("composer-drafts", android.content.Context.MODE_PRIVATE)
            during = QueuedPromptStore(prefs).load().singleOrNull()
        }
        becomes(Status.IDLE)
        until("sent") { prompts().isNotEmpty() && vm.queued.isEmpty() }
        assertEquals("do not lose me", during?.text)
        assertTrue(during?.mayHaveSent == true && during?.stuck == true)
        rule.runOnUiThread {
            val next = AppViewModel(app)
            try { assertTrue(next.queued.isEmpty()) } finally { next.clearForTest() }
        }
    }

    @Test fun heldAndUnconfirmedMessagesComeBackTooButNeverASecretsPath() = screen {
        val now = System.currentTimeMillis()
        fun row(id: Long, text: String) = AppViewModel.PendingSend(id, "p1", text, now, 0, serverId = "fixture", recipient = vm.pane("p1"))
        send("queued")
        rule.runOnUiThread {
            state("queued", vm.queued.map { it.copy(mayHaveSent = true) })
            state("pendingSends", listOf(row(1, "held").copy(waiting = true), row(2, "offline").copy(awaitingLink = true),
                row(3, "unconfirmed").copy(undelivered = true), row(4, "already there"),
                row(5, "a path").copy(waiting = true, bound = AppViewModel.BoundSend(checkNotNull(vm.pane("p1")), "a path", restoreDraft = false))))
        }
        rule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("held\noffline\nunconfirmed", afterARestart { it.contains("held") })
    }

    /** The path of a secret is never saved, so after a restart the app says, once, that it was not sent. */
    @Test fun aSecretsPathHeldWhenAndroidEndedTheAppIsReportedOnce() = screen {
        val path = "Secret file: /home/u/.herdrdroid/secrets/20260101-000000-0a1b2c3d.txt"
        val held = AppViewModel.PendingSend(5, "p1", path, System.currentTimeMillis(), 0, serverId = "fixture", recipient = vm.pane("p1"), waiting = true,
            bound = AppViewModel.BoundSend(checkNotNull(vm.pane("p1")), path, restoreDraft = false))
        rule.runOnUiThread { state("pendingSends", listOf(held)) }
        rule.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        val said = "The app closed while the path of your secret waited to be sent, so it may not have been sent. Check the chat. The file is in ~/.herdrdroid/secrets on the computer."
        fun notices(): List<String> {
            var found = emptyList<String>()
            rule.runOnUiThread {
                val next = AppViewModel(ApplicationProvider.getApplicationContext<android.app.Application>())
                found = next.sendNotices.filter { it.serverId == "fixture" && it.paneId == "p1" }.map { it.text }
                next.clearForTest()
            }
            return found
        }
        until("saved, then said") { notices() == listOf(said) }
        assertEquals("said once", emptyList<String>(), notices())
    }

    /** The message box of a new app, once the last save (a moment after the change, on a background thread) is there. */
    private fun SendNowVm227Test.Fixture.afterARestart(done: (String) -> Boolean = { it.isNotEmpty() }): String {
        val store = ApplicationProvider.getApplicationContext<android.app.Application>()
        var back = ""
        val end = System.nanoTime() + 8_000_000_000L
        while (!done(back) && System.nanoTime() < end) {
            Thread.sleep(100)
            rule.runOnUiThread {
                val next = AppViewModel(store)
                try { next.let { n ->
                    @Suppress("UNCHECKED_CAST")
                    (AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(n)
                        as androidx.compose.runtime.MutableState<Any?>).value = vm.current
                    back = n.composerDraft("p1")
                    assertEquals("queued", n.queued.single().text)
                } } finally { next.clearForTest() }
            }
        }
        return back
    }

    // -- One queue per pane: messages, "! commands" and menu actions, strictly in the order asked for --

    private fun SendNowVm227Test.Fixture.model() { rule.runOnUiThread { vm.runCommand("p1", "/model opus") }; rule.waitForIdle() }

    @Test fun aModelChangeBeforeAMessageOfflineGoesFirst() = screen(status = Status.IDLE, frame = idle) {
        down()
        model()
        sendOffline("use opus for this")
        until("any") { prompts().isNotEmpty() }
        passes(4)
        assertEquals(listOf("prompt:/model opus", "prompt:use opus for this"), prompts())
    }

    @Test fun aModelChangeBetweenTwoMessagesGoesBetweenThem() = screen(status = Status.IDLE, frame = idle) {
        sendOffline("before")
        model()
        sendOffline("after")
        until("all") { prompts().size >= 3 }
        passes()
        assertEquals(listOf("prompt:before", "prompt:/model opus", "prompt:after"), prompts())
    }

    /** With the agent at work: a new session is a row that says why, and no note over the chat. */
    @Test fun aNewSessionOnABusyAgentIsAQueuedRowToo() = screen {
        send("first")
        rule.runOnUiThread { vm.newSession("p1") }
        send("second")
        assertEquals("Start a new session", vm.linkWaitFor("p1"))
        rule.onNodeWithText("Waits because", substring = true).assertExists()
        quiet()
        passes(2)
        assertTrue("$writes", writes.isEmpty())
        becomes(Status.IDLE)
        until("all") { prompts().size >= 3 }
        assertEquals(listOf("prompt:first", "prompt:/clear", "prompt:second"), prompts())
        assertNull(vm.linkWaitFor("p1"))
    }

    @Test fun aNewerMenuActionReplacesTheRowOfTheOfflineOne() = screen {
        down()
        model()
        assertEquals("Change the model to opus", vm.linkWaitFor("p1"))
        up()
        rule.runOnUiThread { vm.newSession("p1") }
        rule.waitForIdle()
        assertEquals("Start a new session", vm.linkWaitFor("p1"))
        rule.onNodeWithText("Change the model to opus").assertDoesNotExist()
    }

    @Test fun theSecondMessageWaitsUntilTheAgentIsReadyAgain() = screen {
        listOf("first", "second").forEach { send(it) }
        becomes(Status.IDLE)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        promptGate = gate
        until("first is being typed") { prompting }
        becomes(Status.WORKING, busy)
        promptGate = null
        gate.complete(Unit)
        until("first") { prompts().isNotEmpty() }
        passes(3)
        assertEquals(listOf("prompt:first"), prompts())
        assertEquals(listOf("second"), vm.queued.map { it.text })
        becomes(Status.IDLE)
        until("second") { prompts().size == 2 }
        assertEquals(listOf("prompt:first", "prompt:second"), prompts())
    }

    /** The list read while the first one was typed still says idle: the second waits for a newer one. */
    @Test fun theSecondMessageNeedsAListReadAfterTheFirstWent() = screen {
        listOf("first", "second").forEach { send(it) }
        becomes(Status.IDLE)
        until("first") { prompts().isNotEmpty() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        rule.waitForIdle()
        assertEquals(listOf("prompt:first"), prompts())
        // What is sent now goes behind it, though the old list says idle.
        send("third")
        assertEquals(listOf("second", "third"), vm.queued.map { it.text })
        until("all") { prompts().size == 3 }
        assertEquals(listOf("first", "second", "third").map { "prompt:$it" }, prompts())
    }

    @Test fun aRowThatNeedsATapHoldsTheLaterOnesOfItsPaneAndSaysSo() = screen {
        listOf("failed", "later").forEach { send(it) }
        rule.runOnUiThread { state("queued", vm.queued.map { if (it.text == "failed") it.copy(needsTap = true, note = "Not sent: refused. Still queued.") else it }) }
        becomes(Status.IDLE)
        passes(3)
        assertTrue("$writes", writes.isEmpty())
        rule.onNodeWithText("The message above needs your tap first.").assertExists()
        rule.runOnUiThread { vm.cancelQueued(vm.queued.first()) }
        until("the later one") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:later"), prompts())
    }

    /** It is marked, for the eye and for TalkBack, and the row behind it says so whatever its own last note was. */
    @Test fun aRowThatNeedsATapStandsOut() = screen {
        listOf("failed", "later").forEach { send(it) }
        val marked = androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Needs your tap")
        rule.onAllNodes(marked).assertCountEquals(0)
        rule.runOnUiThread { state("queued", vm.queued.map {
            if (it.text == "failed") it.copy(needsTap = true, note = "Not sent: refused. Still queued.") else it.copy(note = "Its own last note.") }) }
        rule.waitForIdle()
        rule.onAllNodes(marked).assertCountEquals(1)
        rule.onNodeWithText("The message above needs your tap first.").assertExists()
    }

    /** Only a tap can send it, so a model change does not wait for it, nor for the messages that wait behind it. */
    @Test fun aMenuActionDoesNotWaitForARowThatNeedsATap() = screen {
        listOf("failed", "later").forEach { send(it) }
        rule.runOnUiThread { state("queued", vm.queued.map { if (it.text == "failed") it.copy(mayHaveSent = true, note = "Check the agent.") else it }) }
        becomes(Status.IDLE)
        model()
        until("the model change") { prompts().isNotEmpty() }
        passes(2)
        assertEquals(listOf("prompt:/model opus"), prompts())
        assertNull(vm.linkWaitFor("p1"))
        assertEquals(listOf("failed", "later"), vm.queued.map { it.text })
    }

    /** Send immediately on a later row: the first one waits for a fresh list after it, as after any other. */
    @Test fun theFirstRowWaitsWhileALaterOneIsBeingSent() = screen {
        listOf("first", "second").forEach { send(it) }
        rule.runOnUiThread { state("queued", vm.queued.map { if (it.text == "second") it.copy(sending = true, leaving = true, sendingSince = System.currentTimeMillis()) else it }) }
        becomes(Status.IDLE)
        passes(3)
        assertTrue("$writes", writes.isEmpty())
    }

    /** Send immediately on a later row sends it first, while the earlier row keeps waiting. */
    @Test fun sendImmediatelyOnALaterRowSkipsTheLine() = screen {
        listOf("first", "second").forEach { send(it) }
        rule.runOnUiThread { state("queued", vm.queued.map { if (it.text == "first") it.copy(needsTap = true, note = "Not sent: refused. Still queued.") else it }) }
        becomes(Status.IDLE)
        passes(1)
        assertTrue("$writes", writes.isEmpty())
        rule.runOnUiThread { vm.sendQueuedNow(vm.queued.single { it.text == "second" }) }
        until("second went first") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:second"), prompts())
        assertEquals(listOf("first"), vm.queued.map { it.text })
    }

    /** Two quick Sends to an idle agent: the second waits for a list that can show what the first one started. */
    @Test fun aSecondQuickSendToAnIdleAgentWaitsForTheFirst() = screen(status = Status.IDLE, frame = idle) {
        send("first")
        send("second")
        assertEquals(listOf("second"), vm.queued.map { it.text })
        until("first") { prompts().isNotEmpty() }
        becomes(Status.WORKING, busy)
        passes(3)
        assertEquals(listOf("prompt:first"), prompts())
        becomes(Status.IDLE)
        until("second") { prompts().size == 2 }
        assertEquals(listOf("prompt:first", "prompt:second"), prompts())
    }

    /** A held message that failed needs a tap like a failed row, and holds the ones after it the same way. */
    @Test fun aHeldMessageThatFailedHoldsTheLaterRows() = screen {
        send("later")
        val failed = AppViewModel.PendingSend(5, "p1", "held", System.currentTimeMillis(), 0, undelivered = true, held = "the input box was in use",
            serverId = "fixture", recipient = vm.pane("p1"))
        rule.runOnUiThread { state("pendingSends", listOf(failed)) }
        becomes(Status.IDLE)
        passes(3)
        assertTrue("$writes", prompts().isEmpty())
        rule.onNodeWithText("The message above needs your tap first.").assertExists()
        rule.runOnUiThread { vm.dismissPending(5) }
        until("the later one") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:later"), prompts())
    }

    /** The row of a closed pane shows nowhere: after a minute the app says so and lets it go. */
    @Test fun aRowForAClosedPaneDoesNotStayForever() = screen {
        rule.runOnUiThread { assertTrue(vm.enqueue("p2", "for a closed pane")) }
        passes(3)
        assertEquals(listOf("p2"), vm.queued.map { it.paneId })
        val notices = mutableSetOf<String>()
        repeat(25) { passes(1); vm.notice?.let { notices += it } }
        assertTrue("${vm.queued}", vm.queued.isEmpty())
        assertEquals("for a closed pane", vm.composerDraft("p2"))
        assertReturned("p2", "for a closed pane")
        assertTrue("$notices", notices.any { "for a closed pane" in it })
        assertTrue("$writes", writes.isEmpty())
    }

    @Test fun aRowThatWaitsHoldsNoOtherPane() = screen {
        rule.runOnUiThread { assertTrue(vm.enqueue("p2", "for a pane that is away")) }
        send("for this one")
        becomes(Status.IDLE)
        until("this pane's") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:for this one"), prompts())
        assertEquals(listOf("p2"), vm.queued.map { it.paneId })
    }

    // -- Never to another agent --

    @Test fun anAgentSwappedWhileTheSendReadsTheScreenGetsNothing() = screen(status = Status.IDLE, frame = idle) {
        duringRead = { agent = "codex"; terminal = "t2"; status(Status.IDLE) }
        send("for claude only")
        assertNull("the swap came during the read", duringRead)
        passes(4)
        assertTrue("never typed to codex: $writes", writes.isEmpty())
        assertEquals("for claude only", vm.composerDraft("p1"))
    }

    /** Held by a question, then its agent is swapped: before its next try, or while that try reads the screen. */
    private fun heldThenSwapped(duringTheRead: Boolean) = screen(status = Status.IDLE, frame = idle) {
        frame = question
        rule.runOnUiThread { vm.sendMessage(checkNotNull(vm.pane("p1")), "held for claude") }
        until("held") { vm.pendingSends.singleOrNull()?.waiting == true }
        val swap = { agent = "codex"; terminal = "t2"; status(Status.IDLE) }
        if (duringTheRead) duringRead = { swap() } else rule.runOnUiThread { swap() }
        frame = idle
        passes(4)
        assertTrue("never typed to codex: $writes", writes.isEmpty())
        assertTrue(vm.pendingSends.toString(), vm.pendingSends.isEmpty())
        assertEquals("held for claude", vm.composerDraft("p1"))
    }

    @Test fun anAgentSwappedUnderAHeldMessageGetsNothing() = heldThenSwapped(duringTheRead = false)
    @Test fun anAgentSwappedWhileAHeldMessageReadsTheScreenGetsNothing() = heldThenSwapped(duringTheRead = true)

    /** One list that names another agent is not a change of agent: the message keeps its place. */
    @Test fun oneOddListDoesNotTakeTheMessageBack() = screen {
        send("still for claude")
        rule.runOnUiThread { agent = "codex" }
        passes(1)
        assertEquals("", vm.composerDraft("p1"))
        assertEquals(listOf("still for claude"), vm.queued.map { it.text })
        rule.runOnUiThread { agent = "claude" }
        becomes(Status.IDLE)
        until("sent") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:still for claude"), prompts())
        assertEquals("", vm.composerDraft("p1"))
    }

    // -- What the queue costs, and what its rows say --

    @Test fun behindTheAppTheQueueReadsNothingItself() = screen {
        send("in a pocket")
        val before = lists
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
        assertEquals(before, lists)
        becomes(Status.IDLE)
        until("Watching's list brings it") { prompts().isNotEmpty() }
    }

    @Test fun aReasonATapLeftGoesAfterAWhile() = screen {
        send("in its turn")
        rule.runOnUiThread { vm.sayOnRow(vm.queued.single().id, "Close the usage panel before sending.") }
        assertNotNull(vm.queued.single().note)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertNull(vm.queued.single().note)
        // A row that waits for a tap keeps its reason.
        rule.runOnUiThread { state("queued", vm.queued.map { it.copy(needsTap = true) }); vm.sayOnRow(vm.queued.single().id, "Not sent: refused.") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertEquals("Not sent: refused.", vm.queued.single().note)
    }

    @Test fun aNoteForAChatThatIsNotOpenedAgainDoesNotStayForever() = screen {
        rule.runOnUiThread { vm.sayOnRow(-1, "Not sent.", "fixture", "p2") }
        rule.waitForIdle()
        assertEquals(1, vm.sendNotices.size)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(11))
        assertTrue(vm.sendNotices.toString(), vm.sendNotices.isEmpty())
    }

    /** A row that only waits does not hold the pane for the app's other checked writes; one being typed does. */
    @Test fun onlyARowBeingTypedHoldsThePanesLane() = screen {
        send("waits")
        assertTrue(vm.terminalLaneClear("fixture", "p1"))
        assertFalse("a notice of the app's own never passes it", vm.promptTurnClear("fixture", "p1"))
        rule.runOnUiThread { state("queued", vm.queued.map { it.copy(sending = true, sendingSince = System.currentTimeMillis()) }) }
        assertFalse(vm.terminalLaneClear("fixture", "p1"))
    }

    /** R247: an ordinary Queue-menu send behind an open question types nothing, waits, then goes exactly once when it closes. */
    @Test fun anOrdinarySendBehindAQuestionGoesExactlyOnceWhenItCloses() = screen(status = Status.NEEDS_YOU, frame = question) {
        send("after the question")
        assertEquals(listOf("after the question"), vm.queued.map { it.text })
        rule.onNodeWithText("Waiting").assertExists()
        passes()
        assertTrue("never typed into the question: $writes", writes.isEmpty())
        becomes(Status.IDLE)
        until("sent after the question") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:after the question"), writes)
        assertTrue(vm.queued.isEmpty())
    }

    /** A background drawer and a question open together hold the send until both are closed, not just one. */
    @Test fun anOrdinarySendBehindAPanelAndAQuestionWaitsUntilBothClose() {
        val panel = "Press ctrl+b to move running work to the background\nSubagents     Shell     Terminals\n" +
            "No background work\nesc     show inactive ctrl+a tabs"
        val question = res("/captures/hd2219/opencode/251-permission-wide.ansi")
        screen(agent = "opencode", status = Status.IDLE, frame = question + "\n" + panel) {
            send("after the panel and the question")
            assertEquals(listOf("after the panel and the question"), vm.queued.map { it.text })
            rule.onNodeWithText("Waiting").assertExists()
            passes()
            assertTrue("typed while the panel and the question were open: $writes", writes.isEmpty())
            // Closing only the panel leaves the question: the message stays queued.
            becomes(Status.IDLE, frame = question)
            passes()
            assertEquals(listOf("after the panel and the question"), vm.queued.map { it.text })
            assertTrue("typed while the question was still open: $writes", writes.isEmpty())
            // Closing the question too lets it go once, and a second pass adds nothing.
            becomes(Status.IDLE)
            until("sent after both closed") { prompts().isNotEmpty() }
            passes()
            assertEquals(listOf("prompt:after the panel and the question"), writes)
            assertTrue(vm.queued.isEmpty())
        }
    }
}
