package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 2.2.32, card hd2232-send-now-ctrl-enter: "send now didn't control enter had to do it manually in terminal". Live
 * Claude Code 2.1.355 captures with helpers running. Ctrl+Enter itself works there; two things kept the app from
 * sending it. The computer's check counted Claude's helper list as footer rows and refused with two or more helpers,
 * and a helper's own message under the queue replaces "⎿  Queued · …" with a bare "ctrl+enter to send now" row.
 */
class SendNowHelpers2232Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.355-send-now/$n.ansi")).readText()
    private val two = cap("helpers-two-queued")
    private val many = cap("many-helpers-two-queued")
    private val under = cap("helper-message-under-queue")
    private val over = cap("helper-message-over-queue")
    private val held = cap("key-landed-still-held")
    private val taken = cap("helpers-after-ctrl-enter")

    /** The generated check for real: python3 and a stub herdr, with the hashes the app sends for [saw]. */
    private fun guard(screen: String, saw: String = screen, step: BackgroundStep = BackgroundStep.CLAUDE_QUEUED): Int {
        assumeTrue("python3 needed", runCatching { ProcessBuilder("python3", "--version").start().waitFor() }.getOrNull() == 0)
        val dir = java.nio.file.Files.createTempDirectory("guard-2232").toFile()
        try {
            java.io.File(dir, "screen.txt").writeText(screen)
            val stub = java.io.File(dir, "herdr")
            stub.writeText("#!/bin/sh\nif [ \"\$2\" = read ]; then cat '$dir/screen.txt'; else echo '{\"result\":{\"pane\":{\"agent_status\":\"working\",\"scroll\":{\"offset_from_bottom\":0}}}}'; fi\n")
            stub.setExecutable(true)
            val identity = checkNotNull(if (step == BackgroundStep.CLAUDE) claudeRunningTask(saw) else claudeQueuedIdentity(saw))
            return ProcessBuilder("python3", "-c", BACKGROUND_CHECK, stub.path, "p1", step.check, sha256Hex(identity.toByteArray()),
                sha256Hex(checkNotNull(claudeComposerRegion(saw)).toByteArray())).redirectErrorStream(true).start()
                .let { it.inputStream.readBytes(); it.waitFor() }
        } finally { dir.deleteRecursively() }
    }

    private fun queue(s: String) = (claudeSendNowOffer(s, null, false) as? ClaudeOffer.QueuedOnly)?.queued?.map { it.lineSequence().first() }

    @Test fun theHelperListDoesNotRefuseTheKey() {
        for ((name, s) in listOf("two helpers" to two, "a list longer than the screen allows" to many)) {
            assertEquals(name, 2, queue(s)?.size)
            assertTrue(name, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
            assertEquals(name, 0, guard(s))
        }
    }

    @Test fun backgroundGetsPastTheHelperListToo() {
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE, two))
        assertEquals(0, guard(two, step = BackgroundStep.CLAUDE))
    }

    @Test fun aHelpersMessageUnderTheQueueKeepsTheQueue() {
        assertEquals(listOf("❯ fifth test, one: reply only THETA", "❯ fifth test, two: reply only IOTA"), queue(under))
        assertEquals(ClaudeTaskKey.CTRL_ENTER, (claudeSendNowOffer(under, null, false) as ClaudeOffer.QueuedOnly).sendKey)
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, under))
        assertEquals(0, guard(under))
    }

    @Test fun aHelpersMessageOverTheQueueIsNotOneOfYours() {
        assertEquals(listOf("❯ sixth test: reply only KAPPA"), queue(over))
        assertEquals(0, guard(over))
    }

    // A helper that reports between the confirmation and the key changes nothing the user confirmed.
    @Test fun aHelpersMessageArrivingMeanwhileDoesNotRefuse() {
        val peer = under.split("\n").last { "Message from @" in it }
        val before = under.split("\n").toMutableList().also { it.removeAt(it.lastIndexOf(peer)) }.joinToString("\n")
            .replace("ctrl+enter to send now", "⎿  Queued · ctrl+enter to send now")
        assertEquals(queue(under), queue(before))
        assertEquals(claudeQueuedIdentity(before), claudeQueuedIdentity(under))
        assertEquals(0, guard(under, saw = before))
    }

    @Test fun theSafetyRulesStillHoldUnderAHelperList() {
        fun refused(name: String, s: String, saw: String = two) {
            assertEquals(name, BACKGROUND_REFUSED_EXIT, guard(s, saw))
        }
        refused("another message", two.replace("reply only BETA", "reply only OTHER"))
        refused("typed text", two.replace("Press up to edit queued messages", "typed meanwhile"))
        refused("turn ended", two.replace("esc to interrupt", "? for shortcuts"))
        // A helper's view: its row is the filled one, so the key would go to the helper.
        val helperView = two.replace("● main", "◯ main").replaceFirst("◯ general-purpose", "● general-purpose")
        refused("a helper's view", helperView)
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, helperView))
        // Rows under the box that are not the helper list: a panel the app doesn't know.
        val panel = two.replace("● main", "  Panel\n  row\n  row\n  row")
        refused("an unknown panel", panel)
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, panel))
        // A question above a long helper list is still seen: the list does not push it out of the rows checked.
        val asked = many.replace("Hullaballooing", "Do you want to proceed? Hullaballooing")
        assertNotEquals(many, asked)
        refused("a question over the list", asked, saw = many)
        assertFalse(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, asked))
    }

    @Test fun aBareSendNowRowCountsOnlyUnderAHelpersMessage() {
        // The same words in ordinary output are not Claude's queue.
        val prose = under.replace(Regex("› Message from @"), "  Message from @")
        assertNull(queue(prose))
        assertEquals(BACKGROUND_REFUSED_EXIT, guard(prose, saw = under))
    }

    // -- Review round 1. "Simulated" screens are edited copies of a capture, not captures. --

    /** Simulated: the last message of helper-message-under-queue.ansi with a second paragraph after a blank row. */
    private val paragraphs = under.replace("reply only IOTA", "reply only IOTA\r\n\r\n  second paragraph")

    @Test fun aMessageWithABlankRowIsReadUnderAHelpersMessage() {
        assertNotEquals(under, paragraphs)
        assertEquals(listOf("❯ fifth test, one: reply only THETA", "❯ fifth test, two: reply only IOTA\n\n  second paragraph"),
            claudeQueuedMessages(paragraphs).map { q -> q.lines().joinToString("\n") { it.trimEnd() } })
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, paragraphs))
        assertEquals(0, guard(paragraphs))
        assertEquals("another second paragraph", BACKGROUND_REFUSED_EXIT, guard(paragraphs.replace("second paragraph", "other paragraph"), saw = paragraphs))
        // The same message higher in the stack, and two blank rows, which still end the message.
        val first = two.replace("reply only BETA", "reply only BETA\r\n\r\n  second paragraph")
        assertEquals(2, queue(first)?.size)
        assertEquals(0, guard(first))
        val gap = under.replace("reply only IOTA", "reply only IOTA\r\n\r\n\r\n  second paragraph")
        assertNull(queue(gap))
        assertEquals(BACKGROUND_REFUSED_EXIT, guard(gap, saw = under))
    }

    /** Simulated: the helper's row wrapped, as a narrow pane would draw it. */
    @Test fun aWrappedHelperRowKeepsTheQueue() {
        val at = under.lastIndexOf("(ctrl+o to expand)")
        val wrapped = under.substring(0, at) + "(ctrl+o to\r\n  expand)" + under.substring(at + "(ctrl+o to expand)".length)
        assertEquals(queue(under), queue(wrapped))
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, wrapped))
        assertEquals(0, guard(wrapped))
        // Other indented words between the helper's row and the key are not a wrapped helper row.
        val prose = under.substring(0, at) + "(ctrl+o to expand)\r\n  some words" + under.substring(at + "(ctrl+o to expand)".length)
        assertNull(queue(prose))
        assertEquals(BACKGROUND_REFUSED_EXIT, guard(prose, saw = under))
    }

    /** Simulated: a panel under the box whose rows only begin like the helper list. */
    @Test fun aPanelThatLooksLikeTheHelperListIsStillAPanel() {
        val list = two.substring(two.lastIndexOf("to manage")).substringAfter("\n")
        for (rows in listOf("  ● main\n  ◯ develop\n  ◯ release\n  ◯ feature-x\n  ◯ hotfix",
            "  ● maintenance mode\n  ◯ other  one\n  ◯ other  two\n  ◯ other  three")) {
            val panel = two.replace(list, rows)
            assertNotEquals(two, panel)
            assertEquals(rows, BACKGROUND_REFUSED_EXIT, guard(panel, saw = two))
            assertFalse(rows, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, panel))
        }
    }

    /** Simulated: [rows] put between Claude's footer and its real "  ● main" helper list, so the list itself is cut. */
    private fun over(rows: String) = two.replaceFirst("to manage\u001B[0m\n\n", "to manage\u001B[0m\n$rows").also { assertNotEquals(two, it) }

    private fun assertNoKey(name: String, s: String) {
        assertFalse(name, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
        assertEquals(name, BACKGROUND_REFUSED_EXIT, guard(s, saw = two))
    }

    @Test fun aPanelOverAMainRowIsStillAPanel() {
        assertNoKey("a tall panel", over("  Switch view\n  one\n  two\n  three\n\n"))
        assertNoKey("a question", over("  Do you want to proceed?\n\n"))
        assertNoKey("a key hint", over("  Enter to select\n\n"))
        assertNoKey("a key hint under the list", two.trimEnd() + "\n  Enter to select")
    }

    @Test fun aShortPanelOverAMainRowIsStillAPanel() {
        assertNoKey("a title", over("  Switch view\n"))
        assertNoKey("a title and a blank row", over("\n  Switch view\n\n"))
        assertNoKey("two rows", over("  Switch view\n  Pick one\n\n"))
        // Claude draws its helper list one blank row under its footer in every capture.
        assertNoKey("rows right under the footer", over(""))
    }

    /** Captured: vim mode and narrow panes, helpers and two queued messages. Their footers leave out or cut "esc to interrupt". */
    private val hiddenHint = listOf("vim-insert", "vim-insert-56-columns", "vim-insert-45-columns", "vim-visual-45-columns", "footer-cut-56-columns", "footer-cut-45-columns")

    @Test fun vimModeAndNarrowPanesDoNotRefuseTheKey() {
        for (n in hiddenHint) {
            val s = cap(n)
            assertFalse(n, "esc to interrupt" in s)
            assertEquals(n, 2, queue(s)?.size)
            assertTrue(n, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
            assertEquals(n, 0, guard(s))
        }
        assertEquals(0, claudeQueueHeld(cap("vim-insert-after-ctrl-enter")))
    }

    /** Simulated: the same screens with no turn shown running, or with a panel under the footer. */
    @Test fun aHiddenHintStillNeedsARunningTurnAndNoPanel() {
        fun refused(n: String, saw: String, s: String) {
            assertNotEquals(n, saw, s)
            assertFalse(n, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
            assertEquals(n, BACKGROUND_REFUSED_EXIT, guard(s, saw))
        }
        for (n in hiddenHint) {
            val s = cap(n)
            val rows = s.split("\n")
            val spinner = rows.indexOfLast { Regex("^[*·✢✳✶✻✽] .*… \\(").containsMatchIn(stripAnsi(it)) }
            assertTrue(n, spinner > 0)
            fun with(row: String) = rows.toMutableList().also { it[spinner] = row }.joinToString("\n")
            refused("$n: turn ended", s, with("✻ Cooked for 5s"))
            refused("$n: only helpers run", s, with("✻ Waiting for 3 background agents to finish"))
            refused("$n: a row of output after the spinner", s, with(rows[spinner] + "\n● Done"))
            assertNull(n, queue(with("✻ Cooked for 5s")))
            val main = rows.indexOfLast { stripAnsi(it).trimEnd() == "  ● main" }
            refused("$n: a panel", s, rows.toMutableList().also { it.add(main, "  Switch view\n") }.joinToString("\n"))
        }
    }

    private fun assertNoSendNow(name: String, s: String, saw: String = s) {
        assertNull(name, queue(s))
        assertFalse(name, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
        assertEquals(name, BACKGROUND_REFUSED_EXIT, guard(s, saw))
    }

    /** Captured: Down pressed at the computer. The task row under the box has the keyboard, drawn in reverse video; vim mode says so in no words. */
    @Test fun aFocusedTaskRowRefusesSendNow() {
        for (n in listOf("task-row-focused-vim", "task-row-focused-vim-46-columns", "task-row-focused-46-columns", "task-row-focused-56-columns"))
            assertNoSendNow(n, cap(n))
    }

    /** Simulated: other footer words, styles left out, and a cut "Waiting for" row. */
    @Test fun aHiddenHintIsOnlyACutEscToInterrupt() {
        val cut = cap("footer-cut-45-columns")
        val vim = cap("vim-insert")
        for (words in listOf("enter to view tasks", "enter to vi…", "en…", "esc to stop", "esc to st…", "/tx…", "…"))
            assertNoSendNow(words, cut.replace("· e…", "· $words").also { assertNotEquals(cut, it) }, saw = cut)
        for (words in listOf("enter to view tasks", "en…", "esc to stop"))
            assertNoSendNow("vim, $words", vim.replace("(shift+tab to cycle)", "· $words").also { assertNotEquals(vim, it) }, saw = vim)
        for ((n, s) in listOf("cut" to cut, "vim" to vim)) {
            // Without styles a focused task row can't be told from the input box.
            assertFalse(n, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, stripAnsi(s)))
            val rows = s.split("\n").toMutableList()
            rows[rows.indexOfLast { Regex("^[*·✢✳✶✻✽] .*… \\(").containsMatchIn(stripAnsi(it)) }] = "✻ Waiting for 3 background agents to fini…"
            assertNoSendNow("$n: only helpers run", rows.joinToString("\n"), saw = s)
        }
    }

    /** Simulated: a pane that cuts the footer inside "/tasks to see subagents", which stands before "esc to interrupt". Every width of it. */
    @Test fun aFooterCutInsideTheSubagentsHintDoesNotRefuseTheKey() {
        val cut = cap("footer-cut-45-columns")
        val focused = cap("task-row-focused-46-columns")
        val hint = "/tasks to see subagents"
        for (n in 1..hint.length) {
            val words = "· ${hint.take(n)}…"
            val s = cut.replace("· e…", words)
            assertNotEquals(cut, s)
            assertEquals(words, 2, queue(s)?.size)
            assertTrue(words, backgroundCheckPasses(BackgroundStep.CLAUDE_QUEUED, s))
            assertEquals(words, 0, guard(s))
            assertNoSendNow("focused, $words", focused.replace("· e…", words).also { assertNotEquals(focused, it) }, saw = focused)
        }
    }

    /** Captured: Ctrl+B in vim mode with helpers. Pressed live on both screens, Claude said "command moved to the background". */
    @Test fun backgroundWorksInVimModeWithHelpers() {
        for (n in listOf("vim-running-task", "vim-running-task-row-focused")) {
            val s = cap(n)
            assertTrue(n, claudeKeyOffer(s, null, false) is ClaudeOffer.Ready)
            assertTrue(n, backgroundCheckPasses(BackgroundStep.CLAUDE, s))
            assertEquals(n, 0, guard(s, step = BackgroundStep.CLAUDE))
        }
    }

    @Test fun afterTheKeyTheQueueIsReadAgainNotAssumed() {
        assertEquals(2, claudeQueueHeld(two))
        assertEquals(0, claudeQueueHeld(taken))
        assertEquals("Claude no longer shows 2 of the queued messages as queued.", claudeSendNowAfterText(2, 0))
        assertEquals("Claude still holds the queued message. Open Terminal to send it there.", claudeSendNowAfterText(1, 1))
        assertEquals("Claude still holds 2 queued messages. Open Terminal to send them there.", claudeSendNowAfterText(2, 2))
    }

    @Test fun aHeldQueueWithNoRowsHasNoCount() {
        // The key landed and the Queued row went, but Claude's box still offers to edit what it holds: how many is not known.
        assertEquals("Claude still holds queued messages. Open Terminal to send them there.", claudeSendNowAfterText(2, claudeQueueHeld(held)))
    }

    /** Simulated: a helper whose task reads like a dialog. Its row in the list is not one. */
    @Test fun aHelpersTaskThatReadsLikeADialogIsNotOne() {
        val row = "Running 150-second Python sleep command"
        assertTrue(row in taken)
        assertEquals(0, claudeQueueHeld(taken.replace(row, "Do you want to know why the build broke")))
    }

    @Test fun aDialogOverTheBoxHidesTheQueue() {
        fun screen(n: String) = checkNotNull(javaClass.getResource("/screens/claude/$n/screen.ansi")).readText()
        for (n in listOf("captured-2.1.332-bash-approval", "captured-2.1.332-approval-with-helper", "captured-2.1.332-edit-approval", "captured-2.1.332-single"))
            assertEquals(n, null, claudeQueueHeld(screen(n)))
        assertEquals("The app could not confirm that Claude took the queued messages. Check the pane.", claudeSendNowAfterText(1, null))
    }
}
