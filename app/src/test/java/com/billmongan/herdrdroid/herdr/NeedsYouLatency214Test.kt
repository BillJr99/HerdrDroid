package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.1.4 (the user, 2026-11-21: "there's a little bit of a delay in lighting up the waiting for you
 * yellow icon in the agents left menu"). While the app is in front, a herdr wait on the open server
 * ends on any state change or on a Claude or OpenCode dialog on screen, and the list (with its
 * screen promotion) is read at once; the polls stay as the safety net, tighter with the drawer out.
 */
class NeedsYouLatency214Test {
    private val claudeQuestion = res("/screens/claude/captured-2.1.329/single-question.txt")
    private val openCodePermission = res("/screens/opencode/live-2026-11-21/permission-shell-2.3.2.txt")

    // ---- cadence and backoff --------------------------------------------------------------------

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun cancelledWakeIsNotAPollTimeout() = runBlocking {
        val fake = Fake()
        val commands = object : Herdr.Commands by fake {
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
                throw kotlinx.coroutines.CancellationException("wake cancelled")
        }
        Herdr(fake.ssh, "/fixture/herdr", Backend.TUI, null, commands).waitForWake(listOf(pane("c1", "claude")), 25_000)
        Unit
    }

    @Test fun theListPollTightensOnlyWhileTheDrawerIsOut() {
        assertEquals(2_000L, NeedsYouCadence.listGapMs(drawerOpen = true))
        assertEquals(4_000L, NeedsYouCadence.listGapMs(drawerOpen = false))
    }

    @Test fun theOtherServersAreReadFasterOnlyWithTheDrawerOutInFront() {
        assertEquals(3_000L, NeedsYouCadence.fleetGapMs(watching = true, drawerOpen = true, foreground = true))
        assertEquals(3_000L, NeedsYouCadence.fleetGapMs(watching = false, drawerOpen = true, foreground = true))
        // Behind, the drawer left out changes nothing: as before 2.1.4.
        assertEquals(5_000L, NeedsYouCadence.fleetGapMs(watching = true, drawerOpen = true, foreground = false))
        assertEquals(10_000L, NeedsYouCadence.fleetGapMs(watching = false, drawerOpen = false, foreground = true))
    }

    @Test fun aWakeIsSpacedATimeoutRearmsAndAFailureBacksOff() {
        val wait = NeedsYouCadence.PUSH_WAIT_MS
        assertEquals(1_700L, NeedsYouCadence.pauseAfter(woke = true, elapsedMs = 300, waitMs = wait))
        assertEquals(0L, NeedsYouCadence.pauseAfter(woke = true, elapsedMs = 9_000, waitMs = wait))
        assertEquals(0L, NeedsYouCadence.pauseAfter(woke = false, elapsedMs = wait, waitMs = wait))
        assertEquals(10_000L, NeedsYouCadence.pauseAfter(woke = false, elapsedMs = 50, waitMs = wait))
    }

    /** 2.2.33. SIMULATION: the pane stream sees an agent ask while any list read, applied or not, is on its way. */
    @Test fun aListReadThatBeganBeforeATurnDoesNotTakeItBack() = runBlocking {
        val f = Fake()
        f.status["x1"] = "working"
        f.status["x2"] = "working"
        f.duringList = { f.client.turned("x1", Status.NEEDS_YOU) }
        f.client.panes()
        assertEquals(mapOf("x1" to Status.NEEDS_YOU, "x2" to Status.WORKING), f.client.herdrStates)
        f.duringList = {}
        f.client.panes()
        assertEquals("a list read that began after it is newer", Status.WORKING, f.client.herdrStates["x1"])
    }

    // ---- the wait itself --------------------------------------------------------------------------

    @Test fun waitsUseHerdrsOwnStatusSoAPromotedOrBusyPaneDoesNotWakeAtOnce() = runBlocking {
        val f = Fake()
        f.status["c1"] = "working"
        f.status["x1"] = "idle"
        f.screen["c1"] = claudeQuestion
        val shown = f.client.panes()
        val claude = shown.single { it.id == "c1" }
        assertEquals(Status.NEEDS_YOU, claude.status)
        assertEquals(Status.WORKING, f.client.herdrStates["c1"])
        // Before 2.1.4 the wait asked for "working" on a pane herdr already called working.
        assertFalse("working" in waitUntilStates(claude, f.client.herdrStates["c1"]))
        assertTrue("working" in waitUntilStates(claude))
        // A pane shown working for its background shell waits on herdr's "idle" being left.
        val busy = shown.single { it.id == "x1" }.copy(status = Status.WORKING, backgroundBusy = true)
        assertFalse("idle" in waitUntilStates(busy, f.client.herdrStates["x1"]))
        val script = checkNotNull(f.client.waitScript(listOf(claude, busy), 25_000))
        assertTrue(script, "'c1' --until idle --until blocked --until done --timeout 25000" in script)
        assertTrue(script, "'x1' --until working --until blocked --until done --timeout 25000" in script)
    }

    @Test fun claudeOpenCodeAndCodexScreensAreWatchedAndTheWaitsAreStoppedWithTheirChildren() = runBlocking {
        val f = Fake()
        f.status["c1"] = "working"; f.status["o1"] = "done"; f.status["x1"] = "idle"
        f.agent["o1"] = "opencode"
        val shown = f.client.panes()
        val screens = screenWatchPanes(shown, f.client.herdrStates)
        assertEquals(listOf("c1", "o1", "x1"), screens.map { it.id }.sorted())
        val script = checkNotNull(f.client.waitScript(shown, 25_000, screens))
        assertEquals(3, Regex("agent wait").findAll(script).count())
        assertEquals(1, Regex("while :; do").findAll(script).count())
        assertEquals(1, Regex("sleep 2;").findAll(script).count())
        for (id in listOf("c1", "o1", "x1")) assertTrue(script, "'pane' 'read' '$id' '--source' 'visible'" in script)
        // The old waits are available only on servers without a compatible matcher.
        assertEquals(3, Regex("'wait-output'").findAll(script).count())
        assertTrue(script, "'--source' 'visible' '--timeout' '25000' 'c1'" in script)
        assertTrue(script, "'--source' 'visible' '--timeout' '25000' 'o1'" in script)
        assertTrue(script, "'--source' 'visible' '--timeout' '25000' 'x1'" in script)
        // A failed screen wait sleeps out the round; the herdr processes go when the round ends.
        assertTrue(script, "|| sleep 30" in script)
        assertTrue(script, "pkill -P" in script)
        // Nothing outlives the phone: the watchdog reads the command's stdin and stops every child.
        assertTrue(script, "exec 3<&0" in script)
        assertTrue(script, "cat <&3" in script)
    }

    @Test fun aPaneAlreadyShownAsNeedingYouOrHerdrBlockedIsNotWatched() = runBlocking {
        val f = Fake()
        f.status["c1"] = "blocked"; f.status["c2"] = "idle"
        f.agent["c2"] = "claude"
        f.screen["c2"] = claudeQuestion
        val shown = f.client.panes()
        assertTrue(screenWatchPanes(shown, f.client.herdrStates).isEmpty())
    }

    @Test fun theScreenFootersMatchTheCapturedDialogsAndNotAComposer() {
        val claude = WakePattern("claude")
        val openCode = WakePattern("opencode")
        assertTrue(claude.containsMatchIn(claudeQuestion))
        assertTrue(openCode.containsMatchIn(openCodePermission))
        assertFalse(claude.containsMatchIn("❯ \n  ? for shortcuts"))
        assertFalse(openCode.containsMatchIn("┃  Build  claude-opus  \n  ~/dir  12K (6%)  ctrl+p commands"))
        val codex = WakePattern("codex")
        assertTrue(codex.containsMatchIn("Press enter to confirm or esc to cancel"))
        assertFalse(codex.containsMatchIn("› Type your next request"))
    }

    @Test fun codexQueuedQuestionsWakeWaitingWithoutChangingTheSendRoute() {
        val wake = WakePattern("codex")
        val heading = "• Queued follow-up inputs"
        val queued = "$heading\n  ? 2 questions\n    shift+← to answer"
        val open = """
            |$heading
            |
            |  1 of 2
            |  Should I publish after checking
            |  the previous signature?
            |
            |  › 1. Verify and publish
            |    2. Hold
            |    3. Other
            |
            |  enter submit   ^] skip   shift+→ main prompt   shift+← next question
        """.trimMargin()
        for (text in listOf(queued, queued.replace("2 questions", "1 question · 8s"), open)) {
            assertTrue(wake.containsMatchIn(text))
            for (state in listOf(Status.WORKING, Status.IDLE, Status.DONE)) {
                val source = pane("c1", "codex").copy(status = state)
                val shown = markScreenNeedsYou(listOf(source), mapOf("c1" to text)).single()
                assertEquals(Status.NEEDS_YOU, shown.status)
                assertEquals(state, shown.sendStatus)
            }
        }
        assertFalse(wake.containsMatchIn("$heading\n  Continue the build"))
        assertNull(codexNeedsYouReason("    shift+← to answer"))
        val clipped = open.replace("    2. Hold", "unreadable continuation")
        val review = checkNotNull(CodexQueuedQuestion.detect(clipped))
        assertTrue(review.codexQuestion && review.terminalReview && review.choices.isEmpty())
        assertNull(CodexQueuedQuestion.revealRegion(clipped))
        assertNull(CodexQueuedQuestion.detect(clipped + "\n› Ask Codex to do anything"))
        val card = checkNotNull(detectPrompt(open, false, "codex"))
        assertEquals("1 of 2", card.codexQueuePosition)
        assertEquals("Should I publish after checking the previous signature?", card.question)
        assertEquals("Verify and publish", card.choices.first().label)
    }

    // ---- a change reads the list at once, with its promotion -------------------------------------

    @Test fun aStateChangeReadsTheListAtOnceAndPromotesTheClaudeQuestion() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.screen["c1"] = "❯ \n"
        val before = f.client.panes()
        assertEquals(Status.WORKING, before.single { it.id == "c1" }.status)
        // The question appears; herdr calls the pane idle.
        f.screen["c1"] = claudeQuestion
        f.status["c1"] = "idle"
        f.waitOut = "@@chg c1\n"
        f.commands.clear()
        val push = StatusPush { clock.t }
        var refreshed = 0
        var shown: List<Pane> = before
        val r = push.round(f.client, before, NeedsYouCadence.PUSH_WAIT_MS) { refreshed++; f.client.panes().also { shown = it } }
        assertEquals(Herdr.Wake("c1", screen = false), r.wake)
        assertEquals(1, refreshed)
        assertEquals(Status.NEEDS_YOU, shown.single { it.id == "c1" }.status)
        // The wait, then the list and the promotion's screen read, nothing else.
        assertEquals(listOf("wait", "list", "tails"), f.commands.map { f.kind(it) })
    }

    @Test fun aScreenWakeLightsAClaudeQuestionHerdrStillCallsWorking() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.screen["c1"] = "❯ \n"
        val before = f.client.panes()
        f.screen["c1"] = claudeQuestion
        f.waitOut = "@@scr c1\n"
        val push = StatusPush { clock.t }
        var shown: List<Pane> = before
        val r = push.round(f.client, before, NeedsYouCadence.PUSH_WAIT_MS) { f.client.panes().also { shown = it } }
        assertEquals(Herdr.Wake("c1", screen = true), r.wake)
        assertEquals(Status.NEEDS_YOU, shown.single { it.id == "c1" }.status)
        // Already shown as needing you, so its screen isn't watched again.
        assertTrue(push.screens(f.client, shown).isEmpty())
    }

    @Test fun aScreenWakeThatShowsNothingQuietsThatScreenUntilHerdrChangesOrAMinutePasses() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.screen["c1"] = "Enter to select something in old output\n❯ \n"
        val before = f.client.panes()
        f.waitOut = "@@scr c1\n"
        val push = StatusPush { clock.t }
        var shown = before
        push.round(f.client, before, NeedsYouCadence.PUSH_WAIT_MS) { f.client.panes().also { shown = it } }
        assertEquals(Status.WORKING, shown.single { it.id == "c1" }.status)
        assertTrue(push.screens(f.client, shown).isEmpty())
        clock.t += NeedsYouCadence.SCREEN_QUIET_MS
        assertEquals(listOf("c1"), push.screens(f.client, shown).map { it.id })
        // Quieted again, then herdr's state for it changes: watched again at once.
        push.round(f.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { f.client.panes().also { shown = it } }
        assertTrue(push.screens(f.client, shown).isEmpty())
        f.status["c1"] = "idle"
        shown = f.client.panes()
        assertEquals(listOf("c1"), push.screens(f.client, shown).map { it.id })
    }

    @Test fun aQuietScreenDoesNotFollowThePaneIdToAnotherServerOrOccupant() = runBlocking {
        val first = Fake()
        first.status["c1"] = "working"
        first.waitOut = "@@scr c1\n"
        val shown = first.client.panes()
        var t = 1_000L
        val push = StatusPush { t }
        push.round(first.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { shown }
        assertTrue(push.screens(first.client, shown).isEmpty())

        val replacement = shown.map { it.copy(terminalId = "replacement") }
        assertEquals(listOf("c1"), push.screens(first.client, replacement).map { it.id })

        // The pane's screen is quiet, but its watch gap has passed, so the next round waits on it again.
        t += NeedsYouCadence.EMPTY_WAKE_MAX_GAP_MS
        push.round(first.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { shown }
        assertTrue(push.screens(first.client, shown).isEmpty())
        val other = Fake()
        other.status["c1"] = "working"
        assertEquals(listOf("c1"), push.screens(other.client, other.client.panes()).map { it.id })
    }

    @Test fun aScreenWakeCannotQuietAClosedPaneId() = runBlocking {
        val f = Fake()
        f.status["c1"] = "working"
        f.waitOut = "@@scr c1\n"
        val shown = f.client.panes()
        val push = StatusPush { 1000L }
        push.round(f.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { emptyList() }
        assertEquals(listOf("c1"), push.screens(f.client, shown).map { it.id })
    }

    @Test fun herdrCoreAndNoAgentsRunNoWait() = runBlocking {
        val core = Fake(core = true)
        assertNull(core.client.waitForWake(listOf(pane("c1", "claude")), 25_000))
        val tui = Fake()
        assertNull(tui.client.waitForWake(listOf(pane("s1", null)), 25_000))
        assertTrue(core.commands.isEmpty() && tui.commands.isEmpty())
    }

    // ---- the command budget -------------------------------------------------------------------------

    /** The loop the app runs while in front, on a fake clock, for [spanMs]: the waits and list reads it made. */
    private suspend fun loop(f: Fake, clock: Clock, spanMs: Long): Pair<Int, Int> {
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        f.commands.clear()
        val end = clock.t + spanMs
        var waits = 0
        var refreshes = 0
        while (clock.t < end) {
            waits++
            val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) { refreshes++; clock.t += 150; f.client.panes().also { list = it } }
            clock.t += NeedsYouCadence.pauseAfter(r.wake != null, r.elapsedMs, NeedsYouCadence.PUSH_WAIT_MS)
        }
        return waits to refreshes
    }

    @Test fun aHerdrThatWakesConstantlyCostsAtMostOneReadEveryTwoSeconds() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"; f.status["x1"] = "idle"
        f.waitOut = "@@chg x1\n"
        f.waitCostMs = 50
        val (waits, refreshes) = loop(f, clock, 60_000)
        assertTrue("$waits waits", waits <= 31)
        assertTrue("$refreshes refreshes", refreshes <= 30)
        // Each refresh is the list and at most one screen read per askable pane: no more than 2 bulk commands.
        val bulk = f.commands.count { f.kind(it) != "wait" }
        assertTrue("$bulk reads", bulk <= 2 * refreshes)
    }

    @Test fun aQuietServerCostsOneWaitPer25SecondsAndNoReads() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.waitOut = ""
        f.waitCostMs = NeedsYouCadence.PUSH_WAIT_MS
        val (waits, refreshes) = loop(f, clock, 60_000)
        assertEquals(3, waits)
        assertEquals(0, refreshes)
        assertTrue(f.commands.all { f.kind(it) == "wait" })
    }

    @Test fun aWaitThatFailsAtOnceIsTriedAgainOnlyEveryTenSeconds() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.waitOut = ""
        f.waitExit = 2
        f.waitCostMs = 20
        val (waits, refreshes) = loop(f, clock, 60_000)
        assertTrue("$waits waits", waits <= 6)
        assertEquals(0, refreshes)
    }

    // ---- empty wakes back off (2.3.6, point 12) --------------------------------------------------

    /** How many times a wait command started [token] (a bare word such as "wait-output"). */
    private fun starts(f: Fake, token: String): Int =
        f.commands.sumOf { c -> Regex.escape(token).toRegex().findAll(c).count() }

    @Test fun aWakeDoesNotLeaveTheOtherPanesUnwatched() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["open"] = "working"; f.status["off"] = "working"
        f.waitOut = "@@chg open\n"
        f.waitCostMs = 50
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) { f.client.panes().also { list = it } }
        // The off screen pane changes while the next round's waits run; it must be read at once.
        f.status["off"] = "blocked"
        f.commands.clear()
        push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) { f.client.panes().also { list = it } }
        val wait = f.commands.lastOrNull { f.kind(it) == "wait" }
        assertTrue("the next round watches every pane, saw: $wait", wait != null && "open" in wait && "off" in wait)
        assertEquals(Status.NEEDS_YOU, list.single { it.id == "off" }.status)
    }

    @Test fun emptyWakesBackoffToFourSecondsAndAChangeIsBackToTwo() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.waitOut = "@@chg c1\n"
        f.waitCostMs = 50
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        val delays = mutableListOf<Long>()
        repeat(4) {
            val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
                clock.t += 150; f.client.panes().also { list = it }
            }
            delays += r.delayMs
            clock.t += r.delayMs
        }
        // first empty wake 2 s, then 4 s, never more (elapsed is 200 ms: 50 wait + 150 refresh)
        assertEquals(listOf(1_800L, 3_800L, 3_800L, 3_800L), delays)
        // any real change is back to 2 s at once, and is seen
        f.status["c1"] = "idle"
        val changed = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
            clock.t += 150; f.client.panes().also { list = it }
        }
        assertEquals(1_800L, changed.delayMs)
        assertEquals(Status.IDLE, list.single { it.id == "c1" }.status)
    }

    /** A state that flaps says nothing about the dialog herdr does not report: the screen stays watched. */
    @Test fun emptyStateWakesDoNotStopTheScreenWatch() = runBlocking {
        val f = Fake()
        f.status["c1"] = "working"
        f.waitOut = "@@chg c1\n"
        val shown = f.client.panes()
        var t = 1_000L
        val push = StatusPush { t }
        repeat(4) { push.round(f.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { shown }; t += 4_000 }
        assertEquals(listOf("c1"), push.screens(f.client, shown).map { it.id })
    }

    /** Found on the screen while herdr still says working: that is news, so the pause is the short one again. */
    @Test fun aQuestionFoundOnTheScreenEndsTheBackOff() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"; f.status["c2"] = "working"
        f.waitOut = "@@chg c2\n"
        val push = StatusPush { clock.t }
        val shown = f.client.panes()
        repeat(3) { push.round(f.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { shown } }
        val asked = shown.map { if (it.id == "c1") it.copy(status = Status.NEEDS_YOU, screenNeedsYouFrom = Status.WORKING) else it }
        f.waitOut = "@@scr c1\n"
        assertEquals(NeedsYouCadence.EMPTY_WAKE_GAP_MS, push.round(f.client, shown, NeedsYouCadence.PUSH_WAIT_MS) { asked }.delayMs)
    }

    @Test fun eightPanesWithOneFlappingStartFewerWaitsThanTwoSecondRounds() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        repeat(8) { n -> f.status["p$n"] = "working" }
        f.flapping += "p0"
        f.waitOut = "@@chg p0\n"
        f.waitCostMs = 50
        f.blockMs = NeedsYouCadence.PUSH_WAIT_MS
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        f.commands.clear()
        val end = clock.t + 30_000
        while (clock.t < end) {
            val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
                clock.t += 150; f.client.panes().also { list = it }
            }
            clock.t += r.delayMs
        }
        val after = starts(f, "agent wait")
        // Before this change every round was 2 s: 15 rounds x 8 panes = 120 starts in 30 s.
        assertTrue("agent waits in 30 s: $after (before: 120)", after in 1 until 120)
        assertTrue("agent waits in 30 s: $after", after <= 80)
    }

    @Test fun aRealQuestionAfterTenEmptyWakesIsWaitedWithinFourSeconds() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["c1"] = "working"
        f.waitOut = "@@chg c1\n"
        f.waitCostMs = 50
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        var last = 0L
        repeat(10) {
            val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
                clock.t += 150; f.client.panes().also { list = it }
            }
            last = r.delayMs
            clock.t += r.delayMs
        }
        assertTrue("settled pause: $last", last <= NeedsYouCadence.EMPTY_WAKE_MAX_GAP_MS)
        f.status["c1"] = "idle"
        val real = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
            clock.t += 150; f.client.panes().also { list = it }
        }
        assertTrue("a real change waits 2 s, not 4 s: ${real.delayMs}", real.delayMs < NeedsYouCadence.EMPTY_WAKE_MAX_GAP_MS)
        assertEquals(Status.IDLE, list.single { it.id == "c1" }.status)
    }

    @Test fun oneNoisyPaneDoesNotSlowAChangeOnAnother() = runBlocking {
        val clock = Clock()
        val f = Fake(clock)
        f.status["a"] = "working"; f.status["b"] = "working"
        f.flapping += "a"; f.waitOut = "@@chg a"; f.waitCostMs = 50
        val push = StatusPush { clock.t }
        var list = f.client.panes()
        repeat(2) {
            val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
                clock.t += 150; f.client.panes().also { list = it }
            }
            clock.t += r.delayMs
        }
        f.status["b"] = "idle"; f.flapping.clear(); f.flapping += "b"; f.waitOut = "@@chg b"
        val r = push.round(f.client, list, NeedsYouCadence.PUSH_WAIT_MS) {
            clock.t += 150; f.client.panes().also { list = it }
        }
        assertTrue("another pane's change must be back to 2 s, was ${r.delayMs}",
            r.delayMs < NeedsYouCadence.EMPTY_WAKE_MAX_GAP_MS)
    }

    /** The background loop takes its pause from the round too, or a working pane keeps waking it. */
    @Test fun theRoundDelayIsThePauseWhenThereIsOne() {
        assertEquals(3_800L, NeedsYouCadence.pauseFromRound(StatusPush.Round(null, 200, 3_800), 10_000))
        assertEquals(10_000L, NeedsYouCadence.pauseFromRound(null, 10_000))
    }

    // ---- the fake ---------------------------------------------------------------------------------

    class Clock { var t = 1_000_000L }

    private class Fake(private val clock: Clock = Clock(), core: Boolean = false) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 1, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", if (core) Backend.CORE else Backend.TUI, if (core) "/fixture/hc" else null, this)
        override var connection: Any? = Any()
        val status = linkedMapOf<String, String>()
        val agent = mutableMapOf<String, String>()
        val screen = mutableMapOf<String, String>()
        var waitOut = ""
        var waitExit = 0
        var waitCostMs = 0L
        /** A pane whose wait returns at once (a working pane); the others run their full time. */
        val flapping = mutableSetOf<String>()
        var blockMs = NeedsYouCadence.PUSH_WAIT_MS
        val commands = mutableListOf<String>()
        /** What happens on the phone while a list read is on its way back. */
        var duringList = {}

        fun kind(command: String) = when {
            "agent wait" in command -> "wait"
            "'pane' 'list'" in command -> "list"
            "@@herdrdroid@@" in command -> "tails"
            else -> "other"
        }

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        private fun agentOf(id: String) = agent[id] ?: if (id.startsWith("c")) "claude" else "codex"

        private fun answer(command: String): ExecResult {
            commands += command
            return when (kind(command)) {
                "wait" -> {
                    val flap = flapping.firstOrNull { it in command }
                    when {
                        flapping.isNotEmpty() && flap != null -> { clock.t += waitCostMs; ExecResult(if (waitOut.isEmpty() && waitExit == 0) 1 else waitExit, waitOut, "") }
                        flapping.isNotEmpty() -> { clock.t += blockMs; ExecResult(1, "", "") }
                        else -> { clock.t += waitCostMs; ExecResult(if (waitOut.isEmpty() && waitExit == 0) 1 else waitExit, waitOut, "") }
                    }
                }
                "list" -> ExecResult(0.also { duringList() }, """{"result":{"panes":[${status.entries.joinToString(",") { (id, st) ->
                    """{"pane_id":"$id","workspace_id":"w1","tab_id":"t-$id","agent":"${agentOf(id)}","agent_status":"$st","cwd":"/fixture","terminal_id":"term-$id","scroll":{"offset_from_bottom":0}}"""
                }}]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[]}}""", "")
                "tails" -> ExecResult(0, Regex("""@@herdrdroid@@([^']+)""").findAll(command).joinToString("\n") { m ->
                    "@@herdrdroid@@${m.groupValues[1]}\n" + (screen[m.groupValues[1]] ?: "❯ \n")
                }, "")
                else -> ExecResult(1, "", "not in the fake: $command")
            }
        }
    }

    private fun pane(id: String, agent: String?) = Pane(id, "t", "w", agent, Status.WORKING, "", "/fixture")

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
}
