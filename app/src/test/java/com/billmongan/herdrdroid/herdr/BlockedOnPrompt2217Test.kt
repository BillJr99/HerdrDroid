package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.herdr.screenAskable
import com.billmongan.herdrdroid.ui.PaneAttention
import com.billmongan.herdrdroid.ui.paneAttention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.17 (hd2217, the user: a pane stuck on a question while herdr calls it idle): one shared rule in
 * [markScreenNeedsYou]. After every per-agent reason, any pane with an agent, not a probe, scroll
 * offset 0 and status DONE, IDLE or WORKING whose tail holds a real choice prompt (two or more
 * choices, no fallback region, not a picker the user opened from the agent's own input) is shown
 * NEEDS_YOU, keeping herdr's status in [Pane.screenNeedsYouFrom] so sends are unchanged.
 *
 * One case per existing capture fixture, plus the Freehand and Junie fixtures. A fixture that only
 * shows ordinary output, a slash menu, a model
 * picker the user opened, or a placeholder stays exactly as herdr called it.
 */
class BlockedOnPrompt2217Test {
    private data class Case(
        val agent: String,
        val fixture: String,
        val statuses: List<Status> = listOf(Status.DONE, Status.IDLE, Status.WORKING),
    )

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    /** The Freehand picker reports the row its arrow marks, not always the first. */
    @Test fun theFreehandPickerReportsTheRowItsArrowMarks() {
        // SIMULATED: the capture starts under the list of files; 2.2.20 needs it on the screen to offer the options.
        val screen = res("/screens/freehand/captured-2.2.17/fixture-undo.txt")
            .replace("\n Undo these changes?", "\n  Restore the files to how they were before “tidy up”:\n    restore           main.py\n\n Undo these changes?")
            .replace(" ❯ No, keep them", "   No, keep them")
            .replace("   Yes, restore these files", " ❯ Yes, restore these files")
        val prompt = detectPrompt(screen, blocked = false, agent = "freehand") ?: error("no prompt")
        assertEquals("2", prompt.selected)
        assertEquals("Yes, restore these files", prompt.choices.single { it.keys == prompt.selected }.label)
        // The pane is still promoted, and its card is the marked row.
        val shown = markScreenNeedsYou(listOf(pane("freehand", Status.IDLE)), mapOf("pane" to screen)).single()
        assertEquals(Status.NEEDS_YOU, shown.status)
    }

    /** 2.2.17 review M1: a pane with any agent, not a probe, at scroll 0 is read, whatever its
     *  agent's wake regex. */
    @Test fun anyAgentPaneIsScreenAskable() {
        assertTrue(screenAskable(listOf(pane("gemini", Status.IDLE))).isNotEmpty())
        assertTrue(screenAskable(listOf(pane("cursor", Status.WORKING))).isNotEmpty())
        assertTrue(screenAskable(listOf(pane("amp", Status.DONE))).isNotEmpty())
    }

    /** 2.2.17 review M2: an answered Junie dialog scrolled above newer output is not a live card. */
    @Test fun anAnsweredJuniePermissionAboveNewerOutputDoesNotPromote() {
        val answered = res("/screens/junie/captured-2.2.17/fixture-permission.txt") +
            "\n  ✓ Allowed once\n\n  junie> " // Junie's idle prompt below the old dialog
        val shown = markScreenNeedsYou(listOf(pane("junie", Status.IDLE)), mapOf("pane" to answered)).single()
        assertEquals(Status.IDLE, shown.status)
        assertNull(detectPrompt(answered, blocked = false, agent = "junie")?.takeIf { it.claudeAsk })
    }

    /** A marker that no row matches (a redraw left it behind) falls back to the first row's key. */
    @Test fun theFreehandPickerPointsToTheTerminalWhenItsMarkerMatchesNoRow() {
        val screen = res("/screens/freehand/captured-2.2.17/fixture-undo.txt")
            .replace("\n ❯ No, keep them", "\n ❯\n   No, keep them")
        val prompt = detectFreehandPicker(screen) ?: error("no freehand prompt")
        assertTrue("2.2.20: the chosen row is never assumed", prompt.terminalReview && prompt.choices.isEmpty())
        assertEquals(prompt, detectPrompt(screen, blocked = false, agent = "freehand"))
    }

    private fun pane(agent: String, status: Status) =
        Pane("pane", "tab", "window", agent, status, "", "/work", terminalId = "terminal")

    /** A genuine on-screen choice prompt for each agent, from captures/ or screens/. */
    private val questions = listOf(
        Case("claude", "/captures/hd2217/claude/multi-q1.txt"),
        Case("claude", "/captures/hd2215/claude/20-reask-1.txt"),
        Case("claude", "/captures/claude-2214-composer/question.txt"),
        Case("codex", "/captures/hd2215/codex/32-narrow-question.txt"),
        Case("codex", "/captures/hd2214-keys/codex/02-question.ansi"),
        Case("opencode", "/captures/hd2215/opencode/30-narrow-question.txt", listOf(Status.DONE, Status.IDLE)),
        Case("opencode", "/captures/hd2215/opencode/34-approval-sudo.txt", listOf(Status.DONE, Status.IDLE)),
        Case("vibe", "/captures/hd2215-cards/vibe/trust-134x47.visible.ansi"),
        Case("vibe", "/captures/hd2215-submit/vibe/live-dialog-1.ansi"),
        Case("hermes", "/captures/hd2215/hermes/20-approval-try.txt"),
        Case("hermes", "/captures/hd2215-hermes-approval/hermes/live.txt"),
        Case("copilot", "/captures/hd2215-keys/copilot/30-narrow-question.ansi"),
        Case("copilot", "/captures/hd2214-keys/copilot/02-question.ansi"),
        Case("pi", "/screens/pi/derived-2.2.8-format/long-code-question.txt"),
        Case("grok", "/captures/hd2214-keys/grok/02-question.ansi"),
        Case("grok", "/captures/grok-4.7-2213/grok-prompt-auto-review.txt"),
        Case("agy", "/captures/hd2215/agy/30-narrow-question.txt"),
        Case("agy", "/captures/agy-1.5.18/question-alpha.txt"),
        Case("kiro", "/captures/hd2215-cards/kiro/approval-echo-134x47.visible.ansi"),
        Case("omp", "/captures/hd2215/omp/30-narrow-question.txt"),
        Case("omp", "/captures/omp-19.3-other/07-q2.txt"),
        Case("muse", "/screens/muse/captured-2.2.12-ci/trust-134.txt"),
        Case("freehand", "/screens/freehand/captured-2.2.17/fixture-trust.txt"),
        Case("freehand", "/screens/freehand/captured-2.2.17/fixture-undo.txt"),
        Case("junie", "/screens/junie/captured-2.2.17/fixture-trust.txt"),
        Case("junie", "/screens/junie/captured-2.2.17/fixture-permission.txt"),
    )

    /** Ordinary output, slash menus, user-opened model pickers and placeholders stay as they are. */
    private val quiet = listOf(
        Case("agy", "/screens/agy/live-2026-12-04-2215/agy-model-picker.ansi"),
        Case("claude", "/screens/claude/live-2026-12-04-2215/claude-model-picker.ansi"),
        Case("codex", "/screens/codex/live-2026-12-04-2215/codex-model-picker.ansi"),
        Case("copilot", "/screens/copilot/live-2026-12-04-2215/copilot-model-picker.ansi"),
        Case("omp", "/screens/omp/live-2026-12-04-2215/omp-model-picker.ansi"),
        Case("pi", "/screens/pi/live-2026-12-04-2215/pi-model-picker.ansi"),
        Case("agy", "/captures/agy-1.5.18/deny-completed.txt"),
        Case("agy", "/captures/hd2215/agy/32-narrow-after.txt"),
        Case("claude", "/captures/claude-2214-composer/ordinary-after-cancel.txt"),
        Case("hermes", "/captures/hd2215/hermes/23-after-deny.txt"),
        Case("opencode", "/captures/hd2215/opencode/32-narrow-after.txt"),
        Case("freehand", "/screens/freehand/captured-2.2.17/fixture-idle.txt"),
        Case("freehand", "/screens/freehand/captured-2.2.17/fixture-working.txt"),
        Case("freehand", "/screens/freehand/captured-2.2.17/fixture-idle-placeholder.txt"),
        Case("junie", "/screens/junie/captured-2.2.17/fixture-idle.txt"),
    )

    @Test fun aRealChoicePromptBlocksWhateverHerdrSaysAndKeepsTheSendRoute() {
        for ((agent, fixture, statuses) in questions) {
            for (herdr in statuses) {
                val key = "$agent $fixture ${herdr.name}"
                val shown = markScreenNeedsYou(listOf(pane(agent, herdr)), mapOf("pane" to res(fixture))).single()
                assertEquals(key, Status.NEEDS_YOU, shown.status)
                // Every agent that keeps herdr's status for sending must keep it here too.
                if (shown.screenNeedsYouFrom != null) {
                    assertEquals(key, herdr, shown.screenNeedsYouFrom)
                    assertEquals(key, herdr, shown.sendStatus)
                }
            }
        }
    }

    @Test fun theSharedHelperFiresForAnAgentWithNoPerAgentReason() {
        // Freehand and Junie have no per-agent mark; only the shared rule can promote them.
        for ((agent, fixture) in listOf(
            "freehand" to "/screens/freehand/captured-2.2.17/fixture-trust.txt",
            "freehand" to "/screens/freehand/captured-2.2.20/undo-wide.ansi",
            "junie" to "/screens/junie/captured-2.2.17/fixture-trust.txt",
            "junie" to "/screens/junie/captured-2.2.17/fixture-permission.txt",
        )) {
            val tail = res(fixture)
            val reason = screenChoicePromptReason(tail, agent)
            assertTrue("$agent $fixture should give a shared reason, got null", reason != null)
            val shown = markScreenNeedsYou(listOf(pane(agent, Status.IDLE)), mapOf("pane" to tail)).single()
            assertEquals("$agent $fixture", Status.NEEDS_YOU, shown.status)
            assertEquals("$agent $fixture keeps herdr's status", Status.IDLE, shown.screenNeedsYouFrom)
            assertEquals("$agent $fixture sends unchanged", Status.IDLE, shown.sendStatus)
        }
    }

    @Test fun idleScreensAndUserOpenedPickersDoNotBlock() {
        for ((agent, fixture, _) in quiet) {
            val key = "$agent $fixture"
            val shown = markScreenNeedsYou(listOf(pane(agent, Status.IDLE)), mapOf("pane" to res(fixture))).single()
            assertTrue("$key must not become NEEDS_YOU, became ${shown.status}", shown.status != Status.NEEDS_YOU)
            assertNull("$key must not set screenNeedsYouFrom", shown.screenNeedsYouFrom)
        }
    }

    @Test fun aPromptGoneFromTheScreenLeavesThePaneIdleAgain() {
        // The same pane, re-read after the answer: the mark follows the screen, never the last prompt.
        for ((agent, question, after) in listOf(
            Triple("agy", "/captures/hd2215/agy/30-narrow-question.txt", "/captures/hd2215/agy/32-narrow-after.txt"),
            Triple("claude", "/captures/hd2215/claude/20-reask-1.txt", "/captures/hd2215/claude/22-reask-done.txt"),
            Triple("codex", "/captures/hd2215/codex/32-narrow-question.txt", "/captures/hd2215-tall/codex/after-esc.recent.txt"),
            Triple("hermes", "/captures/hd2215/hermes/20-approval-try.txt", "/captures/hd2215/hermes/23-after-deny.txt"),
            Triple("opencode", "/captures/hd2215/opencode/30-narrow-question.txt", "/captures/hd2215/opencode/32-narrow-after.txt"),
            Triple("freehand", "/screens/freehand/captured-2.2.17/fixture-trust.txt", "/screens/freehand/captured-2.2.17/fixture-idle.txt"),
            Triple("junie", "/screens/junie/captured-2.2.17/fixture-permission.txt", "/screens/junie/captured-2.2.17/fixture-idle.txt"),
        )) {
            val p = pane(agent, Status.DONE)
            val blocked = markScreenNeedsYou(listOf(p), mapOf(p.id to res(question))).single()
            assertEquals("$agent blocked", Status.NEEDS_YOU, blocked.status)
            val cleared = markScreenNeedsYou(listOf(p), mapOf(p.id to res(after))).single()
            assertEquals("$agent cleared", Status.DONE, cleared.status)
            assertNull("$agent cleared keeps no screen mark", cleared.screenNeedsYouFrom)
        }
    }

    @Test fun theMarkedPaneReachesTheDrawerProvidersListAndNotificationOrder() {
        // The board, drawer and widget sort panes by paneAttention, so a promoted pane moves first.
        val agy = pane("agy", Status.IDLE).copy(id = "w:p-agy")
        val idle = pane("claude", Status.IDLE).copy(id = "w:p-idle")
        val marked = markScreenNeedsYou(
            listOf(idle, agy),
            mapOf(agy.id to res("/captures/hd2215/agy/30-narrow-question.txt"), idle.id to "> ordinary output\n"),
        )
        val ordered = marked.sortedWith(compareBy({ paneAttention(it.status) }, { it.agent }))
        assertEquals("agy", ordered.first().agent)
        assertEquals(PaneAttention.QUESTION, paneAttention(marked.first { it.agent == "agy" }.status))
        // A notification pass reads pane.status, so the promoted pane is the waiting one.
        assertEquals(1, marked.count { it.status == Status.NEEDS_YOU })
    }

    @Test fun agentWithoutWakeRegexPreservesSendStatusWhenPromotedBySharedFallback() {
        val tail = "Allow running this command?\n\n❯ 1. Yes\n  2. No\n"
        for (agent in listOf("cursor", "freehand", "junie")) {
            val shown = markScreenNeedsYou(listOf(pane(agent, Status.IDLE)), mapOf("pane" to tail)).single()
            assertEquals("$agent promoted", Status.NEEDS_YOU, shown.status)
            assertEquals("$agent keeps screenNeedsYouFrom", Status.IDLE, shown.screenNeedsYouFrom)
            assertEquals("$agent preserves sendStatus", Status.IDLE, shown.sendStatus)
        }
    }

    @Test fun junieThreeChoicePermissionFollowedByIdleLineIsIgnored() {
        val after = "Allow running this command?\n\n→ Allow once\n  Always allow (git status)\n  Deny\njunie>\n"
        assertNull("3-choice permission followed by an idle line is not live", detectJuniePermission(after))
    }

    @Test fun freehandAndJunieWakeRegexesAndInstalledNamesCoexistAfterBaseMerge() {
        assertTrue("freehand" in INSTALLED_AGENT_NAMES)
        assertTrue("junie" in INSTALLED_AGENT_NAMES)
        assertTrue(Regex(extraScreenWakeRegex("freehand")!!).containsMatchIn("  ↑↓ move · enter select · esc cancel"))
        assertTrue(Regex(extraScreenWakeRegex("junie")!!).containsMatchIn("  Or type your own answer…"))
    }
}
