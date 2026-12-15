package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.18 (Bill): on a Claude pane that shows a task it can move *and* holds messages behind its turn,
 * "Send queued" types those messages into Claude's composer and presses Enter, so Claude queues them.
 * It never sends Ctrl+Enter or Ctrl+B: neither may move or interrupt the running work.
 */
@RunWith(AndroidJUnit4::class)
class SendQueuedReady2218Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val readyWithQueue =
        java.io.File("src/test/resources/screens/claude/ready-2.1.334/ready-with-queue.ansi")
            .readText()
    private val queuedRow = "queued: then summarize it in one line"

    private fun fixture(frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try { f.test() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun readyTypesTheHeldMessagesAndPressesEnterNeverCtrlEnterOrCtrlB() = fixture(readyWithQueue) {
        status(Status.WORKING)
        readSelectedPane()
        readTerminal()
        vm.sendClaudeQueuedByTyping("p1")
        drainUntil { vm.notice != null }
        // The held message went in as typed text (its own "❯ " prompt row included), then Enter.
        assertTrue("typed the held message: $sent", sent.any { it.startsWith("text:") && it.contains(queuedRow) })
        assertEquals("one Enter after the text", sent.count { it == "enter" }, 1)
        // ... and no key that moves or interrupts running work was ever sent.
        assertFalse("no ctrl+enter: $sent", sent.any { it.equals("ctrl+enter", true) })
        assertFalse("no ctrl+b: $sent", sent.any { it.equals("ctrl+b", true) })
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("queued"))
    }

    private val secondRow = "queued: list the changes"
    private val twoMessages = readyWithQueue.lines().let { lines ->
        val first = lines.indexOfFirst { it.contains(queuedRow) }
        val second = lines.subList(first, first + 2).map { it.replace(queuedRow, secondRow) }
        (lines.take(first + 2) + second + lines.drop(first + 2)).joinToString("\n")
    }

    @Test fun twoMessagesAreTypedInOrderAndCountedAfterBothEnters() = fixture(twoMessages) {
        status(Status.WORKING)
        readSelectedPane()
        readTerminal()
        vm.sendClaudeQueuedByTyping("p1")
        drainUntil { vm.notice != null }
        assertEquals(listOf("text:❯ $queuedRow", "enter", "text:❯ $secondRow", "enter"), sent)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Typed 2 queued messages"))
    }

    @Test fun aDraftAfterTheFirstEnterStopsTheSecondPaste() = fixture(twoMessages) {
        status(Status.WORKING)
        readSelectedPane()
        readTerminal()
        afterSend = frame.replace("Press up to edit queued messages", "local draft")
        vm.sendClaudeQueuedByTyping("p1")
        drainUntil { vm.notice != null }
        assertEquals(listOf("text:❯ $queuedRow", "enter"), sent)
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("input box has text"))
    }

    @Test fun replacingAQueuedMessageOrEndingTheTurnStopsTheNextPaste() {
        for (changed in listOf(twoMessages.replace(secondRow, "replacement"),
                               twoMessages.replace("esc to interrupt", "idle"))) {
            fixture(twoMessages) {
                status(Status.WORKING)
                readSelectedPane()
                readTerminal()
                afterSend = changed
                vm.sendClaudeQueuedByTyping("p1")
                drainUntil { vm.notice != null }
                assertEquals(listOf("text:❯ $queuedRow", "enter"), sent)
                assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("queue or running turn changed"))
            }
        }
    }

    @Test fun readyWithoutAQueueSendsNothing() = fixture(javaClass.getResource("/captures/claude-2214-composer/ordinary-after-cancel.txt")!!.readText().trimEnd()) {
        status(Status.WORKING)
        readSelectedPane()
        readTerminal()
        vm.sendClaudeQueuedByTyping("p1")
        drainUntil { vm.notice != null }
        assertTrue(sent.none { it.startsWith("text:") })
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("Nothing queued"))
    }

    @Test fun aDraftInTheBoxBlocksTheTypedSend() = fixture(readyWithQueue) {
        status(Status.WORKING)
        readSelectedPane()
        readTerminal()
        // The composer's muted placeholder row holds a non-breaking space after the prompt, so the
        // draft goes into that row rather than into the queued message above it.
        val hint = "Press up to edit queued messages"
        val at = frame.indexOf(hint)
        val withDraft = frame.substring(0, at) + "meanwhile summarize" + frame.substring(at + hint.length)
        frame = withDraft
        readSelectedPane()
        readTerminal()
        vm.sendClaudeQueuedByTyping("p1")
        drainUntil { vm.notice != null || sent.isNotEmpty() }
        assertTrue("nothing typed over a draft: $sent", sent.none { it.startsWith("text:") })
        assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("input box has text"))
    }
}
