package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 2.2.20 (Bill: "Send when ready should be the default ... no need for toast just let me long press a queued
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
                f.state("foreground", false)
                f.state("watching", false)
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
        Thread.sleep(10)
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
    }

    private fun SendNowVm227Test.Fixture.until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < end) {
            if (done()) { rule.waitForIdle(); return }
            up()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(2)
        }
        fail("$what: writes=$writes queued=${vm.queued} pending=${vm.pendingSends}")
    }

    /** Types [text] in the message box and taps the primary Send, whichever form it has. */
    private fun SendNowVm227Test.Fixture.send(text: String) {
        rule.runOnUiThread { vm.setComposerDraft("p1", text) }
        up()
        val round = rule.onAllNodes(hasContentDescription("Send") and hasClickAction())
        if (round.fetchSemanticsNodes().isNotEmpty()) round.onFirst().performClick()
        else rule.onNode((hasText("Send") or hasText("Steer")) and hasClickAction()).performClick()
        rule.waitForIdle()
    }

    private fun row(text: String) = rule.onNode(hasText(text) and
        androidx.compose.ui.test.SemanticsMatcher("has a long press") { it.config.getOrNull(SemanticsActions.OnLongClick) != null })
    private fun hold(text: String) { row(text).performSemanticsAction(SemanticsActions.OnLongClick); rule.waitForIdle() }
    private fun menu(label: String) = rule.onNode(hasText(label) and hasAnyAncestor(isPopup()))
    private fun SendNowVm227Test.Fixture.becomes(status: Status, frame: String = idle) = rule.runOnUiThread { this.frame = frame; status(status); shown() }
    private fun SendNowVm227Test.Fixture.prompts() = writes.filter { it.startsWith("prompt:") || it.startsWith("text:") || it.startsWith("submit:") }

    @Test fun sendToABusyAgentQueuesWithNoDialogAndNoNoteThenGoesOnce() = screen {
        send("look at this next")
        assertEquals(listOf("look at this next"), vm.queued.map { it.text })
        assertTrue("nothing typed while it works: $writes", writes.isEmpty())
        assertNull("no toast", vm.notice)
        assertEquals(0, rule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        rule.onNodeWithText(TITLE).assertExists()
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

    @Test fun steerInTheArrowMenuStillReachesAWorkingClaudeNow() = screen {
        rule.runOnUiThread { vm.setComposerDraft("p1", "change course") }
        up()
        rule.onNodeWithContentDescription("Send options").performClick()
        menu("Steer (send immediately)").performClick()
        until("steered") { prompts().isNotEmpty() }
        assertEquals(listOf("prompt:change course"), prompts())
        assertTrue(vm.queued.isEmpty())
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

    @Test fun aQuestionHoldsTheMessageAndSendImmediatelySaysWhyOnTheRow() = screen {
        send("not into the dialog")
        becomes(Status.NEEDS_YOU, question)
        passes()
        assertTrue("never typed into the prompt: $writes", writes.isEmpty())
        rule.onAllNodesWithText("Send immediately").onFirst().performClick()
        passes(1)
        assertTrue(writes.isEmpty())
        assertNull("no passing note", vm.notice)
        assertTrue(vm.queued.single().note.orEmpty(), vm.queued.single().note.orEmpty().contains("question"))
        rule.onNodeWithText(vm.queued.single().note!!).assertExists()
        becomes(Status.IDLE)
        until("after the answer") { prompts().isNotEmpty() }
        passes()
        assertEquals(listOf("prompt:not into the dialog"), prompts())
    }

    @Test fun aMessageNeverGoesToAnotherAgentAndComesBackToTheBox() = screen {
        send("for claude only")
        rule.runOnUiThread { agent = "codex"; terminal = "t2" }
        becomes(Status.IDLE)
        passes(4)
        assertTrue("never typed to codex: $writes", writes.isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals("for claude only", vm.composerDraft("p1"))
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
        until("refused") { vm.queued.singleOrNull()?.note != null }
        rule.onNodeWithText("Not sent", substring = false).assertExists()
        rule.onNodeWithText("Still queued.", substring = true).assertExists()
    }

    @Test fun offlineSaysWhyOnTheRowAndKeepsIt() = screen {
        send("no link")
        rule.runOnUiThread { state("link", Link.OFFLINE); vm.sendQueuedNow(vm.queued.single()) }
        rule.onNodeWithText("Reconnect", substring = true).assertExists()
        assertNull(vm.notice)
        assertEquals(1, vm.queued.size)
    }

    @Test fun aMessageWrittenOverABackgroundDrawerWaitsUntilItIsClosed() {
        // As SuccessiveCardAnswerTest's synthetic OpenCode drawer.
        val drawer = "Press ctrl+b to move running work to the background\nSubagents     Shell     Terminals\n" +
            "No background work\nesc     show inactive ctrl+a tabs"
        screen(agent = "opencode", status = Status.IDLE, frame = drawer) {
            send("after the drawer")
            assertEquals(listOf("after the drawer"), vm.queued.map { it.text })
            rule.onNodeWithText(TITLE).assertExists()
            passes()
            assertTrue("never typed into the drawer: $writes", writes.isEmpty())
            assertNull(vm.notice)
        }
    }

    /** pi, Oh My Pi and OpenCode take no input while they work: the row's button types nothing and the row says so. */
    @Test fun sendImmediatelyOnAWorkingAgentThatTakesNoInputSaysSoOnTheRow() = screen(agent = "pi", frame = "pi is working") {
        send("after this step")
        rule.onNodeWithText("Send immediately").performClick()
        passes(2)
        assertTrue("nothing typed: $writes", writes.isEmpty())
        rule.onNodeWithText("can't take a message while it works", substring = true).assertExists()
        assertNull(vm.notice)
        hold("after this step")
        menu("Copy").assertExists()
        menu("Send immediately").assertDoesNotExist()
        assertEquals(listOf("after this step"), vm.queued.map { it.text })
    }

    @Test fun terminalViewQueuesTooAndShowsTheRow() = screen(terminal = true) {
        val pane: Pane = checkNotNull(vm.pane("p1"))
        rule.runOnUiThread {
            assertEquals(AppViewModel.ComposerRoute.QUEUED, vm.sendComposerText(pane, "from terminal", null, null, terminalView = true))
        }
        rule.waitForIdle()
        rule.onNodeWithText(TITLE).assertExists()
        hold("from terminal")
        listOf("Send immediately", "Edit", "Copy", "Remove").forEach { menu(it).assertExists() }
        menu("Edit").performClick()
        rule.waitForIdle()
        assertTrue(vm.queued.isEmpty())
        rule.onNodeWithText("from terminal").assertExists()
        assertTrue(writes.isEmpty())
        assertNull(vm.notice)
    }

    @Test fun aQueuedMessageComesBackToTheBoxWhenAndroidEndedTheApp() = screen {
        send("do not lose me")
        val store = ApplicationProvider.getApplicationContext<android.app.Application>()
        // The save runs a moment after the change, on a background thread.
        var back = ""
        val end = System.nanoTime() + 8_000_000_000L
        while (back.isEmpty() && System.nanoTime() < end) {
            Thread.sleep(100)
            rule.runOnUiThread {
                val next = AppViewModel(store)
                try { next.let { n ->
                    @Suppress("UNCHECKED_CAST")
                    (AppViewModel::class.java.getDeclaredField("current\$delegate").apply { isAccessible = true }.get(n)
                        as androidx.compose.runtime.MutableState<Any?>).value = vm.current
                    back = n.composerDraft("p1")
                } } finally { next.clearForTest() }
            }
        }
        assertEquals("do not lose me", back)
    }
}
