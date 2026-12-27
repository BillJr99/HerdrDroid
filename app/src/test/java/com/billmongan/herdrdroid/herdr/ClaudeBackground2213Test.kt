package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (the user: "backgrounding a task in Claude didn't move it ... running view changed"). Real captures
 * from Claude Code 2.1.332: a foreground Bash loop whose row reads "(13s · 8 lines)" and whose
 * footer counts shells; the same task a few seconds later; and the screen after Ctrl+B.
 */
class ClaudeBackground2213Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-background/$n.txt")).readText()
    private val a = cap("foreground-tick-a")
    private val b = cap("foreground-tick-b")
    private val after = cap("after-ctrl-b")

    @Test fun theRowWithALineCountIsARunningTask() {
        assertTrue(claudeBackgroundHint(a))
        assertEquals(BackgroundStep.CLAUDE, backgroundStep("claude", a))
        assertTrue(backgroundCheckPasses(BackgroundStep.CLAUDE, b))
    }

    @Test fun theTaskIdentityIgnoresTheTickingTimerAndLineCount() {
        assertNotEquals(a, b)
        assertEquals(claudeRunningTask(a), claudeRunningTask(b))
        assertEquals("⎿  \$ for i in \$(seq 1 50); do echo tick \$i; sleep 2; done|Printing 50 ticks, two seconds apart", claudeRunningTask(a))
    }

    @Test fun aDifferentTaskHasADifferentIdentity() {
        assertNotEquals(claudeRunningTask(a), claudeRunningTask(a.replace("seq 1 50", "seq 1 60")))
    }

    @Test fun otherTimerShapesStillCount() {
        for (t in listOf("(7s)", "(1m 3s · 40 lines)", "(9s · 1 line)", "(2h 1m 5s · 3 lines)"))
            assertTrue(t, claudeBackgroundHint(a.replace("(13s · 8 lines)", t)))
        assertFalse(claudeBackgroundHint(a.replace("(13s · 8 lines)", "done")))
    }

    @Test fun afterCtrlBTheHintIsGoneAndTheFooterCountsOneMoreShell() {
        assertFalse(claudeBackgroundHint(after))
        assertNull(backgroundStep("claude", after))
        assertEquals(1, claudeBackgroundShellCount(a))
        assertEquals(2, claudeBackgroundShellCount(after))
    }

    private val hint = "     (ctrl+b to run in background)"
    private val two = a.replace(hint, hint + "\n\n● Another task · 3s\n  ⎿  \$ sleep 99 (4s · 1 line)\n" + hint)

    @Test fun theOfferNeedsOneTaskAnEmptyBoxAndNoDialog() {
        val ready = claudeKeyOffer(a, draftHold = null, dialogOpen = false)
        assertTrue(ready is ClaudeOffer.Ready)
        assertEquals(1, (ready as ClaudeOffer.Ready).shellsBefore)
        assertEquals("❯", ready.composerRegion)
        assertTrue(claudeKeyOffer(a, "a draft", false) is ClaudeOffer.Refused)
        assertTrue(claudeKeyOffer(a, null, true) is ClaudeOffer.Refused)
        assertTrue(claudeKeyOffer(after, null, false) is ClaudeOffer.Refused)
        val tooMany = claudeKeyOffer(two, null, false) as ClaudeOffer.Refused
        assertEquals(2, claudeRunningTasks(two).size)
        assertTrue(tooMany.why, tooMany.why.contains("2 running tasks"))
    }

    @Test fun theTextNeverClaimsAMove() {
        assertEquals("Sent Ctrl+B; check the pane", claudeKeySentText(ClaudeTaskKey.CTRL_B))
        assertEquals("Sent Ctrl+Enter; check the pane", claudeKeySentText(ClaudeTaskKey.CTRL_ENTER))
        for (key in listOf(ClaudeTaskKey.CTRL_ENTER, ClaudeTaskKey.CTRL_X_CTRL_S)) {
            assertEquals(null, claudeKeyShown(claudeKeySentText(key)))
            assertEquals(null, claudeKeyShown(claudeKeySentText(key) + ". " + claudeSendNowAfterText(2, 0)))
            assertEquals(claudeSendNowAfterText(2, 1), claudeKeyShown(claudeKeySentText(key) + ". " + claudeSendNowAfterText(2, 1)))
            assertEquals(claudeSendNowAfterText(2, null), claudeKeyShown(claudeKeySentText(key) + ". " + claudeSendNowAfterText(2, null)))
        }
        for (said in listOf("Sent Ctrl+B; check the pane", "Not sent: this pane is closing.")) assertEquals(said, claudeKeyShown(said))
        assertEquals("No change seen yet.", claudeKeyAfterText(1, 1))
        assertEquals("No change seen yet.", claudeKeyAfterText(null, 2))
        assertEquals("Claude now shows 2 background tasks (it showed 1).", claudeKeyAfterText(1, 2))
        // 2.2.18: Claude Code 2.1.346 names a third key, Ctrl+X then Ctrl+S, for its send-now.
        assertEquals(listOf("ctrl+b", "ctrl+enter", "ctrl+x ctrl+s"), ClaudeTaskKey.entries.map { it.key })
    }

    /** Runs the generated guard for real (python3 and a stub herdr), as the computer would. */
    private fun runGuard(screen: String, taskScreen: String = a, boxScreen: String = taskScreen, offset: Int = 0, status: String = "working"): Int? {
        val py = runCatching { ProcessBuilder("python3", "--version").redirectErrorStream(true).start().waitFor() }.getOrNull()
        if (py != 0) return null
        val dir = java.nio.file.Files.createTempDirectory("guard").toFile()
        try {
            java.io.File(dir, "screen.txt").writeText(screen)
            val stub = java.io.File(dir, "herdr")
            stub.writeText("#!/bin/sh\nif [ \"\$2\" = read ]; then cat '${dir}/screen.txt'; else echo '{\"result\":{\"pane\":{\"agent_status\":\"$status\",\"scroll\":{\"offset_from_bottom\":$offset}}}}'; fi\n")
            stub.setExecutable(true)
            val args = mutableListOf("python3", "-c", BACKGROUND_CHECK, stub.path, "p1", "claude",
                sha256Hex(checkNotNull(claudeRunningTask(taskScreen)).toByteArray()), sha256Hex(checkNotNull(claudeComposerRegion(boxScreen)).toByteArray()))
            return ProcessBuilder(args).redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() }
        } finally { dir.deleteRecursively() }
    }

    @Test fun theGuardOnTheComputerRefusesADraftADialogTwoTasksAScrolledViewAndAChangedTask() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(a) != null)
        assertEquals("same task, ticking", 0, runGuard(b, taskScreen = a))
        assertEquals("a draft typed since the app's read", BACKGROUND_REFUSED_EXIT,
            runGuard(a.lines().toMutableList().also { r -> r[r.indexOfLast { it.startsWith("❯") }] = "❯ typed meanwhile" }.joinToString("\n"), taskScreen = a))
        assertEquals("a dialog", BACKGROUND_REFUSED_EXIT, runGuard(a.trimEnd() + "\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n Esc to cancel"))
        assertEquals("two tasks", BACKGROUND_REFUSED_EXIT, runGuard(two, taskScreen = a))
        assertEquals("scrolled back", BACKGROUND_REFUSED_EXIT, runGuard(a, offset = 3))
        assertEquals("a different task", BACKGROUND_REFUSED_EXIT, runGuard(a.replace("seq 1 50", "seq 1 60"), taskScreen = a))
        assertEquals("no task", BACKGROUND_REFUSED_EXIT, runGuard(after, taskScreen = a))
    }

    @Test fun theHostGuardChecksTheFirstWrappedCommandRowToo() {
        val wrapped = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-foreground/wrapped-foreground.ansi")).readText()
        val ticking = wrapped.replace("(15s · 13 lines)", "(19s · 17 lines)")
        org.junit.Assume.assumeTrue("python3 needed", runGuard(wrapped, taskScreen = wrapped) != null)
        assertEquals(0, runGuard(ticking, taskScreen = wrapped))
        assertEquals(BACKGROUND_REFUSED_EXIT, runGuard(ticking.replace("⎿  $ git -c core.pager=cat log --oneline -1",
            "⎿  $ git -c core.pager=cat log --oneline -2"), taskScreen = wrapped))
    }

    /** [screen] with [rows] added inside the input box, under its prompt row (a multiline draft). */
    private fun withBoxRows(screen: String, vararg rows: String) = screen.lines().toMutableList().also { l ->
        l.addAll(l.indexOfLast { it.startsWith("❯") } + 1, rows.toList())
    }.joinToString("\n")

    private val esc = "\u001B"
    /** [screen] with the prompt row replaced by [row] (styles allowed). */
    private fun withPromptRow(screen: String, row: String) = screen.lines().toMutableList().also { l ->
        l[l.indexOfLast { it.startsWith("❯") }] = row
    }.joinToString("\n")

    @Test fun theBoxIsTheWholeRegionBetweenItsRulesWithItsStyles() {
        assertEquals("❯", claudeComposerRegion(a))
        assertEquals("❯\n  second", claudeComposerRegion(withBoxRows(a, "  second")))
        assertEquals("❯ ${esc}[2mrun the tests", claudeComposerRegion(withPromptRow(a, "❯ ${esc}[2mrun the tests${esc}[0m   ")))
        assertNull("no box, no region", claudeComposerRegion(after.lines().filterNot { it.startsWith("─") }.joinToString("\n")))
        assertNull(claudeComposerRegion("hello"))
    }

    @Test fun theGuardRefusesAMultilineDraftUnderAnEmptyFirstRow() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(a) != null)
        // Codex review 2, finding 1: the first row stays "❯" and the draft is on the row under it.
        assertEquals(BACKGROUND_REFUSED_EXIT, runGuard(withBoxRows(a, "  half a plan", "  and more"), taskScreen = a, boxScreen = a))
        assertEquals("unchanged box", 0, runGuard(b, taskScreen = a, boxScreen = a))
    }

    @Test fun theGuardRefusesASuggestionAcceptedIntoADraftWithTheSameCharacters() {
        val muted = withPromptRow(a, "❯ ${esc}[2mrun the tests${esc}[0m")
        val typed = withPromptRow(a, "❯ run the tests")
        org.junit.Assume.assumeTrue("python3 needed", runGuard(a) != null)
        assertEquals("the app saw the muted suggestion and it is still muted", 0, runGuard(muted, taskScreen = muted, boxScreen = muted))
        // Same plain text, different styles: a draft now.
        assertEquals(stripAnsi(muted), stripAnsi(typed))
        assertEquals(BACKGROUND_REFUSED_EXIT, runGuard(typed, taskScreen = muted, boxScreen = muted))
        assertEquals("a different grey is a different box too", BACKGROUND_REFUSED_EXIT,
            runGuard(withPromptRow(a, "❯ ${esc}[38;2;1;2;3mrun the tests${esc}[0m"), taskScreen = muted, boxScreen = muted))
    }

    @Test fun theGuardRefusesAStatusOnlyChangeAndAnUnnamedStatus() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(a) != null)
        // Codex review 2, finding 2: same task, same box, no dialog phrase; only herdr's status moved to blocked.
        assertEquals(0, runGuard(a, status = "idle"))
        assertEquals(0, runGuard(a, status = "working"))
        for (status in listOf("blocked", "done", "unknown", "")) assertEquals(status, BACKGROUND_REFUSED_EXIT, runGuard(a, status = status))
    }

    @Test fun theGuardRefusesPanelsAndATallFooterThatTheOnePhraseListMisses() {
        org.junit.Assume.assumeTrue("python3 needed", runGuard(a) != null)
        for (hint in listOf("  Esc to close", "  Enter to select · ↑/↓ to navigate", "  Tab to amend", "  Esc to go back"))
            assertEquals(hint, BACKGROUND_REFUSED_EXIT, runGuard(a.trimEnd() + "\n" + hint))
        assertEquals("a long panel under the box", BACKGROUND_REFUSED_EXIT, runGuard(a.trimEnd() + "\n  one\n  two\n  three\n  four"))
        // A rule-less screen: no box to compare, so no key.
        assertEquals(BACKGROUND_REFUSED_EXIT, runGuard(a.lines().filterNot { it.startsWith("─") }.joinToString("\n")))
    }

    @Test fun theCheckOnTheComputerMirrorsTheIdentityRules() {
        val py = BACKGROUND_CHECK
        assertTrue(py.contains("ttail"))
        assertTrue(py.contains("sys.argv[4]"))
        assertTrue(py.contains("sys.argv[5]"))
    }
}
