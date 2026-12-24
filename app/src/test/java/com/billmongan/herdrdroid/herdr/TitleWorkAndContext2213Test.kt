package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.runningPill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TitleWorkAndContext2213Test {
    private val now = 1_800_000_000_000L

    private fun res(path: String): String = checkNotNull(javaClass.getResource("/$path")) {
        "Missing test resource: /$path"
    }.readText()

    private fun pane(tab: String, agent: String?): Pane =
        Pane(id = "p-$tab", tabId = "t-$tab", workspaceId = "w2", agent = agent, status = Status.IDLE, title = "", cwd = "/work/demo", tabLabel = tab)

    @Test fun footerContextExtractsRealPercentagesAcrossHarnessesFromCorpus() {
        val hermesModern = footerContext("hermes", res("golden/hermes/derived-2.2.7--approval-modern.screen.txt"), now)!!
        assertEquals(38.0, hermesModern.percent, 0.01)
        assertEquals(500_000L, hermesModern.window)

        val hermesWide = footerContext("hermes", res("golden/hermes/probe-approve-134.screen.txt"), now)!!
        assertEquals(4.0, hermesWide.percent, 0.01)
        assertEquals(500_000L, hermesWide.window)

        val hermesNarrow = footerContext("hermes", res("golden/hermes/probe-approve-60.screen.txt"), now)!!
        assertEquals(4.0, hermesNarrow.percent, 0.01)
        assertNull(hermesNarrow.window)

        val hermesPrompt = footerContext("hermes", res("golden/hermes/probe-hermes.screen.txt"), now)!!
        assertEquals(40.0, hermesPrompt.percent, 0.01)
        assertEquals(500_000L, hermesPrompt.window)

        val ompAsk = footerContext("omp", res("golden/omp/derived-2.2.8-corpus--039-omp-ask-multi-question-open.screen.txt"), now)!!
        assertEquals(66.0, ompAsk.percent, 0.01)
        assertEquals(128_000L, ompAsk.window)

        val ompWide = footerContext("omp", res("golden/omp/probe-allow-bash-134.screen.txt"), now)!!
        assertEquals(30.0, ompWide.percent, 0.01)
        assertEquals(128_000L, ompWide.window)

        val ompNarrow = footerContext("omp", res("golden/omp/probe-allow-bash-60.screen.txt"), now)!!
        assertEquals(30.0, ompNarrow.percent, 0.01)
        assertEquals(128_000L, ompNarrow.window)

        val ompHigh = footerContext("omp", res("golden/omp/probe-omp-allow-tool.screen.txt"), now)!!
        assertEquals(76.0, ompHigh.percent, 0.01)
        assertEquals(128_000L, ompHigh.window)

        val piGate = footerContext("pi", res("golden/pi/probe-gate-134.screen.txt"), now)!!
        assertEquals(4.3, piGate.percent, 0.01)
        assertEquals(128_000L, piGate.window)

        val piGateNarrow = footerContext("pi", res("golden/pi/probe-gate-60.screen.txt"), now)!!
        assertEquals(4.3, piGateNarrow.percent, 0.01)
        assertEquals(128_000L, piGateNarrow.window)

        val piAsk = footerContext("pi", res("golden/pi/probe-pi-gate-ask.screen.txt"), now)!!
        assertEquals(76.2, piAsk.percent, 0.01)
        assertEquals(128_000L, piAsk.window)

        val piQuestion = footerContext("pi", res("golden/pi/derived-2.2.8-format--long-code-question.screen.txt"), now)!!
        assertEquals(36.4, piQuestion.percent, 0.01)
        assertEquals(128_000L, piQuestion.window)

        val vibeZero = footerContext("vibe", res("golden/vibe/probe-startup-134.screen.txt"), now)!!
        assertEquals(0.0, vibeZero.percent, 0.01)
        assertEquals(202_000L, vibeZero.window)

        val vibeNarrow = footerContext("vibe", res("golden/vibe/probe-startup-60.screen.txt"), now)!!
        assertEquals(0.0, vibeNarrow.percent, 0.01)
        assertNull(vibeNarrow.window)

        val vibeActive = footerContext("vibe", res("screens/vibe/live-2026-11-22-menus/screen.ansi"), now)!!
        assertEquals(40.79, vibeActive.percent, 0.1)
        assertEquals(202_000L, vibeActive.window)

        val kiro2 = footerContext("kiro", res("screens/kiro/live-2026-11-20-composer/empty.ansi"), now)!!
        assertEquals(2.0, kiro2.percent, 0.01)
        assertNull(kiro2.window)

        val kiro3 = footerContext("kiro", res("screens/kiro/live-2026-11-22-menus/screen.ansi"), now)!!
        assertEquals(3.0, kiro3.percent, 0.01)
        assertNull(kiro3.window)

        val openCode = footerContext("opencode", res("screens/opencode/live-2026-11-20-composer/empty.ansi"), now)!!
        assertEquals(31.0, openCode.percent, 0.01)
        assertNull(openCode.window)

        val openCodeHosted = footerContext("opencode-hosted", res("screens/opencode/live-2026-11-22-session/hosted-empty.ansi"), now)!!
        assertEquals(12.0, openCodeHosted.percent, 0.01)
        assertNull(openCodeHosted.window)
    }

    @Test fun footerContextNeverFalsePositivesOnQuotaOrPromoPercentages() {
        assertNull(footerContext("claude", res("golden/claude/captured-2.1.329-auto-approval--after.screen.txt"), now))
        assertNull(footerContext("codex", res("golden/codex/captured-2026-11-13--run-command.screen.txt"), now))
        assertNull(footerContext("agy", res("golden/agy/captured-1.5.18-native-question--approval-parent.screen.txt"), now))
        assertNull(footerContext("grok", res("golden/grok/captured-1.0.92-picker-draft--privacy-dismissed.screen.txt"), now))
        assertNull(footerContext("copilot", res("golden/copilot/probe-hook-permission-134.screen.txt"), now))
        assertNull(footerContext("muse", res("golden/muse/probe-startup-usage-exhausted-134.screen.txt"), now))
        assertNull(footerContext("kiro", res("golden/kiro/probe-shell-approval-371.screen.txt"), now))
        assertNull(footerContext("opencode", res("golden/opencode/probe-perm-134.screen.txt"), now))
    }

    @Test fun resolveContextCombinesSnapshotsAndLiveFootersPerPane() {
        val gen = now / 1000L - 30L
        val snapshots = parseContextUse(
            """
            {"generated_at":$gen,"panes":[
              {"pane":"claude","pct":25.0,"window":1000000},
              {"pane":"codex","pct":31.5,"window":475000},
              {"pane":"grok","pct":44.0,"window":256000},
              {"pane":"copilot","pct":59.1,"window":200000},
              {"pane":"kiro","pct":2.0,"window":1000000},
              {"pane":"muse","pct":64.5,"window":1007997},
              {"pane":"opencode-hosted","pct":18.0,"window":200000}
            ]}
            """.trimIndent(),
            now,
        )

        for (tab in listOf("claude", "codex", "grok", "copilot", "muse", "opencode-hosted")) {
            val agent = if (tab.startsWith("opencode-")) "opencode" else tab
            assertNotNull("Expected snapshot context for $tab", resolveContext(pane(tab, agent), snapshots, "", now))
        }

        // OpenCode pane with no snapshot entry does not borrow opencode-hosted's reading,
        // and still gets live footer context from its own screen.
        assertNull(resolveContext(pane("opencode", "opencode"), snapshots, "", now))
        val ocLive = resolveContext(pane("opencode", "opencode"), snapshots, res("screens/opencode/live-2026-11-20-composer/empty.ansi"), now)!!
        assertEquals(31.0, ocLive.percent, 0.01)

        // Live screen percent updates Kiro while preserving the snapshot window size.
        val kiroLive = resolveContext(pane("kiro", "kiro"), snapshots, res("screens/kiro/live-2026-11-22-menus/screen.ansi"), now)!!
        assertEquals(3.0, kiroLive.percent, 0.01)
        assertEquals(1_000_000L, kiroLive.window)

        // Probe panes stay hidden even with live footer text or matching snapshots.
        assertNull(resolveContext(pane("probe-claude", "claude"), snapshots, res("screens/kiro/live-2026-11-22-menus/screen.ansi"), now))
    }

    @Test fun visibleWorkDetectsAgySubagentsAndClaudeHelperListFooters() {
        val agyWithSub = res("golden/agy/captured-1.5.18-native-question--approval-parent.screen.txt")
        assertEquals(1, visibleSubagentCount("agy", agyWithSub))
        assertNull(visibleSubagentCount("codex", agyWithSub))
        assertNull(visibleSubagentCount("agy", res("golden/agy/captured-1.5.18-tall--interrupted-a.screen.txt")))

        val agyWork = WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true, reportedSubagents = visibleSubagentCount("agy", agyWithSub))
        assertEquals("0 shells, 1 subagent", runningPill(agyWork, "agy", 0)?.label)

        val claudeWithHelperList = """
            | ────────────────────────────────────────────────────────────────────────────────────────────────
            | ❯
            | ────────────────────────────────────────────────────────────────────────────────────────────────
            |   ⏵⏵ auto mode on · 2 shells · ↓ to manage
            |   ● main
            |   ◯ general-purpose  Sample helper task                                         1m 10s
        """.trimMargin()
        assertEquals(2, visibleBackgroundShellCount("claude", claudeWithHelperList))
        assertEquals(1, visibleBackgroundShellCount("claude", res("screens/claude/live-2026-11-25-probe/claude-after-ctrlb.ansi")))
        assertNull(visibleBackgroundShellCount("claude", res("screens/claude/captured-2.1.329-helper-list/composer.txt")))

        // Named opencode variant resolves its agent process just like vanilla opencode.
        val ocProcs = listOf(
            ProcInfo(1, 0, 0, "bash", "/bin/bash", 10, 0.0, 1024),
            ProcInfo(2, 1, 1, "opencode", "/home/user/.opencode/bin/opencode --standalone", 10, 0.0, 1024),
            ProcInfo(3, 2, 2, "bash", "bash -c sleep 5", 5, 0.0, 1024),
        )
        assertEquals(listOf(3), WorkInfo(ocProcs, emptyList(), emptyList()).activeProcs("opencode-hosted").map { it.pid })
    }

    @Test fun failedReadFooterDoesNotOverrideFreshSnapshot() {
        val snap = parseContextUse(
            """{"generated_at":${now / 1000L - 5L},"panes":[{"pane":"kiro","pct":45.0,"window":1000000}]}""", now,
        )
        val footer = res("screens/kiro/live-2026-11-22-menus/screen.ansi")
        val kiro = pane("kiro", "kiro")
        assertEquals(3.0, resolveContext(kiro, snap, contextScreenEvidence(null, footer), now)!!.percent, 0.01)
        assertEquals(45.0, resolveContext(kiro, snap, contextScreenEvidence("the screen couldn't be read", footer), now)!!.percent, 0.01)
    }

    @Test fun olderFooterReadDoesNotOverrideNewerSnapshot() {
        val t2 = now - 5_000L
        val snap = parseContextUse(
            """{"generated_at":${t2 / 1000L},"panes":[{"pane":"kiro","pct":45.0,"window":1000000}]}""", now,
        )
        val footer = res("screens/kiro/live-2026-11-22-menus/screen.ansi")
        val kiro = pane("kiro", "kiro")
        assertEquals(45.0, resolveContext(kiro, snap, footer, now, now - 20_000L)!!.percent, 0.01)
        assertEquals(3.0, resolveContext(kiro, snap, footer, now, now - 1_000L)!!.percent, 0.01)
        assertEquals(45.0, resolveContext(kiro, snap, contextScreenEvidence("couldn't be read", footer), now, now)!!.percent, 0.01)
    }

    private fun job(pid: Int, ppid: Int, pgid: Int = 0) = ProcInfo(pid, ppid, 1, "p$pid", "p$pid", 5, 0.0, 0, null, pgid)

    @Test fun shellCountCountsIndependentJobsNotRows() {
        assertEquals(1, jobCount(listOf(job(6, 4), job(7, 6))))
        assertEquals(1, jobCount(listOf(job(6, 4, 6), job(7, 4, 6), job(8, 4, 6))))
        assertEquals(2, jobCount(listOf(job(6, 4), job(7, 6), job(9, 4), job(10, 9))))
        assertEquals(2, jobCount(listOf(job(6, 4, 4), job(9, 4, 4))))
        val w = WorkInfo(listOf(job(6, 4), job(7, 6)), emptyList(), emptyList(), agentOwnedOnly = true)
        assertEquals(1, w.shellCount("opencode"))
    }

    @Test fun leaderlessPipelineCountsOnceButCodexLaunchesInTheInheritedGroupCountTwice() {
        fun pillFor(rows: String): String? {
            val work = parseWork("""{"ok":true,"active_procs":[$rows]}""")
            return runningPill(work, "codex", 0)?.label
        }
        val stage = """{"pid":7,"ppid":4,"pgid":6,"parent_pgid":2},
            {"pid":8,"ppid":4,"pgid":6,"parent_pgid":2}"""
        val leader = """{"pid":6,"ppid":4,"pgid":6,"parent_pgid":2}"""
        val launch1 = """{"pid":9,"ppid":4,"pgid":2,"parent_pgid":2}"""
        val launch2 = """{"pid":10,"ppid":4,"pgid":2,"parent_pgid":2}"""
        assertEquals("1 shell", pillFor("$leader,$stage"))
        assertEquals("1 shell", pillFor(stage))
        assertEquals("2 shells", pillFor("$stage,$launch1"))
        assertEquals("2 shells", pillFor("$launch1,$launch2"))
    }
}
