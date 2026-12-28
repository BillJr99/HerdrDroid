package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.ProcInfo
import com.billmongan.herdrdroid.herdr.SubagentInfo
import com.billmongan.herdrdroid.herdr.TaskInfo
import com.billmongan.herdrdroid.herdr.WorkInfo
import com.billmongan.herdrdroid.herdr.visibleBackgroundShellCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.1.5: the header pill is the only way into "what's running", so it must show whenever something does. */
class RunningPillTest {
    private val proc = ProcInfo(10, 1, 1, "npm", "npm test", 5, 0.0, 1024)
    private fun sub(active: Boolean) = SubagentInfo("s", "s.jsonl", "Review", 0, active, 1)
    private fun task(running: Boolean) = TaskInfo("t", "t.out", "Build", 0, running, 1)

    @Test fun hiddenWhenNothingRanThisSession() {
        assertNull(runningPill(WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true), null, 0))
    }

    @Test fun countsShellsAndSubagentsWithASpokenDescription() {
        val pill = runningPill(WorkInfo(listOf(proc, proc.copy(pid = 11)), listOf(sub(true)), emptyList(), agentOwnedOnly = true), null, 0)!!
        assertEquals("2 shells, 1 subagent", pill.label)
        assertEquals("2 shells and 1 subagent running", pill.description)
        assertEquals(true, pill.active)
    }

    @Test fun aRunningBackgroundTaskAloneStillShowsThePill() {
        val pill = runningPill(WorkInfo(emptyList(), emptyList(), listOf(task(true)), agentOwnedOnly = true), null, 0)!!
        assertEquals("1 shell", pill.label)
        assertEquals(true, pill.active)
    }

    @Test fun unknownSubagentCountLeavesOnlyObservedWorkInThePill() {
        val work = WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)
        for (agent in listOf("codex", "claude", "grok", "agy", "omp", "opencode", "hermes")) {
            assertNull(runningPill(work, agent, 0))
            val shellPill = runningPill(work.copy(procs = listOf(proc)), agent, 0)!!
            assertEquals("1 shell", shellPill.label)
            assertEquals("1 shell running; subagent count unavailable", shellPill.description)
            assertEquals(true, shellPill.active)
            assertEquals(RunningPill("1 done", "Nothing running, 1 finished", false), runningPill(work, agent, 1))
        }
    }

    @Test fun verifiedSubagentCountsRemainVisibleForCodex() {
        val work = WorkInfo(listOf(proc), emptyList(), emptyList(), agentOwnedOnly = true, subagentsVerified = true)
        assertEquals("1 shell", runningPill(work, "codex", 0)!!.label)
        assertEquals("0 shells, 1 subagent", runningPill(work.copy(procs = emptyList(), subagents = listOf(sub(true))), "codex", 0)!!.label)
    }

    @Test fun codexCaptureActivityAndDrawerRowsDoNotVerifyPaneSubagents() {
        fun screen(name: String): String = checkNotNull(javaClass.getResource(
            "/work-captures/codex-0.172.0/$name.txt"
        )).readText()
        val target = listOf("target-working", "target-finished-child", "target-complete", "target-drawer")
            .map(::screen)
        val control = listOf("control-working", "control-complete").map(::screen)
        assertTrue(target[0].contains("• Working"))
        assertTrue(target[1].contains("• Completed `/fixture/sort_strings`"))
        assertTrue(target[2].contains("One subagent finished."))
        assertTrue(target[3].contains("/fixture/target  2") && target[3].contains("/fixture/control  1"))
        assertTrue(control[0].contains("• Working"))
        assertTrue(control[1].contains("• fixture-no-children"))

        // These are screen rows only. The pane-scoped inventory has no subagent evidence.
        val work = WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)
        for (capture in target + control) {
            val fromScreen = work.copy(reportedBackgroundShells = visibleBackgroundShellCount("codex", capture))
            assertNull(fromScreen.subagentCount("codex"))
            assertNull(runningPill(fromScreen, "codex", 0))
            assertEquals("1 shell", runningPill(fromScreen.copy(procs = listOf(proc)), "codex", 0)?.label)
        }
    }

    @Test fun claudeComposerFooterReportsBackgroundShellsWithoutCountingProcessesTwice() {
        val capture = checkNotNull(javaClass.getResource(
            "/screens/claude/live-2026-11-25-probe/claude-after-ctrlb.ansi"
        )).readText()
        val reported = visibleBackgroundShellCount("claude", capture)
        assertEquals(1, reported)
        assertNull(visibleBackgroundShellCount("codex", capture))
        assertNull(visibleBackgroundShellCount("claude", "  ⏵⏵ auto mode on · 1 shell · ↓ to manage"))
        val work = WorkInfo(listOf(proc), emptyList(), emptyList(), agentOwnedOnly = true, reportedBackgroundShells = reported)
        assertEquals("1 shell", runningPill(work, "claude", 0)!!.label)
        assertEquals("1 shell", runningPill(work.copy(procs = emptyList()), "claude", 0)!!.label)
    }

    @Test fun finishedWorkKeepsAMutedWayIn() {
        val pill = runningPill(WorkInfo(emptyList(), listOf(sub(false)), listOf(task(false)), agentOwnedOnly = true), null, 1)!!
        assertEquals("3 done", pill.label)
        assertEquals(false, pill.active)
    }
}
