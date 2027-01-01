package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.BangSim
import com.billmongan.herdrdroid.herdr.bangCommandShown
import com.billmongan.herdrdroid.herdr.claudeWaitingBangs
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangCardsForWaiting
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.bangCardsWaiting
import com.billmongan.herdrdroid.questions.waitingBangCard
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.readBangCards
import com.billmongan.herdrdroid.questions.stopBangSteps
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.questions.runChosen
import com.billmongan.herdrdroid.questions.runTypedBangCommand
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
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
 * 2.2.15: Run on a command card types "! <command>" with Enter into that agent's pane only, through the guarded write,
 * and only when a fresh read shows its input box empty and no question open. 2.2.20: until then it waits in the app's
 * queue, a script or an agent with no shell mode gets a Command tab, and Dismiss types nothing.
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
        assertEquals(BangState.RAN, run(card))
        val sent = writes()
        assertEquals(1, sent.size)
        val w = sent.single()
        assertTrue(w, w.contains("'pane' 'run' 'p1' 'python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart'"))
        // The occupant and the exact idle screen are checked on the computer before the "!" is typed, and the
        // occupant and the shell-mode screen before the command.
        val b = bangs().single()
        assertTrue(b, b.indexOf("&& echo") < b.indexOf("'pane' 'send-text' 'p1' '!'"))
        assertFalse("the whole screen is not compared, and herdr's working is not a refusal", b.contains("screenidle"))
        assertTrue(w.indexOf("&& echo") < w.indexOf("'pane' 'run'"))
        assertTrue(w, w.contains(" bottom"))
        // Delivery is not proof of a successful exit. The transcript has the shell result.
        assertEquals("Command sent to Claude. Check the chat for the result.", vm.notice)
        assertTrue(vm.bangCardsShown().isEmpty())
        assertTrue(vm.bangCardsInPane(pane).isEmpty())
        assertEquals(0, vm.bangCardsWaiting())
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 2)
        assertEquals(BangState.RAN, vm.bangRun(vm.bangCards.cards.single()).state)
        assertTrue(vm.bangCardsShown().isEmpty())
        assertTrue(vm.bangCardsInPane(pane).isEmpty())
        // A second tap on the card types nothing more.
        assertEquals(BangState.RAN, run(card))
        assertEquals(1, writes().size)
        vm.dismissBangCard(card)
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 3)
        assertTrue(vm.bangCards.cards.isEmpty())
    }

    @Test fun approveSendsExactTextOnceAndNeverIntoAnotherPane() = fixture("claude", claudeScreen()) {
        val command = "docker run --rm -it alpine echo hi"
        val card = card("Run this yourself:\n\n```\n! $command\n```")
        assertEquals(BangState.RAN, run(card))
        val sent = writes()
        assertEquals(1, sent.size)
        assertTrue(sent.single(), sent.single().contains("'pane' 'run' 'p1' '$command'"))
        assertEquals(BangState.RAN, run(card))
        assertEquals(1, writes().size)
        vm.dismissBangCard(card)
        // A different agent in the pane never receives the command.
        val other = card("Run this yourself:\n\n```\n! echo nope\n```")
        paneAgent = "vibe"
        assertTrue(run(other) != BangState.RAN)
        assertEquals(1, writes().size)
    }

    @Test fun aDraftInTheAgentsBoxKeepsTheCardAndSaysWhy() = fixture("claude", claudeScreen("half a message")) {
        val card = card(example)
        assertEquals(BangState.QUEUED, run(card))
        assertTrue(writes().isEmpty())
        assertEquals(listOf(card), vm.bangCards.cards)
        val note = vm.bangRun(card).note.orEmpty()
        assertTrue(note, note.contains("input box is empty"))
        // Cleared at the computer: it goes by itself, once, at the next look (every 15 s).
        viewport = claudeScreen()
        connected(6)
        assertEquals(BangState.RAN, vm.bangRun(card).state)
        assertEquals(1, writes().size)
    }

    @Test fun queuedRowsSurviveLosingTheCardStateWithoutAnotherSend() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        link(Link.OFFLINE)
        read(askMake)
        val card = vm.bangCardsShown().single()
        vm.runBangCommand(card)
        val row = vm.queued.single()
        assertTrue(vm.bangCardsForWaiting().isEmpty())
        assertTrue(vm.bangRun(card).note.orEmpty().contains("connected"))
        vm.bangCards.put(card, null)
        read(askMake)
        assertEquals(row.id, vm.bangRun(card).rowId)
        vm.runBangCommand(card)
        assertEquals(row.id, vm.queued.single().id)
        assertTrue(writes().isEmpty())
    }

    @Test fun aLockedTabWaitsForUnlockAndCancelRestoresRun() = fixture("pi", "idle") {
        val card = card("Please run `pwd`")
        state("locked", true)
        vm.runBangCommand(card)
        assertTrue(vm.bangCardsForWaiting().isEmpty())
        assertTrue(vm.bangRun(card).note.orEmpty().contains("unlock"))
        vm.stopBangSteps(card)
        assertEquals(listOf(card), vm.bangCardsShown())
        assertTrue(inputs.isEmpty())
    }

    @Test fun aWorkingAgentQueuesTheCommandWithoutAWarning() = fixture("claude", claudeScreen()) {
        val card = card(example)
        agentStatus = "working"
        viewport = claudeScreen() + " · esc to interrupt"
        assertEquals(BangState.QUEUED, run(card))
        assertTrue(writes().isEmpty())
        assertNull("no warning", vm.bangRun(card).note)
        assertNull("no toast", vm.notice)
        setPaneStatus(Status.WORKING)
        // 2.2.33: the card says that the command waits, and no longer counts as waiting for you. A second tap neither
        // queues nor writes it again.
        assertTrue(vm.bangCardsForWaiting().isEmpty())
        assertEquals("the badge drops it", 0, vm.bangCardsWaiting())
        assertFalse("Agents clears the queued request", vm.waitingBangCard("bang", pane))
        assertEquals("the Chat too", listOf(card), vm.bangCardsInPane(pane))
        assertEquals("the store keeps it", listOf(card), vm.bangCards.cards)
        assertEquals("the queue keeps its row", 1, vm.queued.size)
        run(card)
        assertEquals("no second row", 1, vm.queued.size)
        assertTrue("no duplicate write: ${writes()}", writes().isEmpty())
        vm.dismissBangCard(card)
        assertTrue("Dismiss takes the row", vm.queued.isEmpty())
        assertTrue("and the card", vm.bangCards.cards.isEmpty())
    }

    /** 2.2.22: a card whose run failed is shown again, so it can be tried again. */
    @Test fun aFailedRunShowsTheCardAgain() = fixture("pi", "idle") {
        val card = card("Please run `pwd`")
        inputExit = -3
        assertEquals("it tries again by itself first", BangState.QUEUED, run(card))
        assertFalse(vm.waitingBangCard("bang", pane))
        assertEquals(BangState.FAILED, settled(card))
        assertEquals("the card stays, to try again", listOf(card), vm.bangCardsShown())
        assertTrue("Agents flags a failed request again", vm.waitingBangCard("bang", pane))
        assertEquals("and in the Chat", listOf(card), vm.bangCardsInPane(pane))
        assertEquals("the store kept it", listOf(card), vm.bangCards.cards)
    }

    @Test fun aCommandTabThatGotNoChannelDidNotRun() = fixture("pi", "idle") {
        val card = card("Run:\n```sh\npwd\n```")
        inputExit = -3
        assertEquals(BangState.QUEUED, run(card))
        assertEquals("the pre-write refusal is retried", 1 + 3, inputs.size)
        assertEquals("and gives up after three rounds", BangState.FAILED, settled(card))
        assertEquals(3 * (1 + 3), inputs.size)
        val note = vm.bangRun(card).note.orEmpty()
        assertTrue(note, note.contains("no free channel"))
        assertEquals("the card stays, to try again", listOf(card), vm.bangCards.cards)
    }

    @Test fun anotherAgentInThePaneGetsNothing() = fixture("claude", claudeScreen()) {
        val card = card(example)
        paneAgent = "vibe"
        assertTrue(run(card) != BangState.RAN)
        assertTrue(writes().isEmpty())
    }

    @Test fun aNewSessionInThePaneNeverGetsTheOldCommand() = fixture("claude", claudeScreen()) {
        val card = card(example)
        setPane(pane.copy(sessionId = "session-2"))
        // Not listed in the Questions view, and Run types nothing.
        assertTrue(vm.bangCardsShown().isEmpty())
        assertEquals(BangState.READY, run(card))
        assertTrue(writes().isEmpty() && vm.queued.isEmpty())
    }

    @Test fun aTurnTakenWhileTheChatIsNotOnScreenKeepsItsCards() = fixture("claude", claudeScreen()) {
        card(example)
        vm.screen = Screen.Questions
        maintainChats(mapOf(pane.id to pane), listOf(pane.copy(status = Status.WORKING)))
        assertEquals(1, vm.bangCardsShown().size)
    }

    @Test fun dismissTypesNothingAndLasts() = fixture("claude", claudeScreen()) {
        val card = card(example)
        vm.dismissBangCard(card)
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 2)
        assertTrue(vm.bangCards.cards.isEmpty())
        assertTrue(commands.isEmpty())
    }

    @Test fun anAgentWithNoShellModeAndAScriptRunInACommandTabEvenWhenBusy() {
        fixture("vibe", "earlier\n> ") {
            agentStatus = "working"
            setPaneStatus(Status.WORKING)
            val card = card(example)
            assertEquals(BangState.RAN, run(card))
            assertEquals(card.displayed, org.json.JSONObject(inputs.single().second).getString("command"))
            assertEquals("w1:t2", vm.bangRun(card).tab?.tab)
            assertTrue("nothing typed into the pane", writes().isEmpty() && bangs().isEmpty())
        }
        fixture("claude", claudeScreen()) {
            // A loop can't be one message, so the script goes to a tab whole.
            val card = card("```\n! for f in a b\ndo ls\ndone\n```")
            assertEquals(BangState.RAN, run(card))
            assertEquals("for f in a b\ndo ls\ndone", org.json.JSONObject(inputs.single().second).getString("command"))
        }
    }

    /**
     * 2.2.22: a temporary Pi pane has no shell mode of its own, so an explicit "! make test" card runs in a new
     * Command tab in the pane's own folder even while the agent works, and no key reaches the busy agent.
     */
    @Test fun aBusyPiGetsAnExplicitCommandInANewTabInItsOwnFolder() = fixture("pi", "idle") {
        setPane(pane.copy(tabLabel = "pi-tmp1"))
        agentStatus = "working"
        setPaneStatus(Status.WORKING)
        val card = card("Run `! make test`")
        assertEquals(BangState.RAN, run(card))
        val (launch, data) = inputs.single()
        val json = org.json.JSONObject(data)
        assertEquals("make test", json.getString("command"))
        assertEquals("the pane's own folder", pane.cwd, json.getString("cwd"))
        assertTrue("the pinned occupant check runs first: $launch", launch.contains("&& HERDR_BIN_PATH="))
        assertTrue("no key into the busy agent: ${writes()} ${bangs()}", writes().isEmpty() && bangs().isEmpty())
        assertEquals("w1:t2", vm.bangRun(card).tab?.tab)
    }

    @Test fun runNowInANewTabTakesAQueuedCommandOutOfTheQueue() = fixture("claude", claudeScreen()) {
        agentStatus = "working"
        viewport = claudeScreen() + " · esc to interrupt"
        val card = card("Run `! make test` yourself.")
        assertEquals(BangState.QUEUED, run(card))
        vm.runBangCommand(card, newTab = true)
        assertEquals(BangState.RAN, run(card))
        assertTrue(vm.queued.isEmpty() && writes().isEmpty())
        assertEquals("make test", org.json.JSONObject(inputs.single().second).getString("command"))
    }

    @Test fun aTabThatMayHaveStartedIsNotStartedAgainWithoutATap() = fixture("pi", "idle") {
        val card = card("Please run `pwd`")
        inputResult = { ExecResult(0, """{"ok":false,"phase":"command"}""", "") }
        assertEquals(BangState.MAYBE, run(card))
        assertTrue(vm.bangRun(card).note.orEmpty().contains("may have started"))
        inputResult = { ExecResult(5, """{"ok":false,"phase":"refused"}""", "") }
        assertEquals(BangState.QUEUED, run(card))
        assertEquals(2, inputs.size)
        assertEquals(BangState.FAILED, settled(card))
        assertTrue(vm.bangRun(card).note.orEmpty().startsWith("Not run"))
        assertEquals(1 + 3, inputs.size)
    }

    /** A command tab whose submission is uncertain (the write broke after it began) is never started again by itself. */
    @Test fun aCommandTabWhoseSubmissionIsUncertainIsNeverStartedAgainByItself() = fixture("pi", "idle") {
        val card = card("Run `! make test`")
        inputResult = { throw java.io.IOException("broken pipe") }
        assertEquals(BangState.MAYBE, run(card))
        assertTrue(vm.bangRun(card).note.orEmpty(), vm.bangRun(card).note.orEmpty().contains("may have started"))
        // The queue's passes and a fresh read of the same turn never start it again.
        connected(6)
        vm.bangCards.seen("bang", pane, BangCommands.find("Run `! make test`"), 2)
        assertEquals(1, inputs.size)
        assertEquals(BangState.MAYBE, vm.bangRun(card).state)
    }

    @Test fun aCommandThatChangedAfterTheCardWasDrawnDoesNotRun() = fixture("claude", claudeScreen()) {
        val drawn = card("Run this yourself:\n\n```\n! make old\n```")
        val now = card("Run this yourself:\n\n```\n! make new\n```")
        run(drawn)
        assertTrue(writes().isEmpty() && vm.queued.isEmpty())
        assertEquals(BangState.RAN, run(now))
        assertTrue(writes().single().contains("'make new'"))
    }

    @Test fun compactBangUsesTheSameCommandRoute() = fixture("claude", claudeScreen()) {
        assertFalse(runTyped("!"))
        assertFalse(runTyped("!!ls"))
        assertTrue(writes().isEmpty())
        assertTrue(runTyped("!pwd"))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' 'pwd'"))
    }

    @Test fun typedBangCommandRoutesThroughSubmitBangCommandAndRefusesHelperView() {
        val helperScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        fixture("claude", helperScreen) {
            assertFalse(runTyped("! ls"))
            assertTrue("helper view must not write: ${writes()}", writes().isEmpty())
            assertTrue(rowNote(), rowNote().contains("helper's view"))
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
        assertEquals(BangState.RAN, run(c))
        assertEquals(BangState.RAN, run(c))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' '$body'"))
        assertFalse(vm.notice.orEmpty().contains("sampleValue"))
        assertFalse(log.text().contains("sampleValue"))
        assertTrue(log.text().lines().any { "p1" in it && "composer" in it })
    }

    @Test fun maskedProposalsCannotRunInEitherDestination() {
        for (agent in listOf("claude", "pi")) {
            fixture(agent, if (agent == "claude") claudeScreen() else "idle") {
                val c = card("Please run `echo https://someone:sample@example.invalid/;pwd`")
                assertEquals(BangState.READY, run(c))
                assertTrue(writes().isEmpty())
                assertTrue(inputs.isEmpty())
            }
        }
    }

    @Test fun terminalUsesOnlyPinnedInputAndNeverRepeats() = fixture("pi", "idle") {
        val script = "printf 'one'; pwd\nprintf two"
        val c = card("Run:\n```sh\n$script\n```")
        assertEquals(BangState.RAN, run(c))
        assertEquals(BangState.RAN, run(c))
        assertTrue(writes().isEmpty())
        val (guard, data) = inputs.single()
        assertTrue("&& HERDR_BIN_PATH=" in guard)
        assertFalse("printf 'one'" in guard)
        assertEquals(script, org.json.JSONObject(data).getString("command"))
        assertEquals("Running in Command tab w1:t2.", vm.notice)
        assertEquals("w1:t2", vm.bangRun(c).tab?.tab)
        assertEquals("its output is offered", "w1:t2", vm.bangCards.output?.tab)
        assertTrue("2.2.33: the card closes", vm.bangCardsInPane(pane).isEmpty() && vm.bangCardsShown().isEmpty())
    }

    @Test fun aChangedTerminalSourceRefuses() = fixture("pi", "idle") {
        val c = card("Please run `pwd`")
        setPane(pane.copy(sessionId = "changed"))
        assertEquals(BangState.READY, run(c))
        assertTrue(inputs.isEmpty())
    }

    /** The card belongs to the folder it was read in: another folder in the pane refuses the Command tab. */
    @Test fun aChangedFolderRefusesTheCommandTab() = fixture("pi", "idle") {
        val c = card("Please run `make test`")
        setPane(pane.copy(cwd = "/elsewhere"))
        assertEquals(BangState.READY, run(c))
        assertTrue("nothing ran: ${inputs}", inputs.isEmpty())
    }

    /** A card from another server never runs in this pane's Command tab. */
    @Test fun aPiCommandTabFromAnotherServerTypesNothing() = fixture("pi", "idle") {
        vm.bangCards.seen("elsewhere", pane, BangCommands.find("Please run `make test`"), 1)
        run(vm.bangCards.cards.single())
        assertTrue("nothing ran: ${inputs}", commands.isEmpty() && vm.queued.isEmpty() && inputs.isEmpty())
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    /**
     * 2.2.19 (the user: "it says the lane was busy but it wasn't, I sent in terminal view just fine"): a background read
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
            assertEquals("queued without a word", "", rowNote())
        } finally { release() }
    }

    /**
     * 2.2.19 (the user: "It says that the pane is busy or asking a question even though it is not when I try to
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
        viewport = claudeScreen() + " · esc to interrupt"
        assertFalse(runTypedWith(pane.copy(status = Status.IDLE), "! ls"))
        assertTrue(writes().isEmpty())
        assertEquals("queued without a word", "", rowNote())
    }

    @Test fun executeStillRefusesARealDialogOnScreen() = fixture("claude",
        "Bash command\n  rm -rf build\nDo you want to proceed?\n❯ 1. Yes\n  2. Yes, and don't ask again\n  3. No (esc)\n") {
        agentStatus = "blocked"
        setPaneStatus(Status.NEEDS_YOU)
        assertFalse(runTyped("! ls"))
        assertTrue(writes().isEmpty())
    }

    /**
     * 2.2.19 (the user: "Run as command doesn't work"). Captured in each agent (screens/<agent>/run-as-command-2219/):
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
                assertNull(agent, vm.notice)
            }
        }
    }

    @Test fun executeTypesNoCommandWhenTheShellModeDoesNotShowAndSaysWhy() = fixture("opencode",
        checkNotNull(javaClass.getResource("/screens/opencode/run-as-command-2219/idle.ansi")).readText()) {
        bangScreen = viewport
        assertFalse(runTyped("! echo hi"))
        assertEquals(1, bangs().size)
        assertTrue("the command must not be typed: ${writes()}", writes().isEmpty())
        assertTrue(rowNote(), rowNote().contains("did not show its shell mode"))
    }

    @Test fun executeSaysSoWhenTheCommandWentButDoesNotShowOnTheScreen() = fixture("claude", claudeScreen()) {
        afterScreen = claudeScreen()
        assertFalse(runTyped("! ls"))
        assertEquals(1, writes().size)
        assertTrue(rowNote(), rowNote().startsWith("Checking whether"))
        assertTrue("never again without a tap", vm.queued.single().mayHaveSent)
    }

    @Test fun approveOnACardAlsoTypesBangAloneFirst() = fixture("agy",
        checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/idle.ansi")).readText()) {
        bangScreen = checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/bang.ansi")).readText()
        val card = card("Run this yourself:\n\n```\n! echo hi-2step-agy\n```")
        afterScreen = checkNotNull(javaClass.getResource("/screens/agy/run-as-command-2219/after.ansi")).readText()
        assertEquals(BangState.RAN, run(card))
        assertTrue(bangs().single().contains("'pane' 'send-text' 'p1' '!'"))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' 'echo hi-2step-agy'"))
    }

    /** The Questions view lists a card only for a pane that is there and not a probe. */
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

    @Test fun aCardFromAnotherServerTypesNothing() = fixture("claude", claudeScreen()) {
        vm.bangCards.seen("elsewhere", pane, BangCommands.find(example), 1)
        run(vm.bangCards.cards.single())
        assertTrue(commands.isEmpty() && vm.queued.isEmpty())
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    @Test fun aCardRunsFromTheQuestionsViewInItsOwnPane() = fixture("claude", claudeScreen()) {
        val card = card(example)
        vm.screen = Screen.Agent("some-other-pane")
        assertEquals(BangState.RAN, run(card))
        assertTrue(writes().single().contains("'pane' 'run' 'p1'"))
    }

    @Test fun aTypedCommandGoesToItsOwnPaneWhicheverChatIsOpen() = fixture("claude", claudeScreen()) {
        vm.screen = Screen.Agent("some-other-pane")
        assertTrue(runTyped("! ls"))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' 'ls'"))
    }

    /** The command was typed but the answer never came back: it may be there, so it runs again only by another tap. */
    @Test fun aCardWhoseDeliveryIsUncertainSaysItMayHaveRun() = fixture("claude", claudeScreen()) {
        val card = card(example)
        runExit = -2
        assertEquals(BangState.MAYBE, run(card))
        assertEquals(listOf(card), vm.bangCardsShown())
        assertEquals(listOf(card), vm.bangCardsInPane(pane))
        assertEquals(1, writes().size)
        assertTrue(vm.bangRun(card).note.orEmpty().contains("Checking whether"))
        assertNull(vm.notice)
        // Neither the queue nor a new read of the same turn runs it again.
        runExit = 0
        connected(2)
        vm.bangCards.seen("bang", pane, BangCommands.find(example), 2)
        assertEquals(1, writes().size)
        assertEquals(BangState.MAYBE, vm.bangRun(vm.bangCards.cards.single()).state)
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

    /** The command waits for the connection; a message written after it waits behind it. */
    @Test fun aMessageWrittenAfterAQueuedCommandDoesNotPassIt() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! git stash")
        assertTrue(vm.enqueue("p1", "now start the refactor"))
        connected(6)
        assertTrue(writes().toString(), writes().single().contains("'git stash'"))
        assertEquals(1, prompted().size)
        assertTrue(commands.indexOf(writes().single()) < commands.indexOf(prompted().single()))
    }

    /** Typed with the link up while a message still waits: it goes behind it. */
    @Test fun aCommandTypedBehindAWaitingMessageIsQueued() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        assertTrue(vm.enqueue("p1", "first this"))
        assertFalse(runTyped("! echo then"))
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
    @Test fun sendImmediatelyOnACommandWhileTheAgentWorksSaysWhy() = fixture("codex", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo busy")
        agentStatus = "working"
        link(Link.CONNECTED)
        vm.sendQueuedNow(vm.queued.single())
        repeat(6) { if (vm.queued.single().note == null) connected(1) }
        assertEquals("Codex is working. The command runs when it is ready.", vm.queued.single().note)
        assertTrue(writes().isEmpty() && bangs().isEmpty())
    }

    /** 2.3.0: a question on the screen is said as a question, never mixed up with a working turn. */
    @Test fun sendImmediatelyOnACommandUnderAQuestionSaysSo() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        offline("! echo asked")
        viewport = "Do you want to proceed?\n❯ 1. Yes\n  2. No\n\nEsc to cancel · Tab to amend\n"
        link(Link.CONNECTED)
        vm.sendQueuedNow(vm.queued.single())
        repeat(6) { if (vm.queued.single().note == null) connected(1) }
        assertEquals("Claude is asking a question. The command runs once it is answered.", vm.queued.single().note)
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
        assertFalse(runTyped("! ls"))
        assertEquals(1, writes().size)
        assertEquals(com.billmongan.herdrdroid.questions.bangChecking("Claude"), rowNote())
        assertTrue(vm.queued.single().mayHaveSent)
    }

    /** 2.2.20: the box holds a "!" that this row did not type: it waits, and goes once the box is free. */
    @Test fun aBangSomeoneTypedHoldsTheCommand() = fixture("claude", claudeScreen().replace("❯ ", "! ")) {
        vm.holdReconnectForTest()
        assertFalse(runTyped("! make test"))
        assertTrue((writes() + bangs()).toString(), writes().isEmpty() && bangs().isEmpty())
        assertFalse(vm.queued.single().needsTap)
        viewport = claudeScreen()
        connected(6)
        assertTrue(writes().single().contains("'make test'"))
    }

    /** The link went right after the "!": nothing is wrong with the agent, and the row goes on from its own "!". */
    @Test fun aLinkLostAfterTheBangGoesOnByItself() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        bangExit = -2
        assertFalse(runTyped("! make test"))
        assertEquals("", rowNote())
        assertFalse(vm.queued.single().needsTap)
        bangExit = 0
        connected(6)
        assertEquals("one ! only", 1, bangs().size)
        assertTrue(writes().toString(), writes().single().contains("'make test'"))
        assertTrue(vm.queued.isEmpty())
    }

    /**
     * A NO_CHANNEL on the command's own write is a refusal before any key: nothing was typed, so the row knows the
     * command never went and tries again by itself once a channel is free, with no second tap.
     */
    @Test fun aCommandRefusedWithNoChannelGoesByItselfOnceAChannelIsFree() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        runExit = -3
        assertFalse("it waits, it does not need a tap", runTyped("! make test"))
        assertEquals("the refused write is recorded, nothing ran", 1, writes().size)
        assertTrue("no note, no tap needed", vm.queued.single().note == null && !vm.queued.single().needsTap)
        runExit = 0
        connected(6)
        assertEquals("the row tried again by itself", 2, writes().size)
        assertTrue("the command went", writes().last().contains("'pane' 'run' 'p1' 'make test'"))
        assertTrue("the row is gone", vm.queued.isEmpty())
        assertNull(vm.notice)
    }

    /** The same when the link breaks in the middle of that write: the command was never on its way, so nothing says it may have run. */
    @Test fun aLinkLostWhileTheBangIsWrittenGoesOnByItself() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        bangBreaks = true
        assertFalse(runTyped("! make test"))
        assertEquals("", rowNote())
        assertFalse(vm.queued.single().needsTap || vm.queued.single().mayHaveSent)
        bangBreaks = false
        connected(6)
        assertEquals("one ! only", 1, bangs().size)
        assertTrue(writes().toString(), writes().single().contains("'make test'"))
        assertTrue(vm.queued.isEmpty())
    }

    /** No exit status at all is no proof that nothing ran: it waits for a tap. Only a refused channel (-3) tries again. */
    @Test fun aCommandWithNoExitStatusIsNeverRepeatedByItself() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        runExit = -1
        assertFalse(runTyped("! make test"))
        assertTrue(vm.queued.single().toString(), vm.queued.single().mayHaveSent && vm.queued.single().needsTap)
        runExit = 0
        connected(6)
        assertEquals(1, writes().size)
    }

    /**
     * A user's report on 2.2.19: Execute on an agent's own line said "Not sent: open Claude's chat to run it there" in that very
     * chat, because the connection was being made again. It waits without a word and runs once, at once when it can.
     */
    @Test fun aCommandTappedWhileTheLinkComesBackRunsByItselfWithNoWarning() {
        val line = "!  bash ~/work/active/example-project/proposals/example-change/install.sh"
        val command = BangCommands.find("Please run this:\n\n`$line`").single()
        val idle = claudeScreen().replace("? for shortcuts", "\u23f5\u23f5 accept edits on \u00b7 1 shell")
        for (l in listOf(Link.RECONNECTING, Link.OFFLINE, Link.CONNECTED)) for (text in listOf(line, checkNotNull(command.sendText))) fixture("claude", idle) {
            vm.holdReconnectForTest()
            agentStatus = "working" // its helpers still run
            link(l)
            runTypedBangCommand(vm, pane, text) { cleared = true }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("$l: taken", cleared)
            assertNull("$l", vm.notice)
            // The queue retries on its own cadence and backs off 15 s after a refused check, so a fixed number of
            // passes races it: pump until the row has gone rather than counting passes.
            val clockBefore = android.os.SystemClock.elapsedRealtime()
            connected(passes = 14) { vm.queued.isEmpty() && writes().isNotEmpty() }
            val sent = writes()
            if (sent.isEmpty()) {
                // State only, never a command or screen text: the failing sub-case and why nothing went.
                val row = vm.queued.firstOrNull { it.serverId == vm.current?.id }
                error(
                    "no command write for $l: link=${vm.link} foreground=${vm.foreground} canPoll=${vm.canPoll} " +
                        "pane=${vm.panes.firstOrNull { it.id == pane.id }?.status} queued=${vm.queued.size} " +
                        "row=${row?.let { "command=${it.command} stuck=${it.stuck} needsTap=${it.needsTap} " +
                            "mayHaveSent=${it.mayHaveSent} sending=${it.sending} tries=${it.tries} " +
                            "triedAt=${it.triedAt} askedAt=${it.askedAt}" }} " +
                        "paneTextPane=${vm.paneTextPane} paneTextLen=${vm.paneText.length} " +
                        "clockAdvanced=${android.os.SystemClock.elapsedRealtime() - clockBefore} writes=${writes().size} " +
                        "bangs=${bangs().size}"
                )
            }
            assertTrue("$l: ${writes()}", sent.single().contains("'bash ~/work/active/example-project/proposals/example-change/install.sh'"))
            assertTrue("$l: ${vm.queued}", vm.queued.isEmpty())
            assertNull("$l", vm.notice)
        }
    }

    /** One guarded case: the command is queued with the link down, then the link returns and it must still type
     * nothing. A changed occupant returns the command to the draft. Other cases keep their row. */
    private fun queuedGuardCase(name: String, screen: String, blocked: Boolean = false, changeOccupant: Boolean = false) {
        fixture("claude", screen) {
            vm.holdReconnectForTest()
            if (blocked) { agentStatus = "blocked"; setPaneStatus(Status.NEEDS_YOU) }
            else { agentStatus = "working"; setPaneStatus(Status.WORKING) }
            val shown = pane
            offline("! echo guard")
            assertTrue("$name did not queue", vm.queued.single().command)
            if (changeOccupant) setPane(shown.copy(sessionId = "session-2"))
            connected(3)
            assertTrue("$name wrote: ${writes()} ${bangs()}", writes().isEmpty() && bangs().isEmpty())
            if (changeOccupant) {
                assertTrue("$name kept a command for a different session", vm.queued.isEmpty())
                assertEquals("$name lost the command", "! echo guard", vm.composerDraft(shown.id))
            } else {
                assertEquals("$name dropped its row", 1, vm.queued.size)
            }
            assertNull("$name warned", vm.notice)
        }
    }

    /** The reconnect path attempts a command on a background-input pane now, so pin every guard it must still obey. */
    @Test fun aQueuedCommandStillRespectsItsGuardsAfterTheLinkReturns() {
        queuedGuardCase("busy turn", claudeScreen() + " · esc to interrupt")
        queuedGuardCase("draft", claudeScreen("half a message"))
        queuedGuardCase("open question", "Do you want to proceed?\n❯ 1. Yes\n  2. No\n" + claudeScreen(), blocked = true)
        queuedGuardCase("stale occupant", claudeScreen(), changeOccupant = true)
    }

    private fun captured(name: String) = checkNotNull(javaClass.getResource("/screens/codex/run-as-command-2219/$name.ansi")).readText()

    private fun codexRun(lines: String) = lines + "\n  └ (no output)\n\n" +
        captured("idle").lines().takeLast(6).joinToString("\n")

    @Test fun codexWrappedShellReceiptClearsTheQueueWithoutResend() = fixture("codex", captured("idle")) {
        bangScreen = captured("bang")
        afterScreen = codexRun("• You ran cd demo && printf '%s'\n  │ 'one two' > result.txt")
        assertTrue(runTyped("! cd demo && printf '%s' 'one two' > result.txt"))
        assertTrue(vm.queued.isEmpty())
        assertEquals(1, writes().size)
        assertNull(vm.notice)
    }

    @Test fun codexSuccessfulSubmitWithoutVisibleEchoDoesNotOfferResend() = fixture("codex", captured("idle")) {
        bangScreen = captured("bang")
        afterScreen = "output already scrolled\n" + captured("idle")
        assertTrue(runTyped("!pwd"))
        assertTrue(vm.queued.isEmpty())
        assertNull(vm.resendConfirm)
        assertTrue(vm.notice.orEmpty().contains("Check the chat for the result"))
        assertEquals(1, writes().size)
    }

    @Test fun codexStillInShellModeDoesNotProveDelivery() = fixture("codex", captured("idle")) {
        bangScreen = captured("bang")
        afterScreen = captured("bang")
        assertFalse(runTyped("!pwd"))
        assertTrue(vm.queued.single().mayHaveSent)
        assertEquals(1, writes().size)
    }

    @Test fun codexConfirmsOnlyTheNewestCompleteShellCommand() {
        val cmd = "echo one"
        assertFalse(bangCommandShown(codexRun("• You ran echo one\n  └ one\n• You ran pwd"), cmd, "codex"))
        assertFalse(bangCommandShown(codexRun("• You ran echo one-more"), cmd, "codex"))
        assertFalse(bangCommandShown(codexRun("• You ran printf message\n  └ echo one"), cmd, "codex"))
        assertTrue(bangCommandShown(codexRun("• You ran echo one\n  └ echo one"), cmd, "codex"))
    }

    /** A message sent meanwhile waits for the "!" to go, and the command that it belongs to does not wait for the message. */
    @Test fun aCommandWithItsOwnBangInTheBoxGoesBeforeAWaitingMessage() = fixture("codex", captured("idle")) {
        vm.holdReconnectForTest()
        bangScreen = captured("bang")
        afterScreen = captured("after")
        bangExit = -2
        assertFalse(runTyped("! echo hi-2step-codex"))
        fun messages() = commands.filter { "now read the output" in it }
        vm.sendMessage(pane, "now read the output")
        connected(1)
        assertTrue(messages().toString(), messages().isEmpty())
        assertTrue(vm.pendingSends.single().waiting)
        bangExit = 0
        repeat(10) { if (messages().isEmpty()) connected(3) }
        assertTrue(writes().toString(), writes().single().contains("'echo hi-2step-codex'"))
        assertEquals("${vm.pendingSends} ${vm.queued}\n${commands.takeLast(6)}", 1, messages().size)
        assertTrue("then the message", commands.indexOf(writes().single()) < commands.indexOf(messages().single()))
    }

    /** The command comes back, for a draft or for a running turn: the message written after it keeps waiting. */
    @Test fun aMessageNeverPassesACommandThatCameBack() {
        for (busy in listOf(claudeScreen("half a message"), claudeScreen() + " · esc to interrupt")) fixture("claude", busy) {
            vm.holdReconnectForTest()
            offline("! git pull")
            assertTrue(vm.enqueue("p1", "now run the tests"))
            connected(3)
            assertTrue("${writes()} ${prompted()}", writes().isEmpty() && prompted().isEmpty())
            assertEquals(listOf("! git pull", "now run the tests"), vm.queued.map { it.text })
            viewport = claudeScreen()
            connected(9)
            assertTrue(writes().single().contains("'git pull'"))
            assertTrue(commands.indexOf(writes().single()) < commands.indexOf(prompted().single()))
        }
    }

    /** "! ls" with a zero-width space would reach Claude's shell as a message too. */
    @Test fun aTypedCommandWithAnUnseenCharacterGoesNowhere() = fixture("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        for (text in listOf("! ls\u200b", "! rm\u00a0-r build", "!ls \u202etxt")) {
            assertFalse(runTyped(text))
            vm.sendComposerText(pane, text, null, null, terminalView = false)
            vm.sendComposerText(pane, text, null, null, terminalView = true)
            connected(2)
            assertTrue((writes() + bangs() + prompted()).toString(), writes().isEmpty() && bangs().isEmpty() && prompted().isEmpty())
            assertTrue(vm.queued.isEmpty())
        }
    }

    /** One tap, also from the Questions view, where no dialog could ask again. */
    @Test fun runAgainRunsWithOneTapFromQuestions() = fixture("claude", claudeScreen()) {
        val card = card(example)
        runExit = -2
        assertEquals(BangState.MAYBE, run(card))
        assertEquals(listOf(card), vm.bangCardsShown())
        assertEquals(listOf(card), vm.bangCardsInPane(pane))
        runExit = 0
        viewport = claudeScreen()
        vm.screen = Screen.Questions
        assertEquals(BangState.RAN, run(card))
        assertEquals(2, writes().size)
        assertNull(vm.resendConfirm)
    }

    @Test fun runOnACardDoesNotTypeIntoARunningTurn() = fixture("claude", claudeScreen()) {
        val card = card(example)
        runExit = -2
        assertEquals(BangState.MAYBE, run(card))
        assertEquals(listOf(card), vm.bangCardsShown())
        assertEquals(listOf(card), vm.bangCardsInPane(pane))
        val before = commands.size
        agentStatus = "working"
        viewport = claudeScreen() + " · esc to interrupt"
        vm.resendConfirm?.let { vm.confirmResend() }
        assertEquals(BangState.QUEUED, run(card))
        vm.resendConfirm?.let { vm.confirmResend(); connected(1) }
        assertTrue(commands.drop(before).none { "'pane' 'run'" in it || "'send-text'" in it })
    }

    @Test fun aChosenCommandThatCantBeQueuedSaysSo() = fixture("claude", claudeScreen()) {
        var why: String? = null
        vm.runChosen(pane.copy(sessionId = "older"), BangCommands.plain("make test"), onRefused = { why = it })
        assertTrue("$why", why.orEmpty().startsWith("Not run"))
        assertTrue(vm.queued.isEmpty())
    }

    // 2.2.33: a command whose delivery was never confirmed, and what the agent's own log or screen then says about it.

    private val edge = "─".repeat(60)
    /** Claude Code 2.1.355 while another command runs, holding [commands] until its turn ends. */
    private fun holding(vararg commands: String) = "! sleep 25\n  ⎿  Running… (5s)\n\n" + commands.joinToString("\n\n") +
        "\n  ⎿  Queued · ctrl+enter to send now\n\n$edge\n❯ Press up to edit queued messages\n$edge\n  ⏵⏵ auto mode on (shift+tab to cycle) · esc to interrupt"
    private val askMake = TextItem("a1", "Please run `! make install`.")
    private fun Fixture.read(vararg items: Item, times: Map<String, Long> = emptyMap(), waiting: List<String> = emptyList()) =
        vm.readBangCards("bang", pane, items.toList(), times, waiting)
    private fun Fixture.uncertain(): BangCard {
        read(askMake)
        val card = vm.bangCards.cards.single()
        runExit = -2
        assertEquals(BangState.MAYBE, run(card))
        assertEquals("Run again shows", listOf(card), vm.bangCardsShown())
        runExit = 0
        return card
    }
    private fun Fixture.assertTaken() {
        assertTrue("no card: ${vm.bangCardsShown()}", vm.bangCardsShown().isEmpty() && vm.bangCardsInPane(pane).isEmpty())
        assertFalse(vm.waitingBangCard("bang", pane))
        assertTrue("no stuck row: ${vm.queued}", vm.queued.isEmpty())
        connected(3)
        assertEquals("sent once", 1, writes().size)
    }

    /** The cause of the stale card: the log shows the run, and "Run again" stayed. */
    @Test fun anUncertainCardClosesOnceTheAgentsLogShowsTheRun() = fixture("claude", claudeScreen()) {
        uncertain()
        read(askMake, UserItem("u1", "! make install"))
        assertTaken()
        // Moved to the background after 120 s, then complete: nothing comes back.
        read(askMake, UserItem("u1", "! make install"), NoteItem("n1", "Moved to the background (ID b1)"), TextItem("a2", "`! make install` is done."))
        assertTaken()
    }

    @Test fun anUncertainCardClosesOnceTheAgentHoldsTheCommand() = fixture("claude", claudeScreen()) {
        uncertain()
        read(askMake, waiting = claudeWaitingBangs(holding("! make other")))
        assertEquals("another command is no receipt", 1, vm.bangCardsShown().size)
        read(askMake, waiting = claudeWaitingBangs(holding("! make other", "! make install")))
        assertTaken()
    }

    /** The receipt comes late, after the request scrolled out of what is read. */
    @Test fun aLateReceiptClosesTheCardToo() = fixture("claude", claudeScreen()) {
        uncertain()
        read(TextItem("a8", "Working on it."))
        assertEquals(1, vm.bangCardsShown().size)
        read(TextItem("a8", "Working on it."), UserItem("u9", "! make install"))
        assertTaken()
    }

    @Test fun theNextCommandKeepsItsOwnCard() = fixture("claude", claudeScreen()) {
        val two = TextItem("a1", "Please run `! make install`.\n\nThen run `! make check`.")
        read(two)
        val (first, second) = listOf("make install", "make check").map { c -> vm.bangCards.cards.single { it.request.command == c } }
        runExit = -2
        assertEquals(BangState.MAYBE, run(first))
        runExit = 0
        read(two, UserItem("u1", "! make install"))
        assertEquals(listOf(second), vm.bangCardsShown())
        assertEquals(BangState.READY, vm.bangRun(second).state)
        assertTrue(vm.queued.isEmpty())
        assertEquals(1, writes().size)
        // The second waits behind the first in Claude: no card asks for it again, and nothing is sent twice.
        // The simulated screen draws a new command on top, so it starts without the first one.
        viewport = claudeScreen()
        assertEquals(BangState.RAN, run(second))
        assertEquals(2, writes().size)
        read(two, UserItem("u1", "! make install"), waiting = claudeWaitingBangs(holding("! make check")))
        assertTrue(vm.bangCardsShown().isEmpty())
        connected(3)
        assertEquals(2, writes().size)
    }

    @Test fun anotherCommandThatClaudeHoldsNeverClosesAnUncertainOne() = fixture("claude", claudeScreen()) {
        read(TextItem("a1", "Please run `! echo 'a b'`."))
        val card = vm.bangCards.cards.single()
        runExit = -2
        assertEquals(BangState.MAYBE, run(card))
        read(TextItem("a1", "Please run `! echo 'a b'`."), waiting = claudeWaitingBangs(holding("! echo 'ab'")))
        assertEquals("still offered", listOf(card), vm.bangCardsShown())
        assertEquals(1, vm.queued.size)
    }

    @Test fun theSameCommandAskedForAgainIsANewRequest() = fixture("claude", claudeScreen()) {
        uncertain()
        val ran = UserItem("u1", "! make install")
        read(askMake, ran)
        assertTaken()
        read(askMake, ran, TextItem("a2", "It failed. Please run it again:\n\n```\n! make install\n```"))
        assertEquals(BangState.READY, vm.bangRun(vm.bangCardsShown().single()).state)
        assertNull("nothing about an earlier run", vm.bangRun(vm.bangCardsShown().single()).note)
    }

    @Test fun afterARestartTheReceiptStillClosesTheCard() {
        for (receipt in listOf("log", "screen")) {
            fixture("claude", claudeScreen()) { uncertain() }
            fixture("claude", claudeScreen()) {
                read(askMake)
                val card = vm.bangCardsShown().single()
                assertTrue("it says that it may have run", vm.bangRun(card).note.orEmpty().contains("may already have run"))
                if (receipt == "log") read(askMake, UserItem("u1", "! make install"), times = mapOf("u1" to System.currentTimeMillis() + 1_000))
                else read(askMake, waiting = claudeWaitingBangs(holding("! make install")))
                assertTrue(receipt, vm.bangCardsShown().isEmpty() && vm.queued.isEmpty())
                read(askMake)
                assertTrue("$receipt: it stays closed", vm.bangCardsShown().isEmpty())
                connected(3)
                assertTrue(writes().isEmpty())
            }
            ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("run-cards", 0).edit().clear().commit()
        }
    }

    /** A typed command has no request to stand after: only a run that began after it was sent is its own. */
    @Test fun anUncertainTypedCommandLeavesTheQueueOnItsOwnReceiptOnly() = fixture("claude", claudeScreen()) {
        runExit = -2
        assertFalse(runTyped("! make install"))
        val row = vm.queued.single()
        assertTrue(row.mayHaveSent && row.sentAt > 0)
        val run = UserItem("u1", "! make install")
        read(run)
        read(run, times = mapOf("u1" to row.sentAt - 60_000))
        assertEquals("an earlier run", listOf(row), vm.queued)
        read(run, UserItem("u2", "! make install"), times = mapOf("u1" to row.sentAt - 60_000, "u2" to row.sentAt + 500))
        assertTaken()
    }

    @Test fun theNewClientChecksForTheCommandReceiptWithoutRunningItAgain() = fixture("claude", claudeScreen()) {
        onRun = {
            replaceClient()
            throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("reply lost"))
        }
        assertFalse(runTyped("! make test"))
        val row = vm.queued.single()
        assertTrue(row.mayHaveSent && row.recovering)
        replaceClient()
        inputResult = {
            ExecResult(0, """{"ok":true,"items":[{"t":"user","k":"new","text":"! make test","ts":${row.sentAt}}]}""", "")
        }
        connected(3) { vm.queued.isEmpty() }
        assertNull(vm.notice)
        assertTaken()
    }

    /** Typed at the computer, so the app sent nothing: while Claude holds it, no card offers a second run of it. */
    @Test fun aRequestTheAgentAlreadyHoldsShowsNoCardMeanwhile() = fixture("claude", claudeScreen()) {
        read(askMake)
        vm.recordPaneRead(holding("! make install"), "p1")
        assertTrue(vm.bangCardsShown().isEmpty() && vm.bangCardsInPane(pane).isEmpty())
        // Taken out of Claude's queue again: it still waits for you.
        vm.recordPaneRead(claudeScreen(), "p1")
        assertEquals(1, vm.bangCardsShown().size)
        assertTrue(writes().isEmpty())
    }

    /** What waits in the app's own queue was not sent yet, and a command that failed can be tried: neither is a receipt's to close. */
    @Test fun aReceiptNeverTakesACommandThatIsStillToGo() = fixture("claude", claudeScreen("half a message")) {
        read(askMake)
        val card = vm.bangCards.cards.single()
        assertEquals(BangState.QUEUED, run(card))
        read(askMake, waiting = listOf("! make install"))
        assertEquals(1, vm.queued.size)
        assertEquals(BangState.QUEUED, vm.bangRun(card).state)
    }

    // 2.2.33: a tap on Run always shows something, runs once, and its card closes.

    /** Every agent whose command runs in a new Command tab, and one that types it in its own box. */
    private val tabAgents = listOf("omp", "pi", "kiro", "vibe", "copilot", "hermes", "junie")
    private val askTest = "Please run `make test` yourself."
    /** A [fixture] on a phone that remembers no answered request, for several of them in one test. */
    private fun forgetful(agent: String, screen: String, block: Fixture.() -> Unit) {
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("run-cards", 0).edit().clear().commit()
        fixture(agent, screen, block)
    }

    @Test fun aTapRunsOnceInACommandTabAndTheCardCloses() {
        for (agent in tabAgents) for (busy in listOf(false, true)) forgetful(agent, "idle") {
            if (busy) { agentStatus = "working"; setPaneStatus(Status.WORKING) }
            val card = card(askTest)
            val opens = kotlinx.coroutines.CompletableDeferred<Unit>().also { inputHeld = it }
            vm.runBangCommand(card)
            assertEquals("$agent $busy: Running at once", BangState.SENDING, vm.bangRun(card).state)
            assertEquals("$agent $busy: and shown", listOf(card), vm.bangCardsShown())
            assertFalse("$agent $busy", vm.waitingBangCard("bang", pane))
            vm.runBangCommand(card)
            opens.complete(Unit)
            assertEquals("$agent $busy", BangState.RAN, settled(card))
            vm.runBangCommand(card)
            connected(2)
            assertEquals("$agent $busy: once", 1, inputs.size)
            assertTrue("$agent $busy: nothing typed into the agent", writes().isEmpty() && bangs().isEmpty())
            assertTrue("$agent $busy: closed", vm.bangCardsShown().isEmpty() && vm.bangCardsInPane(pane).isEmpty())
        }
    }

    /** 2.2.33: the same command asked for in an earlier reply, whose card you closed, gets a card and a run of its own. */
    @Test fun aCommandAskedForAgainInALaterReplyOpensANewCard() = forgetful("omp", "idle") {
        val ask = "Please run this one line:\n\n`! make x > out.txt && cp 'out.txt' kept`\n\nIt keeps a backup."
        val items = listOf(com.billmongan.herdrdroid.transcript.UserItem("u1", "one"), com.billmongan.herdrdroid.transcript.TextItem("a", ask))
        vm.readBangCards("bang", pane, items)
        val first = vm.bangCardsShown().single()
        vm.dismissBangCard(first)
        vm.readBangCards("bang", pane, items)
        assertTrue("closed", vm.bangCardsShown().isEmpty())
        vm.readBangCards("bang", pane, items + com.billmongan.herdrdroid.transcript.UserItem("u2", "two") + com.billmongan.herdrdroid.transcript.TextItem("b", ask))
        val again = vm.bangCardsShown().single()
        assertEquals(first.request.command, again.request.command)
        vm.runBangCommand(again)
        assertEquals(BangState.RAN, settled(again))
        assertEquals("once", 1, inputs.size)
        assertTrue("gone", vm.bangCardsShown().isEmpty())
    }

    @Test fun aTapWithTheLinkDownWaitsAndRunsOnceByItself() {
        for (agent in tabAgents) forgetful(agent, "idle") {
            vm.holdReconnectForTest()
            val card = card(askTest)
            link(Link.OFFLINE)
            assertEquals(agent, BangState.QUEUED, run(card))
            // It is not kept when the app closes, and says so.
            assertEquals(agent, "It runs by itself once the app is connected again. If the app closes first, the card asks again.", vm.bangRun(card).note)
            assertEquals("$agent: the card says so", listOf(card), vm.bangCardsShown())
            vm.runBangCommand(card)
            assertTrue(agent, inputs.isEmpty())
            connected(3)
            assertEquals(agent, BangState.RAN, vm.bangRun(card).state)
            assertEquals("$agent: once", 1, inputs.size)
            assertTrue(agent, vm.bangCardsShown().isEmpty())
        }
    }

    @Test fun aComposerTapWithTheLinkDownSaysThatItWaits() = forgetful("claude", claudeScreen()) {
        vm.holdReconnectForTest()
        val card = card(example)
        link(Link.OFFLINE)
        assertEquals(BangState.QUEUED, run(card))
        assertEquals("It runs by itself once the app is connected again. If the app closes first, the card asks again.", vm.bangRun(card).note)
        assertEquals(listOf(card), vm.bangCardsShown())
        connected()
        assertEquals(BangState.RAN, vm.bangRun(card).state)
        assertEquals(1, writes().size)
        assertTrue(vm.bangCardsShown().isEmpty())
    }

    /** Dismiss closes the card in every state. What did not start yet never starts, and the late answer brings no card back. */
    @Test fun dismissAlwaysCloses() {
        forgetful("omp", "idle") {
            vm.holdReconnectForTest()
            val card = card(askTest)
            link(Link.OFFLINE)
            assertEquals(BangState.QUEUED, run(card))
            vm.dismissBangCard(card)
            assertTrue(vm.bangCards.cards.isEmpty())
            connected(3)
            assertTrue("it never runs", inputs.isEmpty())
        }
        for (answer in listOf("""{"ok":true,"tab":"w1:t2","pane":"w1:p2"}""", """{"ok":false,"phase":"refused"}""", """{"ok":false,"phase":"command"}""")) forgetful("omp", "idle") {
            val card = card(askTest)
            inputResult = { ExecResult(0, answer, "") }
            val opens = kotlinx.coroutines.CompletableDeferred<Unit>().also { inputHeld = it }
            vm.runBangCommand(card)
            assertEquals(BangState.SENDING, vm.bangRun(card).state)
            vm.dismissBangCard(card)
            assertTrue(answer, vm.bangCards.cards.isEmpty())
            assertTrue(vm.notice.orEmpty(), vm.notice.orEmpty().contains("already on its way"))
            opens.complete(Unit)
            connected(3)
            vm.bangCards.seen("bang", pane, BangCommands.find(askTest), 2)
            assertTrue("$answer: it stays closed", vm.bangCards.cards.isEmpty())
            assertTrue("$answer: ${inputs.size}", inputs.size <= 1)
        }
    }

    /** The card on the screen is older than what the app knows: the tap runs nothing and says so. */
    @Test fun aTapOnACardThatIsGoneSaysSo() {
        forgetful("omp", "idle") {
            val card = card(askTest)
            vm.dismissBangCard(card)
            vm.runBangCommand(card)
            assertEquals("Not run: this request was answered or has changed.", vm.notice)
            assertTrue(inputs.isEmpty())
        }
        forgetful("omp", "idle") {
            val card = card(askTest)
            setPane(pane.copy(sessionId = "session-2"))
            vm.runBangCommand(card)
            assertEquals("Not run: that pane is gone or holds another session now.", vm.notice)
            assertTrue(inputs.isEmpty())
        }
    }

    /** Whatever holds a tab back for good, it does not wait forever, and an hour later nothing starts by surprise. */
    @Test fun aTapThatWaitedForAnHourNeedsAnother() = forgetful("omp", "idle") {
        vm.holdReconnectForTest()
        val card = card(askTest)
        link(Link.OFFLINE)
        assertEquals(BangState.QUEUED, run(card))
        val waits = vm.bangCards.runs.getValue(card.key)
        vm.bangCards.put(card, waits.copy(askedAt = android.os.SystemClock.elapsedRealtime() - 61 * 60_000L))
        connected(3)
        assertEquals(BangState.FAILED, vm.bangRun(card).state)
        assertTrue(vm.bangRun(card).note.orEmpty().contains("over an hour"))
        assertTrue(inputs.isEmpty())
    }

    internal class Fixture(agent: String, screen: String) : Herdr.Commands {
        /** Answers a command before the simulation does; [onRun] follows each command typed into the pane. */
        var intercept: (String) -> ExecResult? = { null }
        var onRun: () -> Unit = {}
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
        /** The same for the write of the "!" alone. */
        var bangExit = 0
        /** The link breaks while the "!" is written. */
        var bangBreaks = false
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

        /** Taps Run on [card] and waits until it is no longer on its way. */
        fun run(card: BangCard): BangState {
            vm.runBangCommand(card)
            // Advance the retry timer and give tmpScriptBytes time to finish on Dispatchers.IO.
            repeat(50) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
                if (vm.bangRun(card).state != BangState.SENDING) return vm.bangRun(card).state
                Thread.sleep(20)
            }
            error("still sending")
        }

        /** How [card] stands once nothing of it is on its way or waits any more. */
        fun settled(card: BangCard): BangState {
            connected(8) { vm.bangRun(card).state.let { it != BangState.QUEUED && it != BangState.SENDING } }
            return vm.bangRun(card).state
        }

        fun runTyped(text: String): Boolean = runTypedWith(pane, text)

        /** True when the command went: its queue row is gone. */
        fun runTypedWith(shown: Pane, text: String): Boolean {
            var sent = false
            runTypedBangCommand(vm, shown, text) { sent = true }
            repeat(50) {
                shadowOf(Looper.getMainLooper()).idle()
                if (vm.queued.none { it.inFlight() }) return sent && vm.queued.isEmpty()
                Thread.sleep(20)
            }
            return false
        }
        /** Why the typed command's row still waits (2.2.20: on the row, never a toast). */
        fun rowNote(): String { assertNull(vm.notice); return vm.queued.single().note.orEmpty() }

        val inputs = mutableListOf<Pair<String, String>>()
        /** The computer answers a new Command tab only once this is done, however fast the simulation is. */
        var inputHeld: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var inputExit: Int? = null
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            assertTrue(connection === expectedConnection)
            if (" approval-code " in command) return codeTool.answer(command, input.decodeToString())
            inputs += command to input.decodeToString()
            inputHeld?.await()
            inputExit?.let { return ExecResult(it, "", "the computer is busy") }
            return inputResult()
        }
        var inputResult = { ExecResult(0, """{"ok":true,"tab":"w1:t2","pane":"w1:p2"}""", "") }

        /** 2.3.0: the server's code tool, and its side of Run as me: the command lines and the requests that came. */
        val codeTool = FakeCodeTool().apply { active = "s1" }
        val asMeLines = mutableListOf<String>()
        val asMe = mutableListOf<org.json.JSONObject>()
        /** How command [Int] of a request ends. */
        var asMeReply: (Int) -> ExecResult = { ExecResult(0, "", "") }
        /** Runs the app's own command line for real instead. */
        var asMeForReal: (suspend (String, kotlinx.coroutines.channels.ReceiveChannel<String>, (String) -> Unit) -> Int)? = null
        override suspend fun terminal(command: String, expectedConnection: Any, typed: kotlinx.coroutines.channels.ReceiveChannel<String>, onText: (String) -> Unit): Int {
            assertTrue(connection === expectedConnection)
            asMeLines += command
            asMeForReal?.let { return it(command, typed, onText) }
            typed.receive()
            val ask = org.json.JSONObject(typed.receive()).also { asMe += it }
            if (ask.getString("code") != codeTool.codeOf("s1")) { onText("{\"no\":\"code\",\"exit\":7}\n"); return 0 }
            onText("\n{\"ok\":true}\n")
            for (i in 0 until ask.getJSONArray("steps").length()) {
                if (i > 0 && typed.receive() != "go") return 0
                val r = asMeReply(i)
                onText(org.json.JSONObject().put("out", r.out).toString() + "\n" + org.json.JSONObject().put("exit", r.exit) + "\n")
                if (r.exit != 0) return 0
            }
            return 0
        }

        fun replaceClient() {
            field("herdr").set(vm, Herdr(ssh, server.herdrPath, Backend.TUI, null, this))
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

        /** Connected again, with several passes of the queue's check. [until] stops early once it holds, so a test never races the queue's own cadence. */
        fun connected(passes: Int = 4, until: (() -> Boolean)? = null) = repeat(passes) {
            link(Link.CONNECTED)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3_200))
            repeat(20) { Thread.sleep(5); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
            if (until != null && until()) return
        }

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            intercept(command)?.let { return it }
            if (" find-tool " in command) return codeTool.find(command, true)
            val data = when {
                "'pane' 'get'" in command -> """{"result":{"pane":{"pane_id":"${pane.id}","workspace_id":"w1",
                    "tab_id":"tab","agent":"$paneAgent","agent_status":"$agentStatus",
                    "agent_session":{"kind":"id","agent":"$paneAgent","value":"${pane.sessionId}"},"cwd":"/fixture","terminal_id":"${pane.terminalId}",
                    "scroll":{"offset_from_bottom":0}}}}"""
                "'pane' 'read'" in command -> if (readsFail) throw com.billmongan.herdrdroid.ssh.LinkDown(java.io.IOException("gone")) else viewport
                "'agent' 'prompt'" in command -> ""
                "'pane' 'run'" in command || "'pane' 'send-keys'" in command || "'pane' 'send-text'" in command -> {
                    sim.write(command)
                    if ("'pane' 'run'" in command) {
                        kotlin.coroutines.coroutineContext[com.billmongan.herdrdroid.ssh.SendTrace]?.started = true
                        onRun()
                    }
                    if (bangBreaks && "'pane' 'send-text'" in command) throw java.io.IOException("broken pipe")
                    ""
                }
                else -> error("Unexpected command: $command")
            }
            return ExecResult(if ("'pane' 'run'" in command) runExit else if ("'pane' 'send-text'" in command) bangExit else 0, data, "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }

    /**
     * 2.2.20: on a narrow pane a long command wraps, so the card's check reads it across rows. The command must still count
     * as shown: the first 40 characters are no longer one row, and the check that looks on one row alone says "may have run".
     */
    @Test fun aWrappedCommandStillCountsAsRun() {
        for (columns in listOf(30, 40, 60)) {
            for (spaces in listOf(" ", "  ")) {
                fixture("claude", claudeScreen()) {
                    val command = "! " + spaces + "python3 -I /path/to/credits.py anthropic=100 && ~/bin/tool --restart"
                    val card = card(command)
                    // No output yet: the command sits above the box, wrapped at this pane's width, the way a narrow pane shows it.
                    viewport = wrap(command, columns) + "\n" + claudeScreen()
                    assertTrue("at $columns columns with '$spaces': $viewport", bangCommandShown(viewport, command.removePrefix("!").trim(), "claude"))
                }
            }
        }
    }

    /** An older command, above the newest "!" entry, is not the one that was just run. */
    @Test fun anOlderCommandDoesNotCountAsRun() = fixture("claude", claudeScreen()) {
        val older = "! python3 -I /path/to/credits.py anthropic=100"
        val newer = "! make test"
        val card = card(newer)
        viewport = wrap(older, 30) + "\n" + wrap(newer, 30) + "\n" + claudeScreen()
        assertFalse(bangCommandShown(viewport, older.removePrefix("!").trim(), "claude"))
    }

    /** [text] as a pane of [columns] shows it: hard wrapped, the rows after the first indented by two, as Claude Code draws a long command. */
    private fun wrap(text: String, columns: Int): String =
        text.chunked(columns).joinToString("\n  ")
}
