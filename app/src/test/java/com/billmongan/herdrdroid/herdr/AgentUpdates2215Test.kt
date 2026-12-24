package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.15 (the user, 2026-12-04: "Make sure 2.2.15 handles all agent updates robustly by asking the user and executing the
 * update and restarting when approved"). The offers come from the harnesses' own captures (codex-0.172-update.ansi,
 * Vibe's release dialog); the outcomes are text fixtures in the shape Codex prints them, including the real failure
 * of 2026-12-04 ("Error: `sh -c '...install.sh...'` failed with status exit status: 77"), sanitized.
 */
class AgentUpdates2215Test {
    private fun res(p: String) = checkNotNull(javaClass.getResource(p)) { p }.readText().replace("\r", "")
    private val codexOffer = res("/screens/update-2.2.13/codex-0.172-update.ansi")
    private val vibeOffer = res("/screens/vibe/derived-2.2.11/release.ansi")
    private fun codex(name: String) = res("/screens/update-2.2.15/codex/$name.txt")
    private val codexSpec = checkNotNull(AgentUpdates.spec("codex"))

    // ---- offers ----

    @Test fun codexOfferHasItsVersionsAndUpdateNowApproves() {
        val p = checkNotNull(detectPrompt(stripAnsi(codexOffer), blocked = true, agent = "codex"))
        val offer = checkNotNull(AgentUpdates.offer("codex", p))
        assertEquals("0.172.0", offer.from)
        assertEquals("0.173.0", offer.to)
        assertTrue(offer.approve.label.startsWith("Update now"))
        assertTrue(AgentUpdates.isApproval("codex", p, p.choices[0]))
        assertFalse("Skip never starts an update", AgentUpdates.isApproval("codex", p, p.choices[1]))
        assertFalse(AgentUpdates.isApproval("codex", p, p.choices[2]))
    }

    @Test fun codexOfferIsConfirmedByOneCompleteRead() {
        // The chat's confirmation step: before 2.2.15 this read was unproven (no top edge), so the card stayed "reading".
        val p = checkNotNull(detectPrompt(stripAnsi(codexOffer), blocked = true, agent = "codex")).forCard()
        val read = questionRead(stripAnsi(codexOffer), p, "codex", null, blocked = true)
        assertTrue(read.topped)
        assertTrue(read.complete)
    }

    @Test fun vibeOfferApprovesOnlyUpdateNow() {
        val p = checkNotNull(detectPrompt(vibeOffer, blocked = true, agent = "vibe"))
        val offer = checkNotNull(AgentUpdates.offer("vibe", p))
        assertEquals("Update now", offer.approve.label)
        assertNotNull(offer.to)
        assertFalse(AgentUpdates.isApproval("vibe", p, p.choices.single { it.label == "Continue with current version" }))
    }

    @Test fun anOrdinaryCardOrAnotherAgentIsNoOffer() {
        val p = checkNotNull(detectPrompt(stripAnsi(codexOffer), blocked = true, agent = "codex"))
        assertNull("the same card under another harness", AgentUpdates.offer("claude", p))
        assertNull(AgentUpdates.offer("codex", p.copy(updateAvailable = false)))
        assertNull("a card the app could not verify", AgentUpdates.offer("codex", p.copy(terminalReview = true)))
        assertNull(AgentUpdates.offer("codex", null))
    }

    // ---- outcomes ----

    @Test fun whileTheUpdaterRunsItIsPending() {
        assertSame(AgentUpdates.Outcome.Pending, AgentUpdates.outcome(codexSpec, codex("updating")))
        // The dialog itself, still on screen right after the keys: nothing decided yet.
        assertSame(AgentUpdates.Outcome.Pending, AgentUpdates.outcome(codexSpec, stripAnsi(codexOffer)))
    }

    @Test fun codexFailureShowsItsExactLinesAndSession() {
        val o = AgentUpdates.outcome(codexSpec, codex("failed-77")) as AgentUpdates.Outcome.Failed
        assertTrue(o.atShell)
        assertEquals("0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", o.sessionId)
        assertTrue(o.lines.first(), o.lines.first().startsWith("Updating Codex via `sh -c"))
        assertTrue(o.lines.last(), o.lines.last().endsWith("failed with status exit status: 77"))
        assertFalse("the shell prompt is not an output line", o.lines.any { it.startsWith("user@example") })
    }

    @Test fun codexSuccessAtTheShellIsSucceeded() {
        val o = AgentUpdates.outcome(codexSpec, codex("success")) as AgentUpdates.Outcome.Succeeded
        assertTrue(o.atShell)
        assertEquals("0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", o.sessionId)
        assertTrue(o.lines.any { it.contains("Update ran successfully") })
    }

    /** 2.3.0 (the user: "saying codex update failed but it succeeded"): 0.180's longer command takes two rows. */
    @Test fun aCommandThatTakesTwoRowsIsStillTheStartOfTheUpdate() {
        val whole = codex("success-0.180-wrapped")
        val o = AgentUpdates.outcome(codexSpec, whole)
        assertTrue("$o", o is AgentUpdates.Outcome.Succeeded && o.atShell)
        val running = whole.lines().takeWhile { !it.startsWith("==> Installing") }.joinToString("\n")
        assertSame(AgentUpdates.Outcome.Pending, AgentUpdates.outcome(codexSpec, running))
        val failed = whole.replace(Regex("(?m)^🎉.*$")) { "Error: `sh -c 's=\$(curl -fsSL https://chatgpt.com/codex/install.sh) && CODEX_NON_\nINTERACTIVE=1 eval \"\$s\"'` failed with status exit status: 77" }
        assertTrue(AgentUpdates.outcome(codexSpec, failed) is AgentUpdates.Outcome.Failed)
    }

    @Test fun aSuccessWhoseStartScrolledAwayCountsOnlyRightAboveThePrompt() {
        val rows = codex("success-0.180-wrapped").trimEnd().lines()
        assertTrue(AgentUpdates.outcome(codexSpec, rows.takeLast(6).joinToString("\n")) is AgentUpdates.Outcome.Succeeded)
        val older = rows + List(4) { "something else $it" } + rows.last()
        assertTrue(AgentUpdates.outcome(codexSpec, older.takeLast(10).joinToString("\n")) is AgentUpdates.Outcome.Failed)
    }

    @Test fun codexQuittingWithoutAnyResultIsAFailureNeverASilentWait() {
        val o = AgentUpdates.outcome(codexSpec, codex("quit-no-result"))
        assertTrue(o is AgentUpdates.Outcome.Failed)
    }

    @Test fun anOldFailureAboveANewerAttemptDoesNotDecideIt() {
        val retried = codex("failed-77") + "\n" + codex("updating").lines().drop(3).joinToString("\n")
        assertSame(AgentUpdates.Outcome.Pending, AgentUpdates.outcome(codexSpec, retried))
    }

    @Test fun shellPromptRows() {
        assertTrue(AgentUpdates.atShellPrompt("x\nuser@example:~/work$\n\n"))
        assertTrue(AgentUpdates.atShellPrompt("$"))
        assertTrue(AgentUpdates.atShellPrompt("host% "))
        assertFalse("Codex's composer", AgentUpdates.atShellPrompt("› Ask Codex to do anything"))
        assertFalse("text typed after a prompt", AgentUpdates.atShellPrompt("user@example:~/work$ ls"))
        assertFalse(AgentUpdates.atShellPrompt(codex("updating")))
    }

    // ---- restart command ----

    @Test fun restartResumesTheOwnSessionOrTheLastOne() {
        assertEquals(listOf("resume", "0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"), codexSpec.resumeArgs("0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"))
        assertEquals(listOf("resume", "--last"), codexSpec.resumeArgs(null))
        // Anything but letters, digits and dashes is never typed as an id.
        assertEquals(listOf("resume", "--last"), codexSpec.resumeArgs("--help"))
        assertEquals(listOf("resume", "--last"), codexSpec.resumeArgs("abc; rm -rf x"))
        assertEquals("codex resume --last", codexSpec.resumeCommand(null))
    }

    // ---- the followed run ----

    private val pane = Pane("p1", "t", "w", "codex", Status.NEEDS_YOU, "", "/w", tabLabel = "codex", terminalId = "term1")

    private fun started(): UpdateRun {
        val p = checkNotNull(detectPrompt(stripAnsi(codexOffer), blocked = true, agent = "codex"))
        return UpdateRun.start("s", pane, checkNotNull(AgentUpdates.offer("codex", p)), now = 0)
    }

    @Test fun successGoesToRestartThenBack() {
        var run = started()
        assertEquals(UpdatePhase.UPDATING, run.phase)
        run = run.step(codex("updating"), null, Status.UNKNOWN, "term1", 1_000)
        assertEquals(UpdatePhase.UPDATING, run.phase)
        run = run.step(codex("success"), null, Status.UNKNOWN, "term1", 2_000)
        assertEquals(UpdatePhase.NEEDS_RESTART, run.phase)
        assertEquals("codex resume 0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", run.restartCommand)
        run = run.restarting(3_000)
        assertEquals(UpdatePhase.RESTARTING, run.phase)
        // Still the shell: not back yet.
        assertEquals(UpdatePhase.RESTARTING, run.step(codex("success"), null, Status.UNKNOWN, "term1", 4_000).phase)
        run = run.step(codex("back"), "codex", Status.IDLE, "term1", 5_000)
        assertEquals(UpdatePhase.BACK, run.phase)
        assertTrue(run.finished)
    }

    @Test fun successBeforeTheShellPromptWaitsForIt() {
        val noPromptYet = codex("success").lines().dropLast(1).joinToString("\n")
        val run = started().step(noPromptYet, "codex", Status.WORKING, "term1", 2_000)
        assertEquals(UpdatePhase.UPDATING, run.phase)
        assertTrue(run.note.orEmpty().contains("Waiting for the shell prompt"))
        // herdr still naming Codex at the prompt does not hold the restart back.
        assertEquals(UpdatePhase.NEEDS_RESTART, run.step(codex("success"), "codex", Status.DONE, "term1", 3_000).phase)
    }

    @Test fun failureStopsWithItsLinesAndRetryRestarts() {
        val failed = started().step(codex("failed-77"), null, Status.UNKNOWN, "term1", 2_000)
        assertEquals(UpdatePhase.FAILED, failed.phase)
        assertTrue(failed.needsYou)
        assertTrue(failed.lines.last().endsWith("exit status: 77"))
        // A failed run does nothing more by itself.
        assertSame(failed, failed.step(codex("failed-77"), null, Status.UNKNOWN, "term1", 3_000))
        val retry = checkNotNull(failed.retry(codex("failed-77"), 4_000))
        assertEquals(UpdatePhase.NEEDS_RESTART, retry.phase)
        assertEquals(2, retry.attempt)
        assertEquals("codex resume 0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", retry.restartCommand)
        // Retry never goes while the screen is not a shell prompt.
        assertNull(failed.retry(codex("updating"), 4_000))
    }

    @Test fun noResultInTenMinutesIsStalledNotSilent() {
        val run = started().step(codex("updating"), null, Status.UNKNOWN, "term1", UpdateRun.UPDATE_TIMEOUT_MS + 1)
        assertEquals(UpdatePhase.STALLED, run.phase)
        assertTrue(run.lines.any { it.startsWith("Downloading Codex") })
    }

    @Test fun aRestartThatDoesNotComeBackFails() {
        val run = started().step(codex("success"), null, Status.UNKNOWN, "term1", 2_000).restarting(3_000)
        val later = run.step(codex("success"), null, Status.UNKNOWN, "term1", 3_000 + UpdateRun.RESTART_TIMEOUT_MS + 1)
        assertEquals(UpdatePhase.RESTART_FAILED, later.phase)
    }

    @Test fun anotherTerminalInThePaneEndsTheFollow() {
        val run = started().step(codex("success"), null, Status.UNKNOWN, "term2", 2_000)
        assertEquals(UpdatePhase.FAILED, run.phase)
        assertNull("no restart is offered for a terminal it did not follow", run.retry(codex("updating"), 3_000))
    }

    // ---- notices without a dialog (strings from each harness's installed program, 2026-12-04 inventory) ----

    private fun screenWith(footer: String) = (1..20).joinToString("\n") { "transcript row $it" } + "\n\n" + footer + "\n"

    @Test fun claudeRestartToApplyNotice() {
        val n = checkNotNull(AgentUpdates.notice("claude", screenWith("  ? for shortcuts                         Update installed · restart to apply")))
        assertTrue(n.restartToApply)
        assertEquals("claude", n.harness)
        assertEquals("/exit", AgentUpdates.spec("claude")?.quitCommand)
    }

    @Test fun grokRestartToApplyNoticeHasItsVersion() {
        val n = checkNotNull(AgentUpdates.notice("grok", screenWith("Update available: v1.0.101. Restart to apply.")))
        assertTrue(n.restartToApply)
        assertEquals("1.0.101", n.to)
        assertEquals("/quit", AgentUpdates.spec("grok")?.quitCommand)
    }

    @Test fun shellUpdateNoticesOfferOnlyTheTerminal() {
        val omp = checkNotNull(AgentUpdates.notice("omp", screenWith("New version 19.4.0 is available. Run: omp update")))
        assertFalse(omp.restartToApply)
        assertEquals("19.4.0", omp.to)
        assertEquals("omp update", omp.shellCommand)
        val pi = checkNotNull(AgentUpdates.notice("pi", screenWith("New version 1.8.0 is available. Run `pi update`")))
        assertFalse(pi.restartToApply)
        val hermes = checkNotNull(AgentUpdates.notice("hermes", screenWith("⚠ update available")))
        assertEquals("hermes update", hermes.shellCommand)
        assertNull("another harness's notice", AgentUpdates.notice("codex", screenWith("New version 19.4.0 is available. Run: omp update")))
    }

    @Test fun aNoticeInTheTranscriptAboveTheStatusRowsIsNotAnOffer() {
        val stale = "Update installed · restart to apply\n" + (1..12).joinToString("\n") { "later row $it" }
        assertNull(AgentUpdates.notice("claude", stale))
        assertNull(AgentUpdates.notice("claude", screenWith("the docs say: Update available")))
    }

    @Test fun restartToApplyQuitsThenResumesTheSameSession() {
        val claudePane = Pane("p1", "t", "w", "claude", Status.IDLE, "", "/w", tabLabel = "claude", terminalId = "term1",
            sessionId = "5f0c2d8e-1a2b-4c3d-8e9f-0a1b2c3d4e5f")
        val notice = checkNotNull(AgentUpdates.notice("claude", screenWith("Update installed · restart to apply")))
        var run = UpdateRun.startRestart("s", claudePane, notice, 0)
        assertEquals(UpdatePhase.UPDATING, run.phase)
        // Still Claude's screen: waiting for it to quit.
        run = run.step(screenWith("Update installed · restart to apply"), "claude", Status.IDLE, "term1", 1_000)
        assertEquals(UpdatePhase.UPDATING, run.phase)
        run = run.step("Resume this session with:\nclaude --resume 5f0c2d8e-1a2b-4c3d-8e9f-0a1b2c3d4e5f\nuser@example:~/work$", null, Status.UNKNOWN, "term1", 2_000)
        assertEquals(UpdatePhase.NEEDS_RESTART, run.phase)
        assertEquals("claude --resume 5f0c2d8e-1a2b-4c3d-8e9f-0a1b2c3d4e5f", run.restartCommand)
        assertTrue("no transcript rows shown as update output", run.lines.isEmpty())
    }

    @Test fun aQuitThatDoesNotHappenIsReportedWithinTwoMinutes() {
        val claudePane = Pane("p1", "t", "w", "claude", Status.IDLE, "", "/w", terminalId = "term1")
        val notice = checkNotNull(AgentUpdates.notice("claude", screenWith("Update installed · restart to apply")))
        val run = UpdateRun.startRestart("s", claudePane, notice, 0)
            .step(screenWith("Update installed · restart to apply"), "claude", Status.IDLE, "term1", UpdateRun.RESTART_TIMEOUT_MS + 1)
        assertEquals(UpdatePhase.STALLED, run.phase)
        assertEquals("claude --continue", run.restartCommand)
    }

    @Test fun vibeExitsAfterItsUpgradeAndIsRestartedWithContinue() {
        val p = checkNotNull(detectPrompt(vibeOffer, blocked = true, agent = "vibe"))
        val vibePane = Pane("p2", "t", "w", "vibe", Status.NEEDS_YOU, "", "/w", terminalId = "term9")
        val run = UpdateRun.start("s", vibePane, checkNotNull(AgentUpdates.offer("vibe", p)), 0)
            .step("Resolved 42 packages\nuser@example:~/work$", null, Status.UNKNOWN, "term9", 5_000)
        assertEquals(UpdatePhase.NEEDS_RESTART, run.phase)
        assertEquals("vibe --continue", run.restartCommand)
    }

    // ---- 13-harness AgentVersions policy matrix (captured offers vs synthetic notices) ----

    private val syntheticNoticeRows = mapOf(
        "claude" to "  ? for shortcuts                         Update installed · restart to apply",
        "grok" to "Update available: v1.0.101. Restart to apply.",
        "omp" to "New version 19.4.0 is available. Run: omp update",
        "pi" to "New version 1.8.0 is available. Run `pi update`",
        "hermes" to "⚠ update available",
    )

    @Test fun allThirteenAgentVersionsHarnessesMatchExplicitUpdatePolicyMatrix() {
        val approval = setOf("codex", "vibe")
        val restart = setOf("claude", "grok")
        val terminalOnly = setOf("omp", "pi", "hermes")
        val unsupported = setOf("agy", "copilot", "freehand", "junie", "kiro", "muse", "opencode")

        val allBuckets = listOf(approval, restart, terminalOnly, unsupported)
        assertEquals(14, AgentVersions.programs.size)
        assertEquals(AgentVersions.programs.keys, allBuckets.flatten().toSet())
        assertEquals(14, allBuckets.sumOf { it.size })
        assertEquals(approval + restart, AgentUpdates.followed)

        // Captured approval dialogs: codex and vibe only.
        val codexCard = checkNotNull(detectPrompt(stripAnsi(codexOffer), blocked = true, agent = "codex"))
        val vibeCard = checkNotNull(detectPrompt(vibeOffer, blocked = true, agent = "vibe"))
        assertNotNull(AgentUpdates.offer("codex", codexCard))
        assertNotNull(AgentUpdates.offer("vibe", vibeCard))
        assertEquals("codex", AgentUpdates.spec("codex")?.herdrKind)
        assertNull(AgentUpdates.spec("vibe")?.herdrKind)
        assertNull(AgentUpdates.spec("codex")?.quitCommand)
        assertNull(AgentUpdates.spec("vibe")?.quitCommand)

        // Synthetic restart-to-apply notices: claude and grok.
        for (h in restart) {
            val spec = checkNotNull(AgentUpdates.spec(h)) { h }
            assertNotNull("$h must define a quitCommand", spec.quitCommand)
            val n = checkNotNull(AgentUpdates.notice(h, screenWith(syntheticNoticeRows.getValue(h)))) { h }
            assertTrue(h, n.restartToApply)
            assertNull("$h does not accept captured Codex offer", AgentUpdates.offer(h, codexCard))
            assertNull("$h does not accept captured Vibe offer", AgentUpdates.offer(h, vibeCard))
        }

        // Synthetic terminal-only notices: omp, pi, hermes (no spec, no automated restart).
        for (h in terminalOnly) {
            assertNull("$h must not have an automated spec", AgentUpdates.spec(h))
            val n = checkNotNull(AgentUpdates.notice(h, screenWith(syntheticNoticeRows.getValue(h)))) { h }
            assertFalse(h, n.restartToApply)
            assertEquals("$h update", n.shellCommand)
            assertNull(AgentUpdates.offer(h, codexCard))
            assertNull(AgentUpdates.offer(h, vibeCard))
        }
        val hermesBehind = checkNotNull(AgentUpdates.notice("hermes", screenWith("⚠ 3 commits behind")))
        assertFalse(hermesBehind.restartToApply)
        assertEquals("hermes update", hermesBehind.shellCommand)

        // Explicitly unsupported harnesses: safe non-action across offers and synthetic notices.
        for (h in unsupported) {
            // Junie keeps a restart-only spec (its approve never matches, so there is no offer);
            // every other unsupported harness has no spec at all.
            val spec = AgentUpdates.spec(h)
            if (h == "junie") {
                // Junie is the one exception: a restart-only spec whose approve never matches.
                assertTrue("$h keeps its restart-only spec", spec != null && spec.approve.pattern == "^$" && spec.quietSuccess)
            } else {
                assertNull("$h must have no spec", spec)
            }
            assertFalse("$h must not be followed", h in AgentUpdates.followed)
            assertNull("$h must ignore captured Codex offer", AgentUpdates.offer(h, codexCard))
            assertNull("$h must ignore captured Vibe offer", AgentUpdates.offer(h, vibeCard))
            assertFalse("$h must not approve captured Codex choice", AgentUpdates.isApproval(h, codexCard, codexCard.choices[0]))
            assertFalse("$h must not approve captured Vibe choice", AgentUpdates.isApproval(h, vibeCard, vibeCard.choices[0]))
            for ((owner, row) in syntheticNoticeRows) {
                assertNull("$h must ignore synthetic $owner notice", AgentUpdates.notice(h, screenWith(row)))
            }
            assertNull("$h must ignore generic update text", AgentUpdates.notice(h, screenWith("Update available: v9.9.9")))
        }
    }

    @Test fun crossHarnessSpoofedNoticesAreRejectedAcrossAllThirteenHarnesses() {
        for (harness in AgentVersions.programs.keys) {
            for ((owner, row) in syntheticNoticeRows) {
                val parsed = AgentUpdates.notice(harness, screenWith(row))
                if (harness == owner) {
                    assertNotNull("expected synthetic notice match for $harness", parsed)
                    assertEquals(owner, parsed?.harness)
                } else {
                    assertNull("spoofed $owner notice must be rejected for $harness", parsed)
                }
            }
        }
        // Freehand has no update parser of its own, so a generic update line is not a notice for it either.
        assertNull("freehand must ignore a generic update notice", AgentUpdates.notice("freehand", screenWith("Update available: v9.9.9")))
    }

    @Test fun oldNoticesScrolledAboveStatusAreaAreIgnoredForEveryNoticeHarness() {
        val laterRows = (1..10).joinToString("\n") { "later transcript row $it" }
        for ((harness, row) in syntheticNoticeRows) {
            val stale = "$row\n$laterRows\n"
            assertNull("old scrolled notice must be ignored for $harness", AgentUpdates.notice(harness, stale))
        }
    }

    @Test fun claudeAndGrokSessionResumeAndTerminalGuardMatrix() {
        val claudeSpec = checkNotNull(AgentUpdates.spec("claude"))
        val grokSpec = checkNotNull(AgentUpdates.spec("grok"))
        val validId = "5f0c2d8e-1a2b-4c3d-8e9f-0a1b2c3d4e5f"
        assertEquals(listOf("--resume", validId), claudeSpec.resumeArgs(validId))
        assertEquals(listOf("--continue"), claudeSpec.resumeArgs("--bad-flag"))
        assertEquals(listOf("--continue"), claudeSpec.resumeArgs("id; rm -rf /"))
        assertEquals(listOf("--continue"), grokSpec.resumeArgs(validId))

        val grokPane = Pane("p3", "t", "w", "grok", Status.IDLE, "", "/w", terminalId = "term-g1")
        val grokNotice = checkNotNull(AgentUpdates.notice("grok", screenWith(syntheticNoticeRows.getValue("grok"))))
        val replaced = UpdateRun.startRestart("s", grokPane, grokNotice, 0)
            .step("user@example:~/work$", null, Status.UNKNOWN, "term-g2", 1_000)
        assertEquals(UpdatePhase.FAILED, replaced.phase)
        assertTrue(replaced.note.orEmpty().contains("another terminal"))
    }
}
