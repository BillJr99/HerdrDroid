package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (the chat view showed a `git ...` command running in the foreground, but the shell list didn't mark it, so
 * it couldn't be backgrounded). Real captures from a throwaway Claude Code 2.1.334 pane, where
 * the command sits on the running row itself ("  ⎿  $ git … (24s · 16 lines)") under Claude's title for it:
 * - git-foreground: a short command, one row.
 * - wrapped-foreground: a long command wrapped over three rows, the timer on its last row.
 * - script-foreground-queued: a script with a queued message under it.
 * The shells are the rows the computer listed for those panes at the same moment (pids renumbered), with the
 * command Claude's wrapper evaluates, masked as the computer masks it (a long random-looking word becomes "•••").
 */
class ForegroundShell2213Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.334-foreground/$n.ansi")).readText()
    private val git = cap("git-foreground")
    private val wrapped = cap("wrapped-foreground")
    private val script = cap("script-foreground-queued")

    private fun wrapper(pid: Int, cmd: String) = ProcInfo(pid, 1, 1, "bash", "/bin/bash -c source …", 20, 0.0, 0, shell = cmd)
    private fun child(pid: Int, ppid: Int, name: String) = ProcInfo(pid, ppid, 2, name, name, 20, 0.0, 0)

    private val gitCmd = "git -c core.pager=cat log --oneline -1 2>&1; ./check.sh"
    private val longCmd = "git -c core.pager=cat log --oneline -1 2>&1; echo \"•••\"; ./check.sh"

    @Test fun theCommandOnTheRunningRowIsTheForegroundCommand() {
        assertEquals(listOf(gitCmd), claudeForegroundCommands(git))
        assertEquals(listOf("./check.sh"), claudeForegroundCommands(script))
        // Wrapped: the rows are joined; the timer and Claude's title row are not part of it.
        val w = claudeForegroundCommands(wrapped).single()
        assertTrue(w, w.startsWith("git -c core.pager=cat log --oneline -1 2>&1; echo") && w.endsWith("./check.sh"))
        assertFalse(w, w.contains("lines)"))
    }

    @Test fun theListedShellIsMarkedForegroundAndTheBackgroundOneBackground() {
        // git-foreground: one shell, the one on screen.
        val one = listOf(wrapper(10, gitCmd), child(11, 10, "sh"), child(12, 11, "sleep"))
        val p = shellPlaces("claude", git, one)
        assertEquals(RunPlace.FOREGROUND, p[10]); assertEquals(RunPlace.FOREGROUND, p[12])
        // wrapped-foreground: the earlier shell was moved with Ctrl+B ("1 shell" in the footer); the masked long one is on screen.
        val two = listOf(wrapper(10, gitCmd), child(11, 10, "sh"), wrapper(20, longCmd), child(21, 20, "sh"))
        val q = shellPlaces("claude", wrapped, two)
        assertEquals(RunPlace.FOREGROUND, q[20]); assertEquals(RunPlace.FOREGROUND, q[21])
        assertEquals(RunPlace.BACKGROUND, q[10]); assertEquals(RunPlace.BACKGROUND, q[11])
        assertEquals(emptyList<String>(), screenOnlyForegroundCommands("claude", wrapped, two))
    }

    @Test fun aCommandTheProcessListDoesNotHaveYetIsListedFromTheScreen() {
        assertEquals(listOf(gitCmd), screenOnlyForegroundCommands("claude", git, emptyList()))
        assertEquals(listOf(gitCmd), screenOnlyForegroundCommands("claude", git, listOf(wrapper(5, "sleep 150 && git status"))))
        assertEquals(emptyList<String>(), screenOnlyForegroundCommands("claude", git, listOf(wrapper(10, gitCmd))))
        assertEquals(emptyList<String>(), screenOnlyForegroundCommands("grok", git, emptyList()))
        assertEquals(emptyList<String>(), screenOnlyForegroundCommands("claude", null, emptyList()))
    }

    @Test fun theSameScreenStillOffersBackgroundForThatTask() {
        // The Background button reads the same rows: exactly one task, so Ctrl+B is offered.
        assertTrue(claudeKeyOffer(git, null, false) is ClaudeOffer.Ready)
        assertEquals(BackgroundStep.CLAUDE, backgroundStep("claude", git))
    }

    @Test fun aDifferentCommandIsNotMatched() {
        val other = listOf(wrapper(10, "git -c core.pager=cat log --oneline -2 2>&1; ./check.sh"))
        assertEquals(RunPlace.UNKNOWN, shellPlaces("claude", git, other)[10])
        assertEquals(listOf(gitCmd), screenOnlyForegroundCommands("claude", git, other))
    }

    @Test fun theOlderShapesStillParse() {
        val bang = "! sleep 122\n  ⎿  Running… (4s)\n     (ctrl+b to run in background)\n────────────────────\n❯ \n────────────────────\n"
        assertEquals(listOf("sleep 122"), claudeForegroundCommands(bang))
        // A hint whose rows the app can't read gives no list at all (never a guess).
        val unknown = "● Something odd\n  ⎿  Running… (4s)\n     (ctrl+b to run in background)\n────────────────────\n❯ \n"
        assertEquals(emptyList<String>(), claudeForegroundCommands(unknown))
    }

    // -- Review round 2 (codex) ------------------------------------------------------------------------------------

    /** The git capture with its command replaced by [cmd] (one row). */
    private fun showing(cmd: String) = git.replace(gitCmd, cmd)

    @Test fun spacesInsideAQuotedArgumentAreNotDropped() {
        val screen = showing("echo \"a b\"; ./check.sh")
        assertEquals(listOf("echo \"a b\"; ./check.sh"), claudeForegroundCommands(screen))
        // The process list lags: the only listed wrapper is a different job whose quoted value has no space.
        val lagging = listOf(wrapper(10, "echo \"ab\"; ./check.sh"), child(11, 10, "sh"))
        assertEquals(RunPlace.UNKNOWN, shellPlaces("claude", screen, lagging)[10])
        assertEquals(listOf("echo \"a b\"; ./check.sh"), screenOnlyForegroundCommands("claude", screen, lagging))
        // A run of spaces on screen is still the same single space as the shell's.
        assertEquals(RunPlace.FOREGROUND, shellPlaces("claude", showing("echo \"a  b\";  ./check.sh"), listOf(wrapper(12, "echo \"a b\"; ./check.sh")))[12])
    }

    @Test fun aMaskedValueStandsForOneWordAndTwoMatchesAreNotCertain() {
        val screen = showing("curl -H token-abcdef0123456789 https://example.invalid/x")
        val masked = wrapper(20, "curl -H ••• https://example.invalid/x")
        assertEquals(RunPlace.FOREGROUND, shellPlaces("claude", screen, listOf(masked))[20])
        // The mask never spans words: a different URL is a different command.
        assertEquals(RunPlace.UNKNOWN, shellPlaces("claude", screen, listOf(wrapper(21, "curl -H ••• https://example.invalid/y")))[21])
        // Two listed wrappers fit the same masked screen: neither is marked, and the command is listed from the screen.
        val twins = listOf(masked, wrapper(22, "curl -H ••• https://example.invalid/x"))
        assertTrue(shellPlaces("claude", screen, twins).values.all { it == RunPlace.UNKNOWN })
        assertEquals(1, screenOnlyForegroundCommands("claude", screen, twins).size)
    }

    @Test fun aRowIsBoundToItsOwnTask() {
        val task = claudeTaskForCommand(git, gitCmd)
        assertNotNull(task)
        assertEquals(claudeRunningTask(git), task)
        assertNull(claudeTaskForCommand(git, "some other command"))
        // Another command in its place has another task identity, so a bound row refuses it.
        assertNotEquals(task, claudeRunningTask(showing("git status")))
        assertEquals("the shell's command maps to the screen's", gitCmd, foregroundCommandForShell(git, gitCmd))
    }
}
