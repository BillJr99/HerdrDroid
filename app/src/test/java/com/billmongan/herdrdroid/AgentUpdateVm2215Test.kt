package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UpdatePhase
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (Bill, 2026-12-04: "handles all agent updates robustly by asking the user and executing the update and
 * restarting when approved"): from Codex's own update card, Update now goes as the card's guarded keys, the app
 * follows the update, restarts Codex on its own session once the update said it worked and the pane is at its shell
 * prompt, and confirms Codex is back. A failure shows its lines and Retry, and nothing more is typed until Retry.
 */
@RunWith(AndroidJUnit4::class)
class AgentUpdateVm2215Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(p: String) = checkNotNull(javaClass.getResource(p)) { p }.readText().replace("\r", "").trimEnd()
    private val offer = stripAnsi(res("/screens/update-2.2.13/codex-0.172-update.ansi"))
    private fun codex(name: String) = res("/screens/update-2.2.15/codex/$name.txt")
    private val sessionId = "0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"

    private fun approve(f: SuccessiveCardAnswerTest.Fixture, after: String) = with(f) {
        vm.updatePollMs = 10
        status(Status.NEEDS_YOU)
        repeat(3) { readSelectedPane() }
        // The chat's own card lookup, as AgentScreen makes it (no bypass).
        val card = chatCard(f, "Codex")
        assertTrue(card.question, card.updateAvailable)
        val target = checkNotNull(vm.paneTextTarget)
        afterKeys = { keys ->
            assertEquals("Update now is the highlighted row: Enter only", "enter", keys)
            status(Status.DONE)
            after
        }
        vm.answerChoice("p1", card, card.choices.first { it.label.startsWith("Update now") }, target = target)
        drainWithTime { !vm.answerInFlight("p1") }
        assertEquals("sent: $sent; screen now: ${vm.paneText.lines().takeLast(3)}", listOf("enter"), sent)
        card
    }

    /** The card the chat shows: [AppViewModel.questionCardFor] over [AppViewModel.cardParse] of the live read. */
    private fun chatCard(f: SuccessiveCardAnswerTest.Fixture, agentName: String) =
        checkNotNull(f.vm.questionCardFor("p1", f.vm.cardParse("p1", f.vm.paneText), agentName)) { "no chat card for: ${f.vm.paneText.lines().takeLast(6)}" }

    private fun withFixture(agent: String, frame: String, status: Status, body: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.status(status)
            repeat(3) { f.readSelectedPane() }
            f.body()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---- every offer and notice through the chat's real lookup ----

    /**
     * U1 V3 background hold: an accepted Vibe update reaches NEEDS_RESTART while the app is
     * backgrounded and does NOT restart there (nothing is typed into a pane from the
     * background); foregrounded again it restarts exactly once and never replays across
     * further polls. Synthetic screens only; no live process or keys.
     */
    @Test fun vibeUpdateRestartHoldsInBackgroundThenRestartsOnceOnForeground() {
        val f = SuccessiveCardAnswerTest.Fixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"))
        try {
            with(f) {
                vm.updatePollMs = 10
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = chatCard(f, "Vibe")
                assertTrue(card.updateAvailable)
                val target = checkNotNull(vm.paneTextTarget)
                val shell = "user@host:~/w$"
                afterSend = "Vibe is back"
                afterKeys = { keys ->
                    assertEquals("Update now is the highlighted row: Enter only", "enter", keys)
                    status(Status.DONE)
                    "Updating Vibe…"
                }
                vm.answerChoice("p1", card, card.choices.first { it.label == "Update now" }, target = target)
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(listOf("enter"), sent)
                drainWithTime { vm.updateRunFor("p1") != null }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)

                // Background first, THEN the shell prompt: the follow reaches NEEDS_RESTART
                // but the restart waits while backgrounded, across several polls.
                foreground(false)
                frame = shell
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.NEEDS_RESTART }
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(UpdatePhase.NEEDS_RESTART, vm.updateRunFor("p1")?.phase)
                assertEquals("no restart may be typed from the background: $sent", listOf("enter"), sent)

                // Foreground resumes: exactly one guarded restart, then BACK, and no replay.
                foreground(true)
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals("one guarded shell restart, vibe --continue, then Enter",
                    listOf("enter", "text:vibe --continue", "enter"), sent)
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals("no replay across further polls: $sent", 3, sent.size)
                assertEquals(UpdatePhase.BACK, vm.updateRunFor("p1")?.phase)
                vm.dismissUpdate("p1")
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * U1 V3 uncertain restart: the one guarded `vibe --continue` write loses its
     * acknowledgement (exit -2, exactly what Herdr.submitUpdateRestart maps to
     * DeliveryUncertain). The run moves to RESTARTING with the uncertain note and is NEVER
     * replayed by automatic follow polls while the shell stays up: one attempt, no second
     * write, across deterministic poll ticks. Synthetic screens only; no live keys.
     */
    @Test fun vibeUncertainRestartIsNeverReplayedByFollowPolls() {
        val f = SuccessiveCardAnswerTest.Fixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"))
        try {
            with(f) {
                vm.updatePollMs = 10
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = chatCard(f, "Vibe")
                assertTrue(card.updateAvailable)
                val target = checkNotNull(vm.paneTextTarget)
                val shell = "user@host:~/w$"
                // Arm the uncertainty BEFORE the restart can happen; BACK never arrives because
                // the shell stays up (no agent comes back on screen in this fixture).
                failNextRunUncertain = true
                afterKeys = { keys ->
                    assertEquals("enter", keys)
                    status(Status.DONE)
                    "Updating Vibe…"
                }
                vm.answerChoice("p1", card, card.choices.first { it.label == "Update now" }, target = target)
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(listOf("enter"), sent)
                drainWithTime { vm.updateRunFor("p1") != null }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)

                // The shell appears: the follow attempts the restart exactly once, uncertainly.
                frame = shell
                drainWithTime {
                    vm.updateRunFor("p1")?.phase == UpdatePhase.RESTARTING &&
                        vm.updateRunFor("p1")?.note == "The restart may have gone through. Waiting for Vibe."
                }
                assertEquals("one uncertain restart attempt, then Enter",
                    listOf("enter", "text:vibe --continue", "enter"), sent)
                assertEquals(1, submits)

                // The shell stays up across further polls: RESTARTING waits for the agent and
                // never replays the write.
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(UpdatePhase.RESTARTING, vm.updateRunFor("p1")?.phase)
                assertEquals("The restart may have gone through. Waiting for Vibe.", vm.updateRunFor("p1")?.note)
                assertEquals("no replay may be attempted: $sent",
                    listOf("enter", "text:vibe --continue", "enter"), sent)
                assertEquals(1, submits)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun codexOfferIsAChatUpdateCard() = withFixture("codex", offer, Status.NEEDS_YOU) {
        val card = chatCard(this, "Codex")
        assertTrue("root cause: the reads never confirmed Codex's update prompt", card.updateAvailable)
        assertFalse(card.readingQuestion)
        assertEquals(listOf("Update now", "Skip", "Skip until next version"), card.choices.map { it.label.substringBefore(" (runs") })
        assertNotNull(com.billmongan.herdrdroid.herdr.AgentUpdates.offer("codex", card))
    }

    @Test fun vibeReleaseIsAChatUpdateCard() = withFixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"), Status.NEEDS_YOU) {
        val card = chatCard(this, "Vibe")
        assertTrue(card.updateAvailable)
        assertEquals(listOf("Update now", "Continue with current version"), card.choices.map { it.label })
        assertNotNull(com.billmongan.herdrdroid.herdr.AgentUpdates.offer("vibe", card))
    }

    /**
     * U1 Vibe V3 (stages 1-2): accepted Update now enters UPDATING on a non-shell screen; when
     * the terminal is replaced before restart (even with a shell prompt visible), the follow fails
     * closed with the exact replaced-terminal note and sends no restart launch.
     */
    @Test fun vibeReplacedTerminalDuringUpdateFailsWithoutRestart() =
        withFixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"), Status.NEEDS_YOU) {
            vm.updatePollMs = 10
            val card = chatCard(this, "Vibe")
            val target = checkNotNull(vm.paneTextTarget)
            afterKeys = { keys ->
                assertEquals("enter", keys)
                status(Status.WORKING)
                "Upgrading mistral-vibe..."
            }
            vm.answerChoice("p1", card, card.choices.single { it.label == "Update now" }, target = target)
            drainWithTime { !vm.answerInFlight("p1") && vm.updateRunFor("p1")?.phase == UpdatePhase.UPDATING }
            assertEquals(listOf("enter"), sent)
            assertEquals(0, submits)
            assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)
            assertEquals(target.pane.terminalId, vm.updateRunFor("p1")?.terminalId)

            terminal = "replacement-term"
            frame = "user@host:~/w$"
            status(Status.DONE)
            drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.FAILED }
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
            val failed = checkNotNull(vm.updateRunFor("p1"))
            assertEquals(UpdatePhase.FAILED, failed.phase)
            assertTrue(failed.needsYou)
            assertEquals("The pane now shows another terminal. Nothing more was sent.", failed.note)
            assertEquals(listOf("enter"), sent)
            assertEquals(0, submits)

            // Stage 3: explicit Retry still cannot type into the replacement terminal, even
            // though it displays a shell prompt. retryUpdate re-reads the live terminal, the
            // guard rejects the mismatch, the note names the shell-prompt requirement, and
            // counters stay at one approval Enter and zero restart submits after it settles.
            assertTrue(vm.retryUpdate("p1"))
            drainWithTime { vm.updateRunFor("p1")?.note == "Retry needs the pane at its shell prompt. Open Terminal to check it." }
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
            assertEquals(UpdatePhase.FAILED, vm.updateRunFor("p1")?.phase)
            assertEquals("Retry needs the pane at its shell prompt. Open Terminal to check it.", vm.updateRunFor("p1")?.note)
            assertEquals(listOf("enter"), sent)
            assertEquals(0, submits)
        }

    private fun idleWith(footer: String) = (1..12).joinToString("\n") { "earlier output $it" } + "\n\n" + footer

    private fun noticeShows(agent: String, footer: String, restartToApply: Boolean) =
        withFixture(agent, idleWith(footer), Status.IDLE) {
            val n = checkNotNull(vm.updateNoticeFor("p1", vm.paneText, Status.IDLE)) { "no notice for $agent: ${vm.paneText.lines().takeLast(3)}" }
            assertEquals(agent, n.harness)
            assertEquals(restartToApply, n.restartToApply)
            // Not now sets this notice aside; working hides it too.
            assertNull(vm.updateNoticeFor("p1", vm.paneText, Status.WORKING))
            vm.dismissUpdateNotice("p1", n)
            assertNull(vm.updateNoticeFor("p1", vm.paneText, Status.IDLE))
        }

    @Test fun claudeNoticeIsAChatCard() = noticeShows("claude", "  ? for shortcuts                    Update installed · restart to apply", true)
    @Test fun grokNoticeIsAChatCard() = noticeShows("grok", "Update available: v1.0.101. Restart to apply.", true)
    @Test fun ompNoticeIsAChatCard() = noticeShows("omp", "New version 19.4.0 is available. Run: omp update", false)
    @Test fun piNoticeIsAChatCard() = noticeShows("pi", "New version 1.8.0 is available. Run `pi update`", false)
    @Test fun hermesNoticeIsAChatCard() = noticeShows("hermes", "⚠ update available", false)

    @Test fun approvalUpdatesFollowsToCompletionAndRestartsOnItsOwnSession() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                val card = approve(f, codex("updating"))
                drainWithTime { vm.updateRunFor("p1") != null }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)
                assertEquals("0.173.0", vm.updateRunFor("p1")?.to)

                // Nothing is typed while the update runs.
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(listOf("enter"), sent)

                afterAgentStart = {
                    frame = codex("back")
                    status(Status.IDLE)
                }
                frame = codex("success")
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals("one resume launch, of this pane's own session",
                    listOf("enter", "agent-start:codex --kind codex --pane p1 --timeout 90000 -- resume $sessionId"), sent)

                // The old card is spent: a second tap sends nothing and starts no second update.
                vm.answerChoice("p1", card, card.choices.first(), target = vm.cardTarget("p1"))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(2, sent.size)
                vm.dismissUpdate("p1")
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun failureShowsTheErrorLinesAndRetryRestartsOnlyWhenTapped() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                approve(f, codex("updating"))
                drainWithTime { vm.updateRunFor("p1") != null }
                frame = codex("failed-77")
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.FAILED }
                val failed = checkNotNull(vm.updateRunFor("p1"))
                assertTrue(failed.needsYou)
                assertTrue(failed.lines.last(), failed.lines.last().endsWith("failed with status exit status: 77"))
                assertEquals("The update failed.", failed.note)

                // No restart by itself after a failure.
                repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(listOf("enter"), sent)

                afterAgentStart = { frame = offer; status(Status.NEEDS_YOU) }
                assertTrue(vm.retryUpdate("p1"))
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals(listOf("enter", "agent-start:codex --kind codex --pane p1 --timeout 90000 -- resume $sessionId"), sent)
                assertEquals(2, vm.updateRunFor("p1")?.attempt)
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * U1 V1: Vibe "Update now" end to end through the real VM flow. One guarded Enter approves;
     * the follow stays UPDATING on a non-shell screen, then exactly one guarded shell restart
     * (`vibe --continue`, `pane run` — never `agent start`) once the shell prompt appears;
     * BACK when Vibe is back idle. Re-displaying the same release card after BACK and tapping
     * Update now again is refused as a replay: no more writes, no second follow.
     * Synthetic shell screens only; no live process, update, or keys.
     */
    @Test fun vibeUpdateNowRestartsOnceWithContinueAndReachesBack() {
        val f = SuccessiveCardAnswerTest.Fixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"))
        try {
            with(f) {
                vm.updatePollMs = 10
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = chatCard(f, "Vibe")
                assertTrue(card.updateAvailable)
                val target = checkNotNull(vm.paneTextTarget)
                val shell = "user@host:~/w$"
                val updating = "Updating Vibe…"
                // The restart hook is armed BEFORE the approval tap can land, and BACK is driven
                // deterministically by the text write: the shell prompt (below) only appears after
                // the approval's own screen has been asserted still-UPDATING.
                afterSend = "Vibe is back"
                afterKeys = { keys ->
                    assertEquals("Update now is the highlighted row: Enter only", "enter", keys)
                    status(Status.DONE)
                    updating
                }
                vm.answerChoice("p1", card, card.choices.first { it.label == "Update now" }, target = target)
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(listOf("enter"), sent)
                drainWithTime { vm.updateRunFor("p1") != null }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)

                // Nothing is typed while the update runs on its non-shell screen.
                repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
                assertEquals(UpdatePhase.UPDATING, vm.updateRunFor("p1")?.phase)
                assertEquals(listOf("enter"), sent)

                // The shell prompt appears: quiet success, then exactly one guarded restart.
                frame = shell
                drainWithTime { vm.updateRunFor("p1")?.phase == UpdatePhase.BACK }
                assertEquals("one guarded shell restart, vibe --continue, then Enter",
                    listOf("enter", "text:vibe --continue", "enter"), sent)
                assertEquals("back on its session", UpdatePhase.BACK, vm.updateRunFor("p1")?.phase)

                // Replay proof: the same release card re-displayed after BACK is recognized
                // again, and tapping Update now on it is refused as a replay — sent stays at 3
                // and the finished run remains the only follow. One read is not enough: the
                // card needs confirmation (two agreeing reads), so wait deterministically for
                // it to leave READING and show updateAvailable before tapping.
                frame = res("/screens/vibe/derived-2.2.11/release.ansi")
                status(Status.NEEDS_YOU)
                var shownAgain: com.billmongan.herdrdroid.herdr.Prompt? = null
                drainWithTime {
                    readSelectedPane()
                    shownAgain = vm.questionCardFor("p1", vm.cardParse("p1", vm.paneText), "Vibe")
                    shownAgain?.updateAvailable == true && !shownAgain!!.readingQuestion
                }
                val replayCard = checkNotNull(shownAgain)
                assertTrue(replayCard.updateAvailable)
                vm.answerChoice("p1", replayCard, replayCard.choices.first { it.label == "Update now" }, target = vm.cardTarget("p1"))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals("replay of the spent card sends nothing: $sent", 3, sent.size)
                assertEquals(UpdatePhase.BACK, vm.updateRunFor("p1")?.phase)
                vm.dismissUpdate("p1")
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun skipStartsNoFollow() {
        val f = SuccessiveCardAnswerTest.Fixture("codex", offer)
        try {
            with(f) {
                vm.updatePollMs = 10
                status(Status.NEEDS_YOU)
                repeat(3) { readSelectedPane() }
                val card = chatCard(f, "Codex")
                afterKeys = { codex("back") }
                vm.answerChoice("p1", card, card.choices.single { it.label == "Skip" }, target = checkNotNull(vm.paneTextTarget))
                drainWithTime { !vm.answerInFlight("p1") }
                assertEquals(1, sent.size)
                assertFalse(sent.single().contains("agent-start"))
                assertNull(vm.updateRunFor("p1"))
            }
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    // ---- synthetic VM policy & guard matrix (distinct from captured offers above) ----

    @Test fun unsupportedHarnessesShowNoNoticeAndRejectSyntheticApprove() {
        val spoofed = com.billmongan.herdrdroid.herdr.AgentUpdates.Notice(
            harness = "claude",
            row = "Update installed · restart to apply",
            to = null,
            restartToApply = true,
            shellCommand = "claude update",
        )
        for (harness in listOf("agy", "copilot", "kiro", "muse", "opencode")) {
            withFixture(harness, idleWith("Update installed · restart to apply"), Status.IDLE) {
                assertNull("$harness must not show an update notice", vm.updateNoticeFor("p1", vm.paneText, Status.IDLE))
                var outcome: AppViewModel.LoginResult? = null
                vm.approveUpdateNotice("p1", spoofed) { outcome = it }
                drainWithTime { outcome != null }
                assertEquals("$harness must refuse spoofed restart notice", AppViewModel.LoginResult.NOT_SENT, outcome)
                assertTrue("$harness must send nothing: $sent", sent.isEmpty())
                assertNull(vm.updateRunFor("p1"))
            }
        }
    }

    /**
     * U1 K3: a spoofed restart notice never surfaces or approves for Kiro across the pane's
     * whole state progression. Each stage (WORKING -> IDLE -> replaced terminal) is first
     * observed through the fake and a real read, then checked: notice null, approve NOT_SENT,
     * no active run, and zero writes. Synthetic footer only; no live command.
     */
    @Test fun kiroSpoofedRestartNoticeNeverOffersOrApprovesAcrossStates() {
        val spoofed = com.billmongan.herdrdroid.herdr.AgentUpdates.Notice(
            harness = "claude",
            row = "Update installed · restart to apply",
            to = null,
            restartToApply = true,
            shellCommand = "claude update",
        )
        withFixture("kiro", idleWith("Update installed · restart to apply"), Status.WORKING) {
            fun refuse(stage: String, status: Status) {
                assertNull("$stage: Kiro must never show an update notice", vm.updateNoticeFor("p1", vm.paneText, status))
                var outcome: AppViewModel.LoginResult? = null
                vm.approveUpdateNotice("p1", spoofed) { outcome = it }
                drainWithTime { outcome != null }
                assertEquals("$stage: spoofed approve must refuse", AppViewModel.LoginResult.NOT_SENT, outcome)
                assertNull("$stage: no update run may start", vm.updateRunFor("p1"))
                assertTrue("$stage: no writes may go out: $sent", sent.isEmpty())
            }

            // WORKING: observed through a real read first, then refused.
            status(Status.WORKING)
            readSelectedPane()
            refuse("working", Status.WORKING)

            // IDLE: the footer is readable now, and still refused for Kiro.
            status(Status.IDLE)
            readSelectedPane()
            refuse("idle", Status.IDLE)

            // Replaced terminal: the occupant changed under the same footer. Observed by a
            // fresh read, then refused again with the new terminal bound.
            terminal = "replacement"
            status(Status.IDLE)
            readSelectedPane()
            refuse("replaced terminal", Status.IDLE)
        }
    }

    @Test fun terminalOnlyNoticesNeverSendQuitThroughApproveUpdateNotice() {
        val cases = listOf(
            "omp" to "New version 19.4.0 is available. Run: omp update",
            "pi" to "New version 1.8.0 is available. Run `pi update`",
            "hermes" to "⚠ update available",
        )
        for ((harness, footer) in cases) {
            withFixture(harness, idleWith(footer), Status.IDLE) {
                val notice = checkNotNull(vm.updateNoticeFor("p1", vm.paneText, Status.IDLE)) { harness }
                assertFalse(harness, notice.restartToApply)
                var outcome: AppViewModel.LoginResult? = null
                vm.approveUpdateNotice("p1", notice) { outcome = it }
                drainWithTime { outcome != null }
                assertEquals("$harness terminal-only notice must not send quit", AppViewModel.LoginResult.NOT_SENT, outcome)
                assertTrue("$harness must send nothing: $sent", sent.isEmpty())
                assertNull(vm.updateRunFor("p1"))
            }
        }
    }

    @Test fun restartNoticeRefusesWhenActiveComposerDraftWorkingOrMissingTarget() {
        val footer = "  ? for shortcuts                    Update installed · restart to apply"
        // Synthetic active draft in Claude's composer: submitUpdateQuit must refuse without sending.
        withFixture("claude", idleWith("❯ fix the build\n$footer"), Status.IDLE) {
            val notice = checkNotNull(vm.updateNoticeFor("p1", vm.paneText, Status.IDLE))
            var outcome: AppViewModel.LoginResult? = null
            vm.approveUpdateNotice("p1", notice) { outcome = it }
            drainWithTime { outcome != null }
            assertEquals(AppViewModel.LoginResult.NOT_SENT, outcome)
            assertTrue("active draft must block quit command: $sent", sent.isEmpty())
            assertNull(vm.updateRunFor("p1"))
        }
        // Working pane and missing target pane must both refuse without sending.
        withFixture("claude", idleWith(footer), Status.IDLE) {
            val notice = checkNotNull(vm.updateNoticeFor("p1", vm.paneText, Status.IDLE))
            status(Status.WORKING)
            var workingOutcome: AppViewModel.LoginResult? = null
            vm.approveUpdateNotice("p1", notice) { workingOutcome = it }
            drainWithTime { workingOutcome != null }
            assertEquals(AppViewModel.LoginResult.NOT_SENT, workingOutcome)
            assertTrue("working pane must block quit command: $sent", sent.isEmpty())

            var missingOutcome: AppViewModel.LoginResult? = null
            vm.approveUpdateNotice("missing-pane", notice) { missingOutcome = it }
            drainWithTime { missingOutcome != null }
            assertEquals(AppViewModel.LoginResult.NOT_SENT, missingOutcome)
            assertTrue("missing pane target must send nothing: $sent", sent.isEmpty())
            assertNull(vm.updateRunFor("p1"))
        }
    }

    /**
     * U1 Vibe V2: choosing "Continue with current version" on the raw Vibe release ANSI modal
     * sends only the guarded horizontal move + Enter ("right enter") and starts no update follow
     * or restart launch.
     */
    @Test fun vibeContinueWithCurrentVersionStartsNoFollowOrRestart() =
        withFixture("vibe", res("/screens/vibe/derived-2.2.11/release.ansi"), Status.NEEDS_YOU) {
            vm.updatePollMs = 10
            val card = chatCard(this, "Vibe")
            val continueChoice = card.choices.single { it.label == "Continue with current version" }
            afterKeys = { keys ->
                assertEquals("right enter", keys)
                status(Status.IDLE)
                "❯ "
            }
            vm.answerChoice("p1", card, continueChoice, target = checkNotNull(vm.paneTextTarget))
            drainWithTime { !vm.answerInFlight("p1") }
            repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
            assertEquals(listOf("right enter"), sent)
            assertEquals(0, submits)
            assertFalse(sent.any { it.contains("vibe --continue") || it.contains("agent-start") })
            assertNull(vm.updateRunFor("p1"))
        }
}
