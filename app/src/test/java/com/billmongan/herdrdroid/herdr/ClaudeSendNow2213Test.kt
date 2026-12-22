package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 ("force send" while Claude holds queued messages). Real captures from a throwaway Claude Code 2.1.334 pane:
 * - queued-while-writing: Claude writes a long reply with no tool running, a message is queued under it
 *   ("⎿  Queued · ctrl+enter to send now"), the footer says "esc to interrupt". Background has nothing to move.
 * - queued-behind-foreground-task: the same queue behind a foreground Bash with its Ctrl+B hint.
 * - after-ctrl-enter: Ctrl+Enter sent on queued-while-writing: the queued row is gone and Claude answers it.
 * - after-esc: Esc on queued-behind-foreground-task: the task is interrupted and the queued message is taken.
 */
class ClaudeSendNow2213Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-queued/$n.ansi")).readText()
    private val writing = cap("queued-while-writing")
    private val behindTask = cap("queued-behind-foreground-task")
    private val afterCtrlEnter = cap("after-ctrl-enter")
    private val afterEsc = cap("after-esc")

    @Test fun backgroundFindsNothingButTheQueueIsOffered() {
        assertNull("no Ctrl+B hint: Background has nothing", claudeRunningTask(writing))
        assertNull(backgroundStep("claude", writing))
        assertEquals(listOf("❯ queued: then summarize it in one line"), claudeQueuedMessages(writing))
        assertTrue(claudeTurnRunning(writing))
        val offer = claudeKeyOffer(writing, draftHold = null, dialogOpen = false)
        assertTrue(offer.toString(), offer is ClaudeOffer.QueuedOnly)
        assertEquals(1, (offer as ClaudeOffer.QueuedOnly).queued.size)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, writing))
    }

    @Test fun aMovableTaskKeepsTheBackgroundOfferAndTheInterrupt() {
        assertEquals(1, claudeQueuedMessages(behindTask).size)
        assertTrue(claudeKeyOffer(behindTask, null, false) is ClaudeOffer.Ready)
        // 2.2.18 (the user: "Yes, send it now"): the computer's check no longer refuses the queue behind a running task.
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, behindTask))
    }

    @Test fun afterTheKeyNothingIsQueuedAndNothingIsOffered() {
        for (s in listOf(afterCtrlEnter, afterEsc)) {
            assertEquals(emptyList<String>(), claudeQueuedMessages(s))
            assertTrue(claudeKeyOffer(s, null, false) is ClaudeOffer.Refused)
            assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
        }
        assertFalse("idle footer: no turn running", claudeTurnRunning(afterEsc))
    }

    @Test fun aDraftADialogOrAnIdleClaudeGetsNoInterrupt() {
        assertTrue(claudeKeyOffer(writing, "a draft", false) is ClaudeOffer.Refused)
        assertTrue(claudeKeyOffer(writing, null, true) is ClaudeOffer.Refused)
        val idle = writing.replace("esc to interrupt", "? for shortcuts")
        assertFalse(claudeTurnRunning(idle))
        assertTrue(claudeKeyOffer(idle, null, false) is ClaudeOffer.Refused)
        // The words in the chat's own text are not Claude's queued row.
        val quoted = writing.replace("  ⎿  Queued · ctrl+enter to send now", "  The docs say: Queued · ctrl+enter to send now")
        assertTrue(claudeQueuedMessages(quoted).isEmpty())
    }

    @Test fun theTextsSayWhatTheKeyDoesAndClaimNothing() {
        val ask = claudeSendNowConfirmText("Claude", 1)
        assertTrue(ask, ask.contains("Ctrl+Enter") && ask.contains("interrupts") && ask.contains("a queued message"))
        assertTrue(claudeSendNowConfirmText("Claude", 2).contains("2 queued messages"))
        assertEquals("Claude still holds the queued message. Open Terminal to send it there.", claudeSendNowAfterText(1, 1))
        assertEquals("The app could not confirm that Claude took the queued messages. Check the pane.", claudeSendNowAfterText(1, null))
        assertEquals("Claude no longer shows 1 of the queued messages as queued.", claudeSendNowAfterText(1, 0))
    }

    /** Runs the generated guard for real (python3 and a stub herdr), as the computer would. */
    private fun runGuard(screen: String, sawScreen: String = writing, status: String = "working"): Int? {
        val py = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() }.getOrNull()
        if (py != 0) return null
        val dir = java.nio.file.Files.createTempDirectory("guard-queued").toFile()
        try {
            java.io.File(dir, "screen.txt").writeText(screen)
            val stub = java.io.File(dir, "herdr")
            stub.writeText("#!/bin/sh\nif [ \"\$2\" = read ]; then cat '${dir}/screen.txt'; else echo '{\"result\":{\"pane\":{\"agent_status\":\"$status\",\"scroll\":{\"offset_from_bottom\":0}}}}'; fi\n")
            stub.setExecutable(true)
            val args = listOf("python3", "-c", BACKGROUND_CHECK, stub.path, "p1", BackgroundStep.CLAUDE_QUEUED.check,
                sha256Hex(checkNotNull(claudeQueuedIdentity(sawScreen)).toByteArray()), sha256Hex(checkNotNull(claudeComposerRegion(sawScreen)).toByteArray()))
            return ProcessBuilder(args).redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun theGuardOnTheComputerMirrorsTheAppOnTheCaptures() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(writing) != null)
        assertEquals("the same queue", 0, runGuard(writing))
        assertEquals("the queue went", BACKGROUND_REFUSED_EXIT, runGuard(afterCtrlEnter))
        assertEquals("another queue, behind a task", BACKGROUND_REFUSED_EXIT, runGuard(behindTask))
        // 2.2.18: the same queue behind a running task passes.
        assertEquals("the same queue behind a task", 0, runGuard(behindTask, sawScreen = behindTask))
        assertEquals("another message queued", BACKGROUND_REFUSED_EXIT,
            runGuard(writing.replace("queued: then summarize it in one line", "queued: something else")))
        assertEquals("a draft typed", BACKGROUND_REFUSED_EXIT, runGuard(writing.replace("Press up to edit queued messages", "typed meanwhile")))
        assertEquals("blocked", BACKGROUND_REFUSED_EXIT, runGuard(writing, status = "blocked"))
        assertEquals("turn ended", BACKGROUND_REFUSED_EXIT, runGuard(writing.replace("esc to interrupt", "? for shortcuts")))
    }

    // -- Review round 2 (codex): a queued message is identified whole, and a marker without its prompt row is refused --

    private val queuedLine = "queued: then summarize it in one line"
    /** The capture with its queued message wrapped over three rows (Claude indents the wrapped rows two spaces). */
    private fun wrapped(first: String) = writing.replace(queuedLine, "$first\n  and a middle row of the message\n  $queuedLine")

    @Test fun aWrappedMessageIsIdentifiedWhole() {
        val w = wrapped("queued: first row")
        assertEquals(listOf("❯ queued: first row\n  and a middle row of the message\n  $queuedLine"), claudeQueuedMessages(w))
        assertNotEquals(claudeQueuedIdentity(w), claudeQueuedIdentity(wrapped("queued: a DIFFERENT first row")))
    }

    @Test fun continuationIndentationChangesTheQueueIdentity() {
        val saw = wrapped("queued: first row")
        val changed = saw.replace("  and a middle row", "    and a middle row")
        assertNotEquals(claudeQueuedIdentity(saw), claudeQueuedIdentity(changed))
        assertEquals(claudeQueuedIdentity(saw), claudeQueuedIdentity(saw.replace("message\n", "message   \n")))
    }

    @Test fun theHostGuardAlsoRefusesChangedIndentation() {
        val saw = wrapped("queued: first row")
        org.junit.Assume.assumeTrue("python3 needed", runGuard(saw) != null)
        assertEquals(0, runGuard(saw, sawScreen = saw))
        assertEquals(BACKGROUND_REFUSED_EXIT,
            runGuard(saw.replace("  and a middle row", "    and a middle row"), sawScreen = saw))
    }

    @Test fun aMarkerWithoutItsPromptRowIsRefused() {
        // The queue marker under ordinary output, not under a "❯ " message row.
        val orphan = writing.replace("❯ $queuedLine", "  has been told is good but has not yet tested, again.")
        assertEquals(emptyList<String>(), claudeQueuedMessages(orphan))
        assertNull(claudeQueuedIdentity(orphan))
        assertTrue(claudeKeyOffer(orphan, null, false) is ClaudeOffer.Refused)
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, orphan))
    }

    @Test fun theGuardRefusesAChangedWrappedPrefixAndAnOrphanMarker() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(writing) != null)
        val saw = wrapped("queued: first row")
        assertEquals("the same wrapped message", 0, runGuard(saw, sawScreen = saw))
        assertEquals("a different first row, same last row", BACKGROUND_REFUSED_EXIT, runGuard(wrapped("queued: other first row"), sawScreen = saw))
        assertEquals("a different middle row", BACKGROUND_REFUSED_EXIT,
            runGuard(saw.replace("and a middle row", "and another middle row"), sawScreen = saw))
        val orphan = writing.replace("❯ $queuedLine", "  has been told is good but has not yet tested, again.")
        assertEquals("a marker under ordinary output", BACKGROUND_REFUSED_EXIT, runGuard(orphan))
    }

    // -- 2.2.18 (hd2218-sendnow-greyed): long and blank-row messages on the computer's check --

    @Test fun theGuardKeepsALongOrBlankRowMessage() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(writing) != null)
        val long = writing.replace(queuedLine, (listOf("queued: first row") + (1..15).map { "  wrapped row $it" }).joinToString("\n"))
        assertEquals("15 wrapped rows", 0, runGuard(long, sawScreen = long))
        val blank = writing.replace(queuedLine, "queued: first paragraph\n\n  second paragraph")
        assertEquals("one blank row", 0, runGuard(blank, sawScreen = blank))
        val gap = writing.replace(queuedLine, "queued: first paragraph\n\n\n  second paragraph")
        assertEquals("two blank rows", BACKGROUND_REFUSED_EXIT, runGuard(gap))
    }

    // -- Claude Code 2.1.346: "ctrl+x ctrl+s to send now" and a stacked queue, on the computer's check --

    @Test fun theGuardAcceptsTheNewHintAndAStackedQueue() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(writing) != null)
        fun cap346(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.346-queued/$n.ansi")).readText()
        val one = cap346("one-queued")
        val two = cap346("q-two-queued")
        assertEquals("one queued, new hint", 0, runGuard(one, sawScreen = one))
        assertEquals("two stacked", 0, runGuard(two, sawScreen = two))
        assertEquals("the stack changed", BACKGROUND_REFUSED_EXIT, runGuard(two.replace("queued two: and give it a title", "queued two: something else"), sawScreen = two))
        assertEquals("an unknown key", BACKGROUND_REFUSED_EXIT, runGuard(one.replace("ctrl+x ctrl+s to send now", "ctrl+q to send now"), sawScreen = one))
    }
}
