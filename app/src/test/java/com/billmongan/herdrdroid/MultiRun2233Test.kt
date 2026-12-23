package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.SHELL_CHANGED
import com.billmongan.herdrdroid.questions.SHELL_UNCLEAR
import com.billmongan.herdrdroid.questions.askShellRun
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.questions.bangRun
import com.billmongan.herdrdroid.questions.confirmShellRun
import com.billmongan.herdrdroid.questions.dismissBangCard
import com.billmongan.herdrdroid.questions.runBangCommand
import com.billmongan.herdrdroid.questions.stopBangSteps
import com.billmongan.herdrdroid.ssh.ExecResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.33 (the user: "When 2.2.33 proposes to run multiple tools and I hit run it should issue each of them as separate
 * ! Commands"): one message each, in order, never on a draft or a question, never twice. And "Run as me" ("Run in my shell"
 * before 2.3.0): only after your code, exactly what the form showed, over the app's own login. Every tool here is a fake.
 */
@RunWith(RobolectricTestRunner::class)
class MultiRun2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(60)
    private fun screen(box: String = "") =
        (1..10).joinToString("\n") { "earlier output $it" } + "\n\n$rule\n❯ $box\n$rule\n  ? for shortcuts"
    private val tools = (1..6).map { "my-tool decide Q-$it approve" }
    private val six = "Please run these yourself:\n\n```\n! " + tools.joinToString("\n") + "\n```"

    private fun fixture(agent: String = "claude", block: Fixture.() -> Unit) {
        val f = Fixture(agent, screen())
        try { f.onRun = { f.then() }; f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The pane after a command: every command typed so far, the newest lowest as an agent draws them, over [next]. */
    private fun Fixture.then(next: String = screen()) { viewport = typed().joinToString("") { "! $it\n  \u23bf  ok\n" } + next }

    private fun Fixture.typed() = writes().map { it.substringAfter("'pane' 'run' 'p1' '").substringBefore("'") }
    private fun Fixture.start(card: BangCard, until: () -> Boolean) {
        vm.runBangCommand(card)
        connected(12, until)
    }

    @Test fun sixLinesGoOneByOneInOrder() = fixture {
        val card = card(six)
        assertEquals(tools.joinToString("\n") { "! $it" }, card.displayed)
        start(card) { typed().size == 6 && vm.queued.isEmpty() }
        assertEquals(tools, typed())
        assertEquals(6, bangs().size)
        assertEquals(BangState.RAN, vm.bangRun(card).state)
        assertTrue(vm.bangCardsInPane(pane).isEmpty())
        connected(3)
        assertEquals("never twice", 6, typed().size)
    }

    @Test fun aDraftThatAppearsMidwayStopsTheRestUntilItIsGone() = fixture {
        val card = card(six)
        onRun = { then(if (typed().size == 2) screen("half a message") else screen()) }
        start(card) { false }
        assertEquals(tools.take(2), typed())
        assertEquals(BangState.QUEUED, vm.bangRun(card).state)
        assertEquals(2, vm.bangRun(card).sent)
        onRun = { then() }
        then()
        connected(20) { vm.queued.isEmpty() }
        assertEquals(tools, typed())
    }

    @Test fun aQuestionThatAppearsMidwayGetsNothing() = fixture {
        val card = card(six)
        onRun = {
            then(if (typed().size == 2) "Bash command\n  make\nDo you want to proceed?\n❯ 1. Yes\n  2. No (esc)\n" else screen())
        }
        start(card) { false }
        assertEquals(tools.take(2), typed())
        assertEquals(2, bangs().size)
    }

    @Test fun aRunningCommandIsWaitedFor() = fixture {
        val card = card(six)
        onRun = { then(screen() + " · esc to interrupt") }
        start(card) { false }
        assertEquals(tools.take(1), typed())
    }

    @Test fun aReconnectMidwaySendsTheRestOnce() = fixture {
        val card = card(six)
        // A draft holds the third back, so that no command is on its way when the connection goes: that one would be unclear.
        onRun = { then(if (typed().size == 2) screen("half a message") else screen()) }
        start(card) { false }
        assertEquals(2 to BangState.QUEUED, vm.bangRun(card).sent to vm.bangRun(card).state)
        link(Link.OFFLINE)
        onRun = { then() }
        then()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        assertEquals(tools.take(2), typed())
        link(Link.CONNECTED)
        // The queue sleeps until the connection's state is announced. In the app its screen does that; a test has none.
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        connected(20) { vm.queued.isEmpty() }
        assertEquals(tools, typed())
    }

    @Test fun anUnconfirmedThirdStopsAndIsNeverSentAgain() = fixture {
        val card = card(six)
        // The third command never shows on the screen.
        onRun = { if (typed().size < 3) then() else viewport = screen() }
        start(card) { vm.bangRun(card).state == BangState.MAYBE }
        assertEquals(tools.take(3), typed())
        assertEquals(BangState.MAYBE, vm.bangRun(card).state)
        connected(3)
        assertEquals("nothing goes by itself", 3, typed().size)
        onRun = { then() }
        then()
        start(card) { vm.queued.isEmpty() }
        assertEquals(tools, typed())
    }

    @Test fun stopKeepsTheRestAndSaysHowManyWent() = fixture {
        val card = card(six)
        onRun = { then(if (typed().size == 2) screen("draft") else screen()) }
        start(card) { false }
        vm.stopBangSteps(card)
        assertTrue(vm.queued.isEmpty())
        assertEquals(BangState.READY, vm.bangRun(card).state)
        assertEquals(2, vm.bangRun(card).sent)
        onRun = { then() }
        then()
        start(card) { vm.queued.isEmpty() }
        assertEquals(tools, typed())
    }

    @Test fun aWaitingCommandCanBeTakenBackAndKeepsItsCard() = fixture {
        viewport = screen("half a message")
        val card = card("Run `! make test` yourself.")
        start(card) { false }
        vm.stopBangSteps(card)
        assertTrue(vm.queued.isEmpty() && writes().isEmpty())
        assertEquals(BangState.READY, vm.bangRun(card).state)
        assertEquals(1, vm.bangCardsInPane(pane).size)
    }

    private fun settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }

    /** The reported case: on an Oh My Pi pane Run must start the command and close the card. */
    @Test fun anOmpCardRunsAndGoesAway() = fixture("omp") {
        val card = card("Please run `! make test`")
        vm.runBangCommand(card)
        settle()
        assertEquals(1, inputs.size)
        assertEquals(BangState.RAN, vm.bangRun(card).state)
        assertTrue(vm.bangCardsInPane(pane).isEmpty())
    }

    // ---- Which text asks ----

    /** The reported miss: a command in a span on its own line, under a paragraph that ends in a colon. */
    @Test fun aSpanOnItsOwnLineUnderAColonGetsACard() {
        val command = "cd ~/proxy-folder && cp -p settings.json settings.json.before-threads && jq '.server.threads=64' settings.json.before-threads > settings.json && ~/bin/my-redeploy --restart"
        for (lead in listOf(
            "This raises the limit to 64 without showing any keys, keeps a backup, and restarts the proxy, which briefly interrupts the panes:",
            "The number is in the settings file that holds your keys, which I'm not allowed to open, so please run this one line:",
        )) {
            val message = "**What it is:** a program.\n\n$lead\n\n`! $command`\n\nIt shows no keys. After that, I'll restart the sweep."
            val found = BangCommands.requests(listOf(TextItem("t", message)))
            assertEquals(lead, listOf(command), found.map { it.command })
            assertEquals(listOf("! $command"), found.single().typed)
        }
    }

    @Test fun aConsoleBlockRunsItsPromptLinesAndNeverItsOutput() {
        val found = BangCommands.find("Run this:\n\n```console\n$ make\nbuilt ok\n$ make test \\\n  all\n3 passed\n```")
        assertEquals(listOf("make", "make test all"), found.single().steps)
    }

    // ---- Run as me ----

    private val script = "#!/usr/bin/env bash\nfake-queue decide Q-1 approve\n"
    private val fileCard = "Please run `! bash ~/out/decide.sh`"

    private fun Fixture.files(content: () -> String) {
        intercept = { c ->
            if ("base64" in c) ExecResult(0, java.util.Base64.getEncoder().encodeToString(content().toByteArray()), "") else null
        }
    }

    private fun settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }

    private fun Fixture.ask(card: BangCard) = run { vm.changeRunAsMe(card.serverId, true); vm.askShellRun(card); settle(); vm.bangCards.shellAsk }
    private val Fixture.code get() = codeTool.codeOf("s1")

    /** Your shell may answer the queue, so what an agent wrote does not get there. */
    @Test fun aScriptThatNamesTheApprovalToolDoesNotRun() = fixture {
        files { "#!/usr/bin/env bash\necho one\ndemo-ask-queue decide Q-1 approve\n" }
        val card = card(fileCard)
        assertNull(ask(card))
        assertEquals(com.billmongan.herdrdroid.herdr.SHELL_APPROVAL, vm.bangCards.shells.getValue(card.key).line)
        assertTrue(inputs.isEmpty())
    }

    @Test fun nothingRunsBeforeTheConfirmationOrAfterCancel() = fixture {
        files { script }
        val card = card("Please run this yourself in your own shell, outside the agent: `! bash ~/out/decide.sh`")
        assertNull("no text asks for this mode", vm.bangCards.shellAsk)
        val ask = checkNotNull(ask(card))
        assertEquals(script, ask.steps.single().content)
        assertTrue(asMe.isEmpty() && inputs.isEmpty() && writes().isEmpty())
        vm.bangCards.shellAsk = null
        vm.confirmShellRun(ask, code)
        settle()
        assertTrue("a cancelled confirmation runs nothing", asMe.isEmpty())
    }

    @Test fun exactlyTheShownFileRunsOverTheAppsOwnLogin() = fixture {
        files { script }
        asMeReply = { ExecResult(0, "approved\n", "") }
        val card = card(fileCard)
        val ask = checkNotNull(ask(card))
        vm.confirmShellRun(ask, code)
        settle()
        assertEquals("/fixture", asMe.single().getString("folder"))
        val step = asMe.single().getJSONArray("steps").getJSONObject(0)
        assertEquals(script, step.getString("script"))
        assertEquals("exec bash -c \"\$1\" ~/out/decide.sh", step.getString("line"))
        assertTrue("no agent, no pane", "'pane'" !in asMeLines.single() && writes().isEmpty() && bangs().isEmpty())
        assertTrue("approved" in vm.bangCards.shells.getValue(card.key).output)
        assertEquals("the card stays with its output", 1, vm.bangCardsInPane(pane).size)
        vm.confirmShellRun(ask, code)
        settle()
        assertEquals("one confirmation, one run", 1, asMe.size)
        vm.dismissBangCard(card)
        assertTrue(vm.bangCards.shells.isEmpty())
    }

    @Test fun aFileChangedAfterTheConfirmationRunsNothingAndIsShownAgain() = fixture {
        var content = script
        files { content }
        val card = card(fileCard)
        val ask = checkNotNull(ask(card))
        content = "rm -rf /\n"
        vm.confirmShellRun(ask, code)
        settle()
        assertTrue(asMe.isEmpty())
        val again = checkNotNull(vm.bangCards.shellAsk)
        assertEquals(SHELL_CHANGED, again.note)
        assertEquals(content, again.steps.single().content)
    }

    @Test fun aScriptThatNamesAnApprovalToolIsNotRunAsYou() = fixture {
        files { "#!/bin/sh\nask-queue answer 123456 yes 1\n" }
        val card = card(fileCard)
        assertNull(ask(card))
        assertEquals(com.billmongan.herdrdroid.herdr.SHELL_APPROVAL, vm.bangCards.shells.values.single().line)
        assertTrue("nothing ran", asMe.isEmpty() && inputs.isEmpty() && writes().isEmpty())
        assertTrue("Run stays", vm.bangCardsShown().single().runnable)
    }

    @Test fun aScriptLongerThanWhatCanBeReadIsNotRunAsYou() = fixture {
        files { "echo ok\n".repeat(10_000) }
        assertNull(ask(card(fileCard)))
        assertEquals(com.billmongan.herdrdroid.herdr.SHELL_UNREADABLE, vm.bangCards.shells.values.single().line)
    }

    @Test fun hiddenCharactersAreRefused() = fixture {
        files { "echo ok \u202e# ko\n" }
        assertNull(ask(card(fileCard)))
        assertTrue("can't be seen" in vm.bangCards.shells.values.single().line)
    }

    @Test fun aNonzeroExitMidwayStopsAndTheRestCanGoOn() = fixture("pi") {
        asMeReply = { if (it == 1) ExecResult(7, "refused: not your login", "") else ExecResult(0, "ok\n", "") }
        val card = card(six)
        vm.confirmShellRun(checkNotNull(ask(card)), code)
        settle()
        assertEquals("one code for all of them", 1, asMe.size)
        val run = vm.bangCards.shells.getValue(card.key)
        assertTrue(run.line, "exit code 7" in run.line && "did not run" in run.line)
        assertTrue("the tool's own words", "not your login" in run.output)
        assertEquals(tools.drop(2), checkNotNull(ask(card)).steps.map { it.command })
    }

    @Test fun aBrokenLinkMidwayIsUnclearAndNotRetried() = fixture("pi") {
        asMeReply = { if (it == 1) throw java.io.IOException("broken pipe") else ExecResult(0, "", "") }
        val card = card(six)
        vm.confirmShellRun(checkNotNull(ask(card)), code)
        settle()
        connected(3)
        assertEquals("never a second try", 1, asMe.size)
        assertTrue(SHELL_UNCLEAR in vm.bangCards.shells.getValue(card.key).line)
        assertEquals("the unclear one is not offered again", tools.drop(2), checkNotNull(ask(card)).steps.map { it.command })
    }
}
