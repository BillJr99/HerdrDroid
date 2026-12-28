package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.18 (card hd2218-remove-queued; the user: "allow me to remove a queued message in the long press menu", both
 * kinds). A greyed message already in Claude Code's own queue is removed with Claude's own keys: Up moves it back
 * into the empty input box, then Backspace empties the box. Checked on real Claude Code 2.1.346 captures
 * (captured-2.1.346-remove-queued): one-queued (the message under "Queued · ctrl+x ctrl+s to send now"),
 * one-after-up (the message in the box, no Queued row), one-bs8 (8 Backspaces left its start), one-cleared (the
 * box empty, the turn still running) and one-turn-done (the turn ended and the message never reached Claude).
 * q-two-queued and q-after-up show why only a single queued message is offered: Up pulls every queued message
 * back together.
 */
class RemoveQueued2218Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.346-remove-queued/$n.ansi")).readText()
    private fun old(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-queued/$n.ansi")).readText()
    private val one = cap("one-queued")
    private val afterUp = cap("one-after-up")
    private val cleared = cap("one-cleared")
    private val two = cap("q-two-queued")
    private val twoAfterUp = cap("q-after-up")
    private val msg = "queued one: then summarize it in one line"

    @Test fun oneQueuedMessageIsReadInBothWordings() {
        assertEquals(listOf("❯ $msg"), claudeEditableQueue(one))
        assertEquals(listOf("❯ queued: then summarize it in one line"), claudeEditableQueue(old("queued-while-writing")))
        assertTrue(claudeTurnRunning(one))
    }

    @Test fun removeIsOfferedOnlyForThatMessage() {
        val offer = claudeRemoveOffer(one, msg, draftHold = null, dialogOpen = false)
        assertTrue(offer.toString(), offer is ClaudeRemoveOffer.Ready)
        assertEquals("❯ $msg", (offer as ClaudeRemoveOffer.Ready).identity)
        assertTrue(claudeRemoveOffer(one, "something else", null, false) is ClaudeRemoveOffer.Refused)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED_EDIT, one))
    }

    @Test fun twoQueuedOrAnAmbiguousScreenIsRefused() {
        // 2.1.346 stacks both under one Queued row, under the running turn's own prompt row: never a guess.
        assertNull(claudeEditableQueue(two))
        val r = claudeRemoveOffer(two, "queued two: and give it a title", null, false)
        assertTrue(r.toString(), r is ClaudeRemoveOffer.Refused)
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED_EDIT, two))
        // Up pulled both into the box: the evidence for refusing.
        assertEquals("queued one: then summarize it in one line\nqueued two: and give it a title", paneDraftOf(twoAfterUp, "claude")?.text)
    }

    @Test fun wrappedEarlierMessageStillBlocksRemovalOfTheLastMessage() {
        val last = "queued two: and give it a title"
        val single = one.replace(msg, last)
        for (wrap in listOf("\n  ", "\n\n  ")) {
            val stacked = two.replace(msg, msg.replace("one line", wrap + "one line"))
            assertTrue(stacked != two)
            assertNull(claudeEditableQueue(stacked))
            assertTrue(claudeRemoveOffer(stacked, last, null, false) is ClaudeRemoveOffer.Refused)
            assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED_EDIT, stacked))
            runGuard(stacked, single)?.let { assertEquals(BACKGROUND_REFUSED_EXIT, it) }
        }
    }

    @Test fun afterUpTheBoxHoldsTheMessageAndAfterBackspaceItIsEmpty() {
        assertEquals(emptyList<String>(), claudeEditableQueue(afterUp))
        assertEquals(msg, paneDraftOf(afterUp, "claude")?.text)
        assertTrue(paneBoxEmpty(cleared, "claude"))
        assertEquals(emptyList<String>(), claudeEditableQueue(cleared))
        assertFalse("the message never reached Claude", cap("one-turn-done").contains("queued one"))
    }

    @Test fun aDraftADialogAnIdleClaudeOrAForegroundTaskIsRefused() {
        assertTrue(claudeRemoveOffer(one, msg, "a draft", false) is ClaudeRemoveOffer.Refused)
        assertTrue(claudeRemoveOffer(one, msg, null, true) is ClaudeRemoveOffer.Refused)
        assertTrue(claudeRemoveOffer(one.replace("esc to interrupt", "? for shortcuts"), msg, null, false) is ClaudeRemoveOffer.Refused)
        val behind = old("queued-behind-foreground-task")
        assertTrue(claudeRemoveOffer(behind, "queued note one: after this, also print the date", null, false) is ClaudeRemoveOffer.Refused)
    }

    @Test fun wrappedMessagesMatchTheirText() {
        assertTrue(claudeQueuedIs("❯ a long message that\n  wraps over two rows", "a long message that wraps over two rows"))
        assertFalse(claudeQueuedIs("❯ a long message", "a long message that wraps"))
    }

    @Test fun onlyClaudeHasACheckedSequence() {
        assertNull(removeQueuedInAgentOff("claude", "Claude"))
        for (a in listOf("codex", "grok", "agy", "hermes", "opencode", "pi", "omp", "copilot", "junie", "kiro", "vibe", "muse", "freehand"))
            assertNotNull(a, removeQueuedInAgentOff(a, a))
        val ask = claudeRemoveConfirmText("Claude")
        assertTrue(ask, ask.contains("Up") && ask.contains("Backspace") && ask.contains("never receives it"))
    }

    private fun runGuard(screen: String, sawScreen: String = one): Int? {
        val py = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() }.getOrNull()
        if (py != 0) return null
        val dir = java.nio.file.Files.createTempDirectory("guard-remove").toFile()
        try {
            java.io.File(dir, "screen.txt").writeText(screen)
            val stub = java.io.File(dir, "herdr")
            stub.writeText("#!/bin/sh\nif [ \"\$2\" = read ]; then cat '${dir}/screen.txt'; else echo '{\"result\":{\"pane\":{\"agent_status\":\"working\",\"scroll\":{\"offset_from_bottom\":0}}}}'; fi\n")
            stub.setExecutable(true)
            val args = listOf("python3", "-c", BACKGROUND_CHECK, stub.path, "p1", BackgroundStep.CLAUDE_QUEUED_EDIT.check,
                sha256Hex(checkNotNull(claudeEditableQueue(sawScreen)).single().toByteArray()),
                sha256Hex(checkNotNull(claudeComposerRegion(sawScreen)).toByteArray()))
            return ProcessBuilder(args).redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun theGuardOnTheComputerMirrorsTheApp() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(one) != null)
        assertEquals("the same single queued message", 0, runGuard(one))
        assertEquals("already pulled back", BACKGROUND_REFUSED_EXIT, runGuard(afterUp))
        assertEquals("two queued", BACKGROUND_REFUSED_EXIT, runGuard(two))
        assertEquals("another message", BACKGROUND_REFUSED_EXIT, runGuard(one.replace(msg, "queued one: something else")))
        assertEquals("a draft typed", BACKGROUND_REFUSED_EXIT, runGuard(one.replace("Press up to edit queued messages", "typed meanwhile")))
        // The Send now reader now takes 2.1.346's "ctrl+x ctrl+s" row too (release-base-18), so it sees the same message.
        assertTrue(claudeQueuedMessages(one).isNotEmpty())
    }

    // -- Long and blank-row messages (release-base-18 widened the readers; Remove had no test of its own) --

    private val longRows = listOf(msg) + (1..15).map { "  wrapped row $it" }
    private val longText = longRows.joinToString(" ")
    private val blankRows = listOf(msg, "", "  second paragraph")
    private val blankText = "$msg second paragraph"
    private fun withRows(screen: String, rows: List<String>) = screen.replace(msg, rows.joinToString("\n"))

    @Test fun aLongOrBlankRowMessageIsOfferedRemoveOnTheApp() {
        for ((rows, text) in listOf(longRows to longText, blankRows to blankText)) {
            val s = withRows(one, rows)
            assertEquals(listOf("❯ " + rows.joinToString("\n")), claudeEditableQueue(s))
            val offer = claudeRemoveOffer(s, text, null, false)
            assertTrue(offer.toString(), offer is ClaudeRemoveOffer.Ready)
            assertTrue(claudeRemoveOffer(s, "$text extra", null, false) is ClaudeRemoveOffer.Refused)
            assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED_EDIT, s))
        }
    }

    @Test fun theComputerGuardAcceptsALongOrBlankRowMessageAndRefusesChanges() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(one) != null)
        for (rows in listOf(longRows, blankRows)) {
            val s = withRows(one, rows)
            assertEquals("same message", 0, runGuard(s, s))
            val changed = s.replace(rows[1].ifBlank { "  second paragraph" }, "  an earlier row changed")
            assertTrue(changed != s)
            assertEquals("a changed earlier row", BACKGROUND_REFUSED_EXIT, runGuard(changed, s))
            // A second queued message appeared before Up: the stacked screen is refused.
            val stacked = withRows(two, rows)
            assertEquals("a second queued message", BACKGROUND_REFUSED_EXIT, runGuard(stacked, s))
        }
    }
}
