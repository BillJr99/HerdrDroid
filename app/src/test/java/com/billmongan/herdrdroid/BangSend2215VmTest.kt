package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangSim
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.questions.runTypedBangCommand
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15: Approve on a "!" command card types "! <command>" with Enter into that agent's pane only, through the
 * guarded write, and only when a fresh read shows the agent idle with its input box empty and no question open; a
 * draft or a busy agent keeps the card and says why; Dismiss and copy-only cards type nothing.
 */
@RunWith(RobolectricTestRunner::class)
class BangSend2215VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(60)
    private val example = "Please run this yourself:\n\n```\n! python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart\n```"
    private fun claudeScreen(box: String = "") =
        (1..10).joinToString("\n") { "earlier output $it" } + "\n\n$rule\n❯ $box\n$rule\n  ? for shortcuts"

    private fun fixture(agent: String, screen: String, block: Fixture.() -> Unit) {
        val f = Fixture(agent, screen)
        try { f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun approveTypesTheExactCommandWithEnterIntoOnlyThatPane() = fixture("claude", claudeScreen()) {
        val card = card(example)
        assertTrue(card.runnable)
        assertEquals(listOf(card), vm.bangCardsShown())
        assertEquals(AppViewModel.LoginResult.SENT, run(card))
        val sent = writes()
        assertEquals(1, sent.size)
        val w = sent.single()
        assertTrue(w, w.contains("'pane' 'run' 'p1' 'python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart'"))
        // The occupant and the exact idle screen are checked on the computer before the "!" is typed, and the
        // occupant and the shell-mode screen before the command.
        val b = bangs().single()
        assertTrue(b, b.indexOf("&& echo") < b.indexOf("'pane' 'send-text' 'p1' '!'"))
        assertTrue(b, b.contains(" bottom screenidle"))
        assertTrue(w.indexOf("&& echo") < w.indexOf("'pane' 'run'"))
        assertTrue(w, w.contains(" bottom"))
        // Sent: the card goes and is never offered again for the same turn.
        assertTrue(vm.bangCards.cards.isEmpty())
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 2)
        assertTrue(vm.bangCards.cards.isEmpty())
        // A second tap on the old card types nothing more.
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertEquals(1, writes().size)
    }

    @Test fun approveSendsExactTextOnceAndNeverIntoAnotherPane() = fixture("claude", claudeScreen()) {
        val command = "docker run --rm -it alpine echo hi"
        val card = card("Run this yourself:\n\n```\n! $command\n```")
        assertEquals(AppViewModel.LoginResult.SENT, run(card))
        val sent = writes()
        assertEquals(1, sent.size)
        assertTrue(sent.single(), sent.single().contains("'pane' 'run' 'p1' '$command'"))
        // A second tap on the settled card types nothing more.
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertEquals(1, writes().size)
        // A different agent in the pane never receives the command.
        val other = card("Run this yourself:\n\n```\n! echo nope\n```")
        paneAgent = "vibe"
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(other))
        assertEquals(1, writes().size)
    }

    @Test fun aDraftInTheAgentsBoxKeepsTheCardAndSaysWhy() = fixture("claude", claudeScreen("half a message")) {
        val card = card(example)
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(writes().isEmpty())
        assertEquals(listOf(card), vm.bangCards.cards)
        val note = vm.bangCards.notes[card.key].orEmpty()
        assertTrue(note, note.contains("input box has text"))
        // Cleared at the computer: the same card now goes.
        viewport = claudeScreen()
        assertEquals(AppViewModel.LoginResult.SENT, run(card))
        assertEquals(1, writes().size)
    }

    @Test fun aWorkingAgentKeepsTheCardAndSaysWhy() = fixture("claude", claudeScreen()) {
        val card = card(example)
        agentStatus = "working"
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(writes().isEmpty())
        assertTrue(vm.bangCards.notes[card.key].orEmpty().contains("working or showing a question"))
        // The Questions view lists only idle panes' cards.
        setPaneStatus(Status.WORKING)
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    @Test fun aCommandTabThatGotNoChannelDidNotRun() = fixture("pi", "idle") {
        val card = card("Run:\n```sh\npwd\n```")
        inputExit = -3
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertEquals(1, inputs.size)
        assertTrue(vm.bangCards.notes[card.key].orEmpty(), vm.bangCards.notes[card.key].orEmpty().contains("Nothing was typed"))
        assertEquals("the card stays, to try again", listOf(card), vm.bangCards.cards)
    }

    @Test fun anotherAgentInThePaneGetsNothing() = fixture("claude", claudeScreen()) {
        val card = card(example)
        paneAgent = "vibe"
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(writes().isEmpty())
    }

    @Test fun aNewSessionInThePaneNeverGetsTheOldCommand() = fixture("claude", claudeScreen()) {
        val card = card(example)
        setPane(pane.copy(sessionId = "session-2"))
        // Not listed in the Questions view, and Run in chat types nothing and retires the card.
        assertTrue(vm.bangCardsShown().isEmpty())
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(writes().isEmpty())
        assertTrue(vm.bangCards.cards.isEmpty())
    }

    @Test fun aTurnTakenWhileTheChatIsNotOnScreenDropsItsCards() = fixture("claude", claudeScreen()) {
        card(example)
        val working = pane.copy(status = Status.WORKING)
        // The chat on screen: its own read decides, a status change leaves the card.
        maintainChats(mapOf(pane.id to pane), listOf(working))
        assertEquals(1, vm.bangCards.cards.size)
        // In the Questions view (the chat's transcript still loaded): the change drops it until the chat is read again.
        vm.screen = Screen.Questions
        maintainChats(mapOf(pane.id to pane), listOf(working))
        assertTrue(vm.bangCards.cards.isEmpty())
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    @Test fun copyOnlyCardsAndDismissTypeNothing() {
        fixture("vibe", "earlier\n> ") {
            val card = card(example)
            assertFalse(card.runnable)
            assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
            assertTrue(commands.isEmpty())
        }
        fixture("claude", claudeScreen()) {
            val card = card("```\n! git status\n! git log -3\n```")
            assertNull(card.request.sendText)
            assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
            vm.bangCards.settle(card)
            assertTrue(vm.bangCards.cards.isEmpty())
            assertTrue(commands.isEmpty())
        }
    }

    @Test fun typedBangCommandRoutesThroughSubmitBangCommandAndRefusesHelperView() {
        val helperScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        fixture("claude", helperScreen) {
            assertFalse(runTyped("! ls"))
            assertTrue("helper view must not write: ${writes()}", writes().isEmpty())
            assertTrue("expected helper-view notice, got ${vm.notice}", vm.notice.orEmpty().contains("helper's view"))
        }
        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        fixture("claude", mainScreen) {
            assertTrue(runTyped("! ls"))
            assertTrue(writes().single().contains("'pane' 'run' 'p1' 'ls'"))
        }
    }

    @Test fun proposedComposerRunIsExactAndSingleUseAndLoggedWithoutTheValue() = fixture("claude", claudeScreen()) {
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        val body = "echo sampleValue && pwd"
        val c = card("Please run `$body`")
        assertTrue(writes().isEmpty())
        assertEquals(AppViewModel.LoginResult.SENT, run(c))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(c))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' '$body'"))
        assertFalse(vm.notice.orEmpty().contains("sampleValue"))
        assertFalse(log.text().contains("sampleValue"))
        assertTrue(log.text().lines().any { "p1" in it && "composer" in it })
    }

    @Test fun maskedProposalsCannotRunInEitherDestination() {
        for (agent in listOf("claude", "pi")) {
            fixture(agent, if (agent == "claude") claudeScreen() else "idle") {
                val c = card("Please run `echo https://example.invalid/;pwd`")
                assertEquals(AppViewModel.LoginResult.NOT_SENT, run(c))
                assertTrue(writes().isEmpty())
                assertTrue(inputs.isEmpty())
            }
        }
    }

    @Test fun terminalUsesOnlyPinnedInputAndNeverRepeats() = fixture("pi", "idle") {
        val script = "printf 'one'; pwd\nprintf two"
        val c = card("Run:\n```sh\n$script\n```")
        assertEquals(AppViewModel.LoginResult.SENT, run(c))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(c))
        assertTrue(writes().isEmpty())
        val (guard, data) = inputs.single()
        assertTrue(" bottom idle" in guard)
        assertFalse("printf 'one'" in guard)
        assertEquals(script, org.json.JSONObject(data).getString("command"))
        assertTrue(vm.notice.orEmpty().contains("w1:t2"))
    }

    @Test fun changedOrBusyTerminalSourceRefuses() = fixture("pi", "idle") {
        val c = card("Please run `pwd`")
        agentStatus = "working"
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(c))
        agentStatus = "idle"
        setPane(pane.copy(sessionId = "changed"))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(c))
        assertTrue(inputs.isEmpty())
    }

    /**
     * 2.2.19 (Bill: "it says the lane was busy but it wasn't, I sent in terminal view just fine"): a background read
     * holds the pane's lane for a moment. Terminal view's send waits for it; Execute used to refuse at once.
     */
    @Test fun executeWaitsBrieflyForALaneAReadHoldsLikeTerminalSend() = fixture("claude", claudeScreen()) {
        val release = checkNotNull(vm.paneDispatch.tryAcquire("bang" to pane.id))
        Thread { Thread.sleep(300); release() }.start()
        assertTrue("Execute must wait for the lane, notice=${vm.notice}", runTyped("! ls"))
        assertEquals(1, writes().size)
    }

    @Test fun executeStillRefusesWhenTheLaneStaysBusyPastTheWait() = fixture("claude", claudeScreen()) {
        vm.answerLaneWaitMs = 200
        val release = checkNotNull(vm.paneDispatch.tryAcquire("bang" to pane.id))
        try {
            assertFalse(runTyped("! ls"))
            assertTrue(writes().isEmpty())
        } finally { release() }
    }

    /**
     * 2.2.19 (Bill: "It says that the pane is busy or asking a question even though it is not when I try to
     * execute a command"; Terminal view sends fine on the same screen). Each case below is an idle Claude screen
     * where Terminal view sends and Execute used to say "working or showing a question".
     */
    @Test fun executeSendsWhenTheTapSnapshotWasStaleButTheReadIsIdle() = fixture("claude", claudeScreen()) {
        // The chat row still held "working" from the turn that just ended; herdr and the screen are idle now.
        assertTrue(runTypedWith(pane.copy(status = Status.WORKING), "! ls"))
        assertEquals(1, writes().size)
    }

    @Test fun executeSendsWhenHerdrKeepsAnIdleScreenBlocked() = fixture("claude", claudeScreen()) {
        // herdr left the pane "blocked" (needs you) after a dialog was dismissed; the screen is an empty idle box.
        agentStatus = "blocked"
        setPaneStatus(Status.NEEDS_YOU)
        assertTrue("notice=${vm.notice}", runTyped("! ls"))
        assertEquals(1, writes().size)
    }

    @Test fun executeSendsWithAnOldQuestionInTheScrollbackAboveTheIdleBox() = fixture("claude",
        "Do you want to proceed?\n❯ 1. Yes\n  2. No\n" + claudeScreen()) {
        assertTrue("notice=${vm.notice}", runTyped("! ls"))
        assertEquals(1, writes().size)
    }

    @Test fun executeStillRefusesAWorkingAgentOnTheFreshRead() = fixture("claude", claudeScreen()) {
        agentStatus = "working"
        assertFalse(runTypedWith(pane.copy(status = Status.IDLE), "! ls"))
        assertTrue(writes().isEmpty())
        assertTrue(vm.notice.orEmpty().contains("working or showing a question"))
    }

    @Test fun executeStillRefusesARealDialogOnScreen() = fixture("claude",
        "Bash command\n  rm -rf build\nDo you want to proceed?\n❯ 1. Yes\n  2. Yes, and don't ask again\n  3. No (esc)\n") {
        agentStatus = "blocked"
        setPaneStatus(Status.NEEDS_YOU)
        assertFalse(runTyped("! ls"))
        assertTrue(writes().isEmpty())
    }

    /**
     * 2.2.19 (Bill: "Run as command doesn't work"). Captured in each agent (screens/<agent>/run-as-command-2219/):
     * "! cmd" typed in one write went to OpenCode's and Antigravity's model as a message, because their shell mode
     * starts only on a "!" typed into an empty box. Execute now types "!" alone, reads the shell mode on the screen,
     * then types the command with Enter, and says it ran only once the screen shows it.
     */
    @Test fun executeTypesBangAloneThenTheCommandAndConfirmsItForEveryAgent() {
        for (agent in listOf("claude", "codex", "grok", "agy", "muse", "opencode")) {
            fun screen(name: String) = checkNotNull(javaClass.getResource("/screens/$agent/run-as-command-2219/$name.ansi")) { "$agent $name" }.readText()
            fixture(agent, screen("idle")) {
                bangScreen = screen("bang")
                afterScreen = screen("after")
                assertTrue("$agent notice=${vm.notice}", runTyped("! echo hi-2step-$agent"))
                val bang = bangs().single()
                assertTrue(bang, bang.contains("'pane' 'send-text' 'p1' '!'"))
                val run = writes().single()
                assertTrue(run, run.contains("'pane' 'run' 'p1' 'echo hi-2step-$agent'"))
                assertTrue(commands.indexOf(bang) < commands.indexOf(run))
                assertEquals(agent, "Ran in ${pane.agentName}'s shell mode.", vm.notice)
            }
        }
    }

    @Test fun executeTypesNoCommandWhenTheShellModeDoesNotShowAndSaysWhy() = fixture("opencode",
        checkNotNull(javaClass.getResource("/screens/opencode/run-as-command-2219/idle.ansi")).readText()) {
        bangScreen = viewport
        assertFalse(runTyped("! echo hi"))
        assertEquals(1, bangs().size)
        assertTrue("the command must not be typed: ${writes()}", writes().isEmpty())
        assertTrue("notice=${vm.notice}", vm.notice.orEmpty().contains("did not show its shell mode"))
    }

    @Test fun executeSaysSoWhenTheCommandWentButDoesNotShowOnTheScreen() = fixture("claude", claudeScreen()) {
        afterScreen = claudeScreen()
        assertTrue(runTyped("! ls"))
        assertEquals(1, writes().size)
        assertTrue("notice=${vm.notice}", vm.notice.orEmpty().contains("does not show the command yet"))
    }

    @Test fun approveOnACardAlsoTypesBangAloneFirst() = fixture("agy",
        checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/idle.ansi")).readText()) {
        bangScreen = checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/bang.ansi")).readText()
        val card = card("Run this yourself:\n\n```\n! echo hi-2step-agy\n```")
        afterScreen = checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/after.ansi")).readText()
        assertEquals(AppViewModel.LoginResult.SENT, run(card))
        assertTrue(bangs().single().contains("'pane' 'send-text' 'p1' '!'"))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' 'echo hi-2step-agy'"))
    }

    /** The Questions view lists a "!" card only for a pane that is there, idle or done, and not a probe. */
    @Test fun aProbePaneNeverShowsACard() = fixture("claude", claudeScreen()) {
        val card = card(example)
        assertEquals(listOf(card), vm.bangCardsShown())
        setPane(pane.copy(tabLabel = "probe-1"))
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    @Test fun aFinishedPaneStillShowsItsCard() = fixture("claude", claudeScreen()) {
        val card = card(example)
        setPaneStatus(Status.DONE)
        assertEquals(listOf(card), vm.bangCardsShown())
    }

    @Test fun approveOnACardFromAnotherServerSaysSoAndTypesNothing() = fixture("claude", claudeScreen()) {
        vm.bangCards.seen("elsewhere", pane, BangCommands.find(example), 1)
        val card = vm.bangCards.cards.single()
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(commands.isEmpty())
        assertEquals("Not sent: this pane is on another server. Open it there.", vm.bangCards.notes[card.key])
        assertEquals(listOf(card), vm.bangCards.cards)
        assertFalse(vm.bangCards.isSettled(card))
    }

    @Test fun approveWithNoOpenChatForThePaneSaysSoAndKeepsTheCard() = fixture("claude", claudeScreen()) {
        val card = card(example)
        vm.screen = Screen.Agent("some-other-pane")
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        assertTrue(commands.isEmpty())
        assertEquals("Not sent: open Claude's chat to run it there.", vm.bangCards.notes[card.key])
        assertEquals(listOf(card), vm.bangCards.cards)
        assertFalse(vm.bangCards.isSettled(card))
    }

    @Test fun aTypedCommandWithNoOpenChatForThePaneSaysSoAndTypesNothing() = fixture("claude", claudeScreen()) {
        vm.screen = Screen.Agent("some-other-pane")
        assertFalse(runTyped("! ls"))
        assertTrue(commands.isEmpty())
        assertEquals("Not sent: open Claude's chat to run it there.", vm.notice)
    }

    /** The command was typed but the answer never came back: it may be there, so it is never offered or typed again. */
    @Test fun aCardWhoseDeliveryIsUncertainGoesAndSaysItMayHaveRun() = fixture("claude", claudeScreen()) {
        val card = card(example)
        runExit = -2
        assertEquals(AppViewModel.LoginResult.MAYBE_SENT, run(card))
        assertEquals(1, writes().size)
        assertTrue(vm.bangCards.cards.isEmpty())
        assertTrue(vm.bangCards.isSettled(card))
        assertEquals("The command may have run. Check the pane before trying again.", vm.notice)
        // A second tap, and a new read of the same turn, type nothing more.
        runExit = 0
        assertEquals(AppViewModel.LoginResult.NOT_SENT, run(card))
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 2)
        assertTrue(vm.bangCards.cards.isEmpty())
        assertEquals(1, writes().size)
    }

    /** 2.2.20: no note, and Execute's own guarded write once connected. */
    @Test fun aCommandRunWithNoLinkIsQueuedAndRunsOnceConnected() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo later")
        assertEquals(listOf("! echo later"), vm.queued.map { it.text })
        assertTrue("the message box is freed", cleared)
        assertNull(vm.notice)
        assertTrue(writes().isEmpty())
        connected()
        assertEquals(writes().toString(), 1, writes().size)
        assertTrue(writes().single(), writes().single().contains("'pane' 'run' 'p1' 'echo later'"))
        assertEquals("the ! goes alone first", 1, bangs().size)
        assertTrue(vm.queued.toString(), vm.queued.isEmpty())
        assertNull(vm.notice)
    }

    @Test fun aQueuedCommandWaitsForADraftAndNeverGoesToAnotherSession() = fixture("claude", claudeScreen("half a message")) {
        vm.holdReconnectForTest()
        offline("! echo later")
        connected(2)
        assertTrue(writes().toString(), writes().isEmpty() && bangs().isEmpty())
        assertTrue(vm.queued.single().toString(), vm.queued.single().note.orEmpty().contains("input box is empty"))
        setPane(pane.copy(sessionId = "session-2", terminalId = "terminal-2"))
        viewport = claudeScreen()
        connected()
        assertTrue("another session: ${writes()}", writes().isEmpty() && bangs().isEmpty())
        assertTrue(vm.queued.isEmpty())
        assertEquals("back in the message box", "! echo later", vm.composerDraft("p1"))
    }

    /** No Agent chat is open, so the command waits; a message written after it waits behind it. */
    @Test fun aMessageWrittenAfterAQueuedCommandDoesNotPassIt() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! git stash")
        assertTrue(vm.enqueue("p1", "now start the refactor"))
        vm.screen = Screen.Servers
        connected()
        assertTrue("queued=${vm.queued.map { it.text }}", prompted().isEmpty() && writes().isEmpty())
        vm.screen = Screen.Agent("p1")
        connected(6)
        assertTrue(writes().toString(), writes().single().contains("'git stash'"))
        assertEquals(1, prompted().size)
        assertTrue(commands.indexOf(writes().single()) < commands.indexOf(prompted().single()))
    }

    /** Typed with the link up while a message still waits: it goes behind it. */
    @Test fun aCommandTypedBehindAWaitingMessageIsQueued() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        assertTrue(vm.enqueue("p1", "first this"))
        assertTrue(runTyped("! echo then"))
        assertEquals(listOf("first this", "! echo then"), vm.queued.map { it.text })
        assertTrue(writes().isEmpty())
        assertNull(vm.notice)
        connected(6)
        assertTrue(commands.indexOf(prompted().single()) < commands.indexOf(writes().single()))
    }

    private fun Fixture.prompted() = commands.filter { "'agent' 'prompt'" in it }

    /** Held back by a draft, a command looks again only every 15 s, with its title unchanged, and after an hour it needs a tap. */
    @Test fun aCommandThatKeepsWaitingIsQuietAndDoesNotRunHoursLater() = fixture("claude", claudeScreen("half a message")) {
        vm.holdReconnectForTest()
        offline("! echo later")
        // Counted only once the first try has ended, however slow the machine is.
        fun tried(times: Int) = vm.queued.single().let { it.tries >= times && !it.sending }
        repeat(4) { if (!tried(1)) connected(1) }
        assertTrue(vm.queued.single().toString(), tried(1))
        // The agent's own reads: the app's list refresh reads other things meanwhile.
        fun reads() = commands.filter { "'p1'" in it }
        val first = reads().size
        assertTrue(first > 0)
        connected(1)
        assertEquals("no new read in the next 3 s", emptyList<String>(), reads().drop(first))
        repeat(8) { if (!tried(2)) connected(1) }
        assertTrue(vm.queued.single().toString(), tried(2) && reads().size > first)
        assertFalse(vm.queued.single().showsSending)
        viewport = claudeScreen()
        state("queued", vm.queued.map { it.copy(askedAt = android.os.SystemClock.elapsedRealtime() - 61 * 60_000L) })
        connected(6)
        assertTrue(writes().toString(), writes().isEmpty() && bangs().isEmpty())
        assertTrue(vm.queued.single().toString(), vm.queued.single().needsTap && vm.queued.single().note.orEmpty().contains("over an hour"))
        vm.sendQueuedNow(vm.queued.single())
        connected(1)
        assertEquals(1, writes().size)
    }

    /** A tap that cannot run it yet says why on its row. */
    @Test fun sendImmediatelyOnACommandWhileTheAgentWorksSaysWhy() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo busy")
        agentStatus = "working"
        link(Link.CONNECTED)
        vm.sendQueuedNow(vm.queued.single())
        repeat(6) { if (vm.queued.single().note == null) connected(1) }
        assertEquals("Claude is working or asking a question. The command runs when it is ready.", vm.queued.single().note)
        assertTrue(writes().isEmpty() && bangs().isEmpty())
    }

    @Test fun sendImmediatelyOnACommandSaysWhenTheBoxCannotBeRead() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo unread")
        viewport = "no input box here"
        link(Link.CONNECTED)
        vm.sendQueuedNow(vm.queued.single())
        repeat(50) { if (vm.queued.single().note == null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) } }
        assertEquals("The app couldn't read Claude's input box, so nothing ran. It tries again by itself.", vm.queued.single().note)
        assertTrue(writes().isEmpty() && bangs().isEmpty())
    }

    /** The link goes while the app still reads the pane: nothing was typed, so the command goes by itself later. */
    @Test fun aQueuedCommandWhoseLinkDropsBeforeTypingNeedsNoTap() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo once")
        readsFail = true
        repeat(6) { if (vm.queued.single().tries == 0 || vm.queued.single().sending) connected(1) }
        assertTrue(vm.queued.single().toString(), vm.queued.single().let { it.tries > 0 && !it.sending && !it.mayHaveSent && !it.needsTap })
        assertTrue(writes().isEmpty() && bangs().isEmpty())
        readsFail = false
        repeat(10) { if (writes().isEmpty()) connected(1) }
        assertEquals(1, writes().size)
    }

    @Test fun aQueuedCommandThatMayHaveRunIsNotRunAgain() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo once")
        runExit = -2
        connected()
        assertEquals(writes().toString(), 1, writes().size)
        assertTrue(vm.queued.single().toString(), vm.queued.single().mayHaveSent)
    }

    @Test fun aTypedCommandWhoseDeliveryIsUncertainCountsAsSentAndWarns() = fixture("claude", claudeScreen()) {
        runExit = -2
        assertTrue("onSent must run", runTyped("! ls"))
        assertEquals(1, writes().size)
        assertEquals("The command may have gone to Claude. Check the chat before running it again.", vm.notice)
    }

    private class Fixture(agent: String, screen: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "bang", name = "Bang", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override val connection = Any()
        private val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        private val sim = BangSim(screen)
        var pane = Pane("p1", "tab", "w1", agent, Status.IDLE, "", "/fixture", scrollOffset = 0, sessionId = "session-1", terminalId = "terminal-1")
            private set
        var viewport: String
            get() = sim.screen
            set(v) { sim.screen = v }
        /** The screen after "!" and after the command (null: the default simulation, see [BangSim]). */
        var bangScreen: String? by sim::bang
        var afterScreen: String? by sim::after
        var agentStatus = "idle"
        var readsFail = false
        /** The exit of the pane write that runs the command (-2: the answer never came back). */
        var runExit = 0
        var paneAgent: String? = agent
        val commands = mutableListOf<String>()

        init {
            field("herdr").set(vm, client)
            client.bangReadPauseMs = 0
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(pane))
            vm.screen = Screen.Agent(pane.id)
        }

        fun card(text: String): BangCard {
            vm.bangCards.seen("bang", pane, BangCommands.find(text), 1)
            return vm.bangCards.cards.single()
        }

        fun setPaneStatus(status: Status) = setPane(pane.copy(status = status))

        fun setPane(p: Pane) {
            pane = p
            state("panes", listOf(pane))
        }

        fun maintainChats(before: Map<String, Pane>, fresh: List<Pane>) {
            AppViewModel::class.java.getDeclaredMethod("maintainChats", Map::class.java, List::class.java)
                .apply { isAccessible = true }.invoke(vm, before, fresh)
        }

        fun writes() =commands.filter { it.contains("'pane' 'run'") || it.contains("'pane' 'send-keys'") }
        fun bangs() = commands.filter { it.contains("'pane' 'send-text'") }

        fun run(card: BangCard): AppViewModel.LoginResult {
            var result: AppViewModel.LoginResult? = null
            vm.runBangCommand(card) { result = it }
            repeat(50) { if (result == null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) } }
            return checkNotNull(result) { "no result" }
        }

        fun runTyped(text: String): Boolean = runTypedWith(pane, text)

        fun runTypedWith(shown: Pane, text: String): Boolean {
            var sent = false
            runTypedBangCommand(vm, shown, text) { sent = true }
            repeat(50) {
                shadowOf(Looper.getMainLooper()).idle()
                if (sent || vm.notice != null) return sent
                Thread.sleep(20)
            }
            return sent
        }

        val inputs = mutableListOf<Pair<String, String>>()
        var inputExit: Int? = null
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            assertTrue(connection === expectedConnection)
            inputs += command to input.decodeToString()
            inputExit?.let { return ExecResult(it, "", "the computer is busy") }
            return ExecResult(0, """{"ok":true,"tab":"w1:t2","pane":"w1:p2"}""", "")
        }

        fun link(l: Link) = state("link", l)

        private val paneJson get() = """{"pane_id":"${pane.id}","workspace_id":"w1","tab_id":"tab","agent":"$paneAgent","agent_status":"$agentStatus",
            "agent_session":{"kind":"id","agent":"$paneAgent","value":"${pane.sessionId}"},"cwd":"/fixture","terminal_id":"${pane.terminalId}",
            "scroll":{"offset_from_bottom":0}}""".replace("\n", "")
        /** Only the queue's own check lists panes (2.2.20). */
        override suspend fun bulk(command: String): ExecResult =
            ExecResult(0, """{"result":{"panes":[$paneJson]}}""" + "\n@@herdrdroid-tabs@@\n" + """{"result":{"tabs":[]}}""", "")

        fun offline(text: String) {
            link(Link.OFFLINE)
            runTypedBangCommand(vm, pane, text) { cleared = true }
            shadowOf(Looper.getMainLooper()).idle()
        }
        var cleared = false

        /** Connected again, with several passes of the queue's check. */
        fun connected(passes: Int = 4) = repeat(passes) {
            link(Link.CONNECTED)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3_200))
            repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            val data = when {
                "'pane' 'get'" in command -> """{"result":{"pane":{"pane_id":"${pane.id}","workspace_id":"w1",
                    "tab_id":"tab","agent":"$paneAgent","agent_status":"$agentStatus",
                    "agent_session":{"kind":"id","agent":"$paneAgent","value":"${pane.sessionId}"},"cwd":"/fixture","terminal_id":"${pane.terminalId}",
                    "scroll":{"offset_from_bottom":0}}}}"""
                "'pane' 'read'" in command -> if (readsFail) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("gone")) else viewport
                "'agent' 'prompt'" in command -> ""
                "'pane' 'run'" in command || "'pane' 'send-keys'" in command || "'pane' 'send-text'" in command -> {
                    sim.write(command)
                    ""
                }
                else -> error("Unexpected command: $command")
            }
            return ExecResult(if ("'pane' 'run'" in command) runExit else 0, data, "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }
}
