package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (Bill: "backgrounding a task in Claude didn't move it ... running view changed"). Real captures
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
        assertTrue(claudeMovedShellCount(claudeBackgroundShellCount(a), claudeBackgroundShellCount(after)))
    }

    @Test fun aTaskThatJustEndedIsNotReportedAsMoved() {
        assertFalse(claudeMovedShellCount(1, 1))
        assertTrue(claudeMovedShellCount(null, 1))
    }

    @Test fun theCheckOnTheComputerMirrorsTheIdentityRules() {
        val py = BACKGROUND_CHECK
        assertTrue(py.contains("ttail"))
        assertTrue(py.contains("sys.argv[4]"))
    }
}
