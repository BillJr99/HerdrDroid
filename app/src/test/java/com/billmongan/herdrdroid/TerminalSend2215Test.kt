package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel.ComposerRoute
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.ui.QUEUED_FOR_QUESTION
import com.billmongan.herdrdroid.ui.TYPED_INTO_QUESTION
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (card hd2215-terminal-send; Bill: "I seem to have to hit enter myself on the virtual keyboard after
 * hitting the blue send button which just queues into the window"): Send in the Terminal view submits the
 * message through the Chat view's own per-agent route (typed, Enter, read-back), once, for every harness; it is
 * never typed into a live approval.
 */
@RunWith(AndroidJUnit4::class)
class TerminalSend2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    /** Each harness's captured empty composer (Oh My Pi's 11-30 capture holds a draft, so its 11-20 one). */
    private fun emptyAnsi(agent: String) = checkNotNull(javaClass.getResource(
        "/screens/$agent/${if (agent == "omp") "live-2026-11-20-composer" else "live-2026-11-30-empty"}/empty.ansi")).readText()
    private fun emptyComposer(agent: String) = plain(emptyAnsi(agent))

    private fun plain(ansi: String) = ansi.replace(Regex("\u001B\\[[0-9;?]*[A-Za-z]"), "")
        .replace(Regex("\u001B\\][^\u0007]*\u0007"), "").lines().joinToString("\n") { it.trimEnd() }.trimEnd()

    /** The text went in and was submitted exactly once: one Enter after it, or one agent prompt. */
    private fun assertSubmittedOnce(agent: String, sent: List<String>) {
        // Copilot's Ctrl+U clear goes first in the same command, so the recorded prompt ends with the text.
        val prompts = sent.filter { it.startsWith("prompt:") && (it == "prompt:hello" || it.endsWith("'hello")) }
        if (prompts.isNotEmpty()) {
            assertEquals("$agent: one prompt, nothing else typed: $sent", 1, sent.count { it.startsWith("prompt:") || it.startsWith("text:") })
            return
        }
        assertEquals("$agent: typed once: $sent", 1, sent.count { it == "text:hello" })
        assertEquals("$agent: one Enter: $sent", 1, sent.count { it == "enter" })
        assertTrue("$agent: Enter after the text: $sent", sent.indexOf("enter") > sent.indexOf("text:hello"))
    }

    // The pane as herdr last reported it (blocked), as in the 2.2.14 composer tests: the send reads the screen
    // first, finds the empty composer and no dialog, and submits through the terminal (typed, then Enter).
    // [idle]: herdr reports the pane idle, so the send goes as herdr's agent prompt (Oh My Pi, Copilot and Hermes
    // read a blocked status with no composer proof as a question and hold, as in Chat).
    private fun terminalSendSubmits(agent: String, idle: Boolean = false) = fixture(agent, emptyComposer(agent)) {
        if (idle) { status(com.billmongan.herdrdroid.herdr.Status.IDLE); recordPrompts = true }
        // Styled reads see the capture as drawn, so a dim placeholder is not taken for a typed draft.
        ansiOverride = emptyAnsi(agent)
        readSelectedPane()
        val frame = readTerminal()
        afterSend = this.frame
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", null, null, terminalView = true, terminal = frame)
        assertEquals(agent, ComposerRoute.SENT, route)
        drainWithTime { sent.contains("enter") || sent.any { it.startsWith("prompt:") } || vm.pendingSends.any { it.held != null } || vm.error != null }
        assertNull("$agent: ${vm.error}", vm.error)
        assertTrue("$agent: not held: ${vm.pendingSends.map { it.held }}", vm.pendingSends.none { it.held != null })
        assertSubmittedOnce(agent, sent)
        assertEquals("$agent: nothing queued", 0, vm.queued.size)
        assertEquals("$agent: the Chat view's draft is untouched", "", vm.composerDraft("p1"))
    }

    @Test fun claude() = terminalSendSubmits("claude")
    @Test fun codex() = terminalSendSubmits("codex")
    @Test fun omp() = terminalSendSubmits("omp", idle = true)
    @Test fun opencode() = terminalSendSubmits("opencode")
    @Test fun grok() = terminalSendSubmits("grok")
    @Test fun copilot() = terminalSendSubmits("copilot", idle = true)
    @Test fun hermes() = terminalSendSubmits("hermes", idle = true)
    @Test fun pi() = terminalSendSubmits("pi")
    @Test fun agy() = terminalSendSubmits("agy")
    // 2.2.15 refusal audit (Bill, 2026-12-05: "I have to hit enter when sending to panes in terminal view"): every
    // harness's Terminal-view Send types and submits, the rest of the fleet too (Mistral Vibe, Kiro, Muse).
    @Test fun vibe() = terminalSendSubmits("vibe")
    @Test fun kiro() = terminalSendSubmits("kiro")
    @Test fun muse() = terminalSendSubmits("muse")

    @Test fun anEmptyMessageIsNeverSent() = fixture("claude", emptyComposer("claude")) {
        readSelectedPane()
        assertEquals(ComposerRoute.NONE, vm.sendComposerText(checkNotNull(vm.pane("p1")), "  \n ", null, null, terminalView = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(sent.isEmpty())
    }

    private val approval = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/approval.txt")).readText().trimEnd()

    // A confirmed approval card: never typed into (a digit would pick an option), held behind it with the note.
    @Test fun aConfirmedApprovalHoldsTheMessageAndSaysWhy() = fixture("claude", approval) {
        readSelectedPane()
        val card = checkNotNull(detectPrompt(approval, true, "claude")).forCard()
        assertTrue(card.choices.isNotEmpty())
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", card, vm.cardTarget("p1"), terminalView = true, terminal = readTerminal())
        assertEquals(ComposerRoute.QUEUED, route)
        assertEquals(QUEUED_FOR_QUESTION, vm.notice)
        assertEquals(1, vm.queued.size)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("nothing typed into the approval: $sent", sent.isEmpty())
    }

    // An approval the card has not confirmed yet: the send's own fresh read finds it and holds; nothing typed.
    @Test fun anUnconfirmedApprovalIsFoundByTheSendsReadAndHeld() = fixture("claude", approval) {
        readSelectedPane()
        val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", null, null, terminalView = true, terminal = readTerminal())
        assertEquals(ComposerRoute.SENT, route)
        drainUntil { sent.isNotEmpty() || vm.pendingSends.any { it.waiting } }
        assertTrue("nothing typed into the approval: $sent", sent.isEmpty())
        assertTrue("held with a reason", vm.pendingSends.any { it.waiting && it.held != null })
    }

    // The omp approval (captured): its "type to deny and steer" row takes text, so the text is typed there and
    // Enter is never pressed (Approve is never picked by it).
    @Test fun ompApprovalGetsNoEnter() {
        val omp = checkNotNull(javaClass.getResource("/screens/omp/live-2026-11-30-approval/commit-approval.plain.txt")).readText().trimEnd()
        fixture("omp", omp) {
            readSelectedPane()
            val frame = readTerminal()
            val card = checkNotNull(detectPrompt(omp, true, "omp")).forCard()
            val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "hello", card, vm.cardTarget("p1"), terminalView = true, terminal = frame)
            assertEquals("an approval holds the message behind it", ComposerRoute.QUEUED, route)
            drainUntil { sent.isNotEmpty() || vm.error != null || route == ComposerRoute.QUEUED }
            assertFalse("no Enter onto the approval: $sent", sent.contains("enter"))
            assertTrue("no option key: $sent", sent.all { it.startsWith("TEXT:") || it.startsWith("text:") })
        }
    }

    // 2.2.15 (Bill: "I seem to have to hit enter myself ... after hitting the blue send button"): a confirmed question
    // with a typed-answer row is answered through the Chat view's own guarded typed-answer path ([AppViewModel.answerTyped]:
    // move to the row, type, read back, one Enter), never pasted into the pane without Enter. The keys sent from the
    // Terminal view are exactly the ones the Chat view sends for the same card, and the Chat draft is untouched.
    @Test fun aTypedRowQuestionIsAnsweredThroughTheChatViewsTypedAnswerPath() {
        val question = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()
        fun answer(terminalView: Boolean): List<String> {
            var keys: List<String> = emptyList()
            fixture("claude", question) {
                readSelectedPane()
                val frame = readTerminal()
                val card = checkNotNull(detectPrompt(frame.text, true, "claude")).forCard()
                assertTrue(card.choices.any { it.label == "Type something." })
                val route = vm.sendComposerText(checkNotNull(vm.pane("p1")), "purple", card, vm.cardTarget("p1"),
                    terminalView = terminalView, terminal = frame)
                assertEquals("terminalView=$terminalView", ComposerRoute.ANSWERING, route)
                assertNotEquals(TYPED_INTO_QUESTION, vm.notice)
                assertEquals("not queued", 0, vm.queued.size)
                // A second Send of the same text while the answer is going is the same answer, never a new message.
                assertEquals(ComposerRoute.ANSWERING, vm.sendComposerText(checkNotNull(vm.pane("p1")), "purple", card, vm.cardTarget("p1"),
                    terminalView = terminalView, terminal = frame))
                drainWithTime { !vm.answerInFlight("p1") }
                assertTrue("never pasted without Enter: $sent", sent.none { it == "TEXT:purple" })
                assertTrue("moved toward the typed row first: $sent", sent.isEmpty() || sent.first().startsWith("down"))
                if (terminalView) assertEquals("the Chat view's draft is untouched", "", vm.composerDraft("p1"))
                keys = sent.toList()
            }
            return keys
        }
        val chat = answer(terminalView = false)
        val terminal = answer(terminalView = true)
        assertEquals("the Terminal view's Send answers exactly as Chat does", chat, terminal)
        assertTrue("the answer path ran: $terminal", terminal.isNotEmpty())
    }

    private fun fixture(agent: String, frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
