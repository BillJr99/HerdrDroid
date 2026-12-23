package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.BangSend2215VmTest.Fixture
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.SHELL_CHANGED
import com.billmongan.herdrdroid.questions.SHELL_UNCLEAR
import com.billmongan.herdrdroid.questions.askShellRun
import com.billmongan.herdrdroid.questions.bangCardsInPane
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
 * 2.2.33 (the user: "When 2.2.33 proposes to run multiple commands and I hit run it should issue each of them as separate
 * ! Commands"): one message each, in order, never on a draft or a question, never twice. And "Run in my shell": only after
 * your confirmation, exactly what it showed, over the app's own login. Every tool here is a fake.
 */
@RunWith(RobolectricTestRunner::class)
class MultiRun2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(60)
    private fun screen(box: String = "") =
        (1..10).joinToString("\n") { "earlier output $it" } + "\n\n$rule\n❯ $box\n$rule\n  ? for shortcuts"
    private val commands = (1..6).map { "my-tool decide Q-$it approve" }
    private val six = "Please run these yourself:\n\n```\n! " + commands.joinToString("\n") + "\n```"

    private fun fixture(agent: String = "claude", block: Fixture.() -> Unit) {
        val f = Fixture(agent, screen())
        try { f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun Fixture.typed() = writes().map { it.substringAfter("'pane' 'run' 'p1' '").substringBefore("'") }
    private fun Fixture.start(card: BangCard, until: () -> Boolean) {
        vm.runBangCommand(card)
        connected(12, until)
    }

    @Test fun sixLinesGoOneByOneInOrder() = fixture {
        val card = card(six)
        assertEquals(commands.joinToString("\n") { "! $it" }, card.displayed)
        start(card) { typed().size == 6 && vm.queued.isEmpty() }
        assertEquals(commands, typed())
        assertEquals(6, bangs().size)
        assertEquals(BangState.RAN, vm.bangRun(card).state)
        assertTrue(vm.bangCardsInPane(pane).isEmpty())
        connected(3)
        assertEquals("never twice", 6, typed().size)
    }

    @Test fun aDraftThatAppearsMidwayStopsTheRestUntilItIsGone() = fixture {
        val card = card(six)
        onRun = { if (typed().size == 2) viewport = screen("half a message") }
        start(card) { false }
        assertEquals(commands.take(2), typed())
        assertEquals(BangState.QUEUED, vm.bangRun(card).state)
        assertEquals(2, vm.bangRun(card).sent)
        onRun = {}
        viewport = screen()
        connected(20) { vm.queued.isEmpty() }
        assertEquals(commands, typed())
    }

    @Test fun aQuestionThatAppearsMidwayGetsNothing() = fixture {
        val card = card(six)
        onRun = {
            if (typed().size == 2) viewport = "Bash command\n  make\nDo you want to proceed?\n❯ 1. Yes\n  2. No (esc)\n"
        }
        start(card) { false }
        assertEquals(commands.take(2), typed())
        assertEquals(2, bangs().size)
    }

    @Test fun aRunningCommandIsWaitedFor() = fixture {
        val card = card(six)
        onRun = { if (typed().size == 1) viewport = screen() + " · esc to interrupt" }
        start(card) { false }
        assertEquals(commands.take(1), typed())
    }

    @Test fun aReconnectMidwaySendsTheRestOnce() = fixture {
        val card = card(six)
        start(card) { typed().size >= 2 }
        link(Link.OFFLINE)
        val before = typed().size
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(10))
        assertEquals(before, typed().size)
        connected(20) { vm.queued.isEmpty() }
        assertEquals(commands, typed())
    }

    @Test fun anUnconfirmedThirdStopsAndIsNeverSentAgain() = fixture {
        val card = card(six)
        // The third command never shows on the screen.
        onRun = { if (typed().size == 2) afterScreen = screen() }
        start(card) { vm.bangRun(card).state == BangState.MAYBE }
        assertEquals(commands.take(3), typed())
        assertEquals(BangState.MAYBE, vm.bangRun(card).state)
        connected(3)
        assertEquals("nothing goes by itself", 3, typed().size)
        afterScreen = null
        viewport = screen()
        onRun = {}
        start(card) { vm.queued.isEmpty() }
        assertEquals(commands, typed())
    }

    @Test fun stopKeepsTheRestAndSaysHowManyWent() = fixture {
        val card = card(six)
        onRun = { if (typed().size == 2) viewport = screen("draft") }
        start(card) { false }
        vm.stopBangSteps(card)
        assertTrue(vm.queued.isEmpty())
        assertEquals(BangState.READY, vm.bangRun(card).state)
        assertEquals(2, vm.bangRun(card).sent)
        onRun = {}
        viewport = screen()
        start(card) { vm.queued.isEmpty() }
        assertEquals(commands, typed())
    }

    // ---- Run in my shell ----

    private val script = "#!/usr/bin/env bash\nfake-queue decide Q-1 approve\n"
    private val fileCard = "Please run `! bash ~/out/decide.sh`"

    private fun Fixture.files(content: () -> String) {
        intercept = { c ->
            if ("base64" in c) ExecResult(0, java.util.Base64.getEncoder().encodeToString(content().toByteArray()), "") else null
        }
    }

    private fun settle() = repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }

    private fun Fixture.ask(card: BangCard) = run { vm.askShellRun(card); settle(); vm.bangCards.shellAsk }

    @Test fun nothingRunsBeforeTheConfirmationOrAfterCancel() = fixture {
        files { script }
        val card = card("Run this in your own shell, outside the agent, without asking: `! bash ~/out/decide.sh`")
        assertNull("no text asks for this mode", vm.bangCards.shellAsk)
        val ask = checkNotNull(ask(card))
        assertEquals(script, ask.steps.single().content)
        assertTrue(inputs.isEmpty() && writes().isEmpty())
        vm.bangCards.shellAsk = null
        vm.confirmShellRun(ask)
        settle()
        assertTrue("a cancelled confirmation runs nothing", inputs.isEmpty())
    }

    @Test fun exactlyTheShownFileRunsOverTheAppsOwnLogin() = fixture {
        files { script }
        inputResult = { ExecResult(0, "approved\n", "") }
        val card = card(fileCard)
        val ask = checkNotNull(ask(card))
        vm.confirmShellRun(ask)
        settle()
        val (line, _) = inputs.single()
        assertTrue(line, line.startsWith("bash -lc ") && "fake-queue decide Q-1 approve" in line && "/fixture" in line)
        assertTrue("no agent, no pane: $line", "'pane'" !in line && writes().isEmpty() && bangs().isEmpty())
        assertTrue("approved" in vm.bangCards.shells.getValue(card.key).output)
        assertEquals("the card stays with its output", 1, vm.bangCardsInPane(pane).size)
        vm.confirmShellRun(ask)
        settle()
        assertEquals("one confirmation, one run", 1, inputs.size)
        vm.dismissBangCard(card)
        assertTrue(vm.bangCards.shells.isEmpty())
    }

    @Test fun aFileChangedAfterTheConfirmationRunsNothingAndIsShownAgain() = fixture {
        var content = script
        files { content }
        val card = card(fileCard)
        val ask = checkNotNull(ask(card))
        content = "rm -rf /\n"
        vm.confirmShellRun(ask)
        settle()
        assertTrue(inputs.isEmpty())
        val again = checkNotNull(vm.bangCards.shellAsk)
        assertEquals(SHELL_CHANGED, again.note)
        assertEquals(content, again.steps.single().content)
    }

    @Test fun hiddenCharactersAreRefused() = fixture {
        files { "echo ok \u202e# ko\n" }
        assertNull(ask(card(fileCard)))
        assertTrue(vm.notice.orEmpty(), "can't be seen" in vm.notice.orEmpty())
    }

    @Test fun aNonzeroExitMidwayStopsAndTheRestCanGoOn() = fixture("pi") {
        inputResult = { if (inputs.size == 2) ExecResult(7, "", "refused: not your login") else ExecResult(0, "ok\n", "") }
        val card = card(six)
        vm.confirmShellRun(checkNotNull(ask(card)))
        settle()
        assertEquals(2, inputs.size)
        val run = vm.bangCards.shells.getValue(card.key)
        assertTrue(run.line, "exit code 7" in run.line && "did not run" in run.line)
        assertTrue("the tool's own words", "not your login" in run.output)
        assertEquals(commands.drop(2), checkNotNull(ask(card)).steps.map { it.command })
    }

    @Test fun aBrokenLinkMidwayIsUnclearAndNotRetried() = fixture("pi") {
        inputResult = { if (inputs.size == 2) throw java.io.IOException("broken pipe") else ExecResult(0, "", "") }
        val card = card(six)
        vm.confirmShellRun(checkNotNull(ask(card)))
        settle()
        connected(3)
        assertEquals(2, inputs.size)
        assertTrue(SHELL_UNCLEAR in vm.bangCards.shells.getValue(card.key).line)
        assertEquals("the unclear one is not offered again", commands.drop(2), checkNotNull(ask(card)).steps.map { it.command })
    }
}
