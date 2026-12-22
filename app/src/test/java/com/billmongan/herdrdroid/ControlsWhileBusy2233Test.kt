package com.billmongan.herdrdroid

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.PaneControl
import com.billmongan.herdrdroid.herdr.PaneControls
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.takesWhileWorking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: model, thinking and mode changes on a busy pane: applied at once where the agent takes them, a waiting row elsewhere. */
@RunWith(AndroidJUnit4::class)
class ControlsWhileBusy2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val rig = ControlRig(vm)
    private val w = "w1:p1"

    @After fun close() = rig.close()

    private fun box(agent: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/live-2026-11-20-composer/empty.ansi")).readText().replace("\r", "")

    private fun open(agent: String, status: Status, screen: String = box(agent)) { vm.menuWaitPollMs = 300; rig.open(agent, status, screen) }
    private fun row() = vm.controlRows(w).single()
    private fun nothingWritten() = assertTrue("${rig.writes()}", rig.writes().isEmpty())

    private val atOnce = listOf("claude", "codex", "grok", "agy", "vibe", "opencode", "muse", "pi", "omp")
    private val waits = listOf("hermes", "kiro", "copilot")

    // ---- Per agent -----------------------------------------------------------------------------

    @Test fun whatEachAgentTakesWhileItWorks() {
        for (a in atOnce) assertTrue(a, takesWhileWorking(a, PaneControl.MODEL, "/model x"))
        for (a in listOf("claude", "codex", "grok", "agy", "muse", "pi", "omp")) assertTrue(a, takesWhileWorking(a, PaneControl.THINKING))
        for (a in listOf("claude", "codex", "grok", "agy", "vibe", "opencode")) assertTrue(a, takesWhileWorking(a, PaneControl.MODE))
        assertFalse(takesWhileWorking("omp", PaneControl.MODE))
        for (a in listOf("kiro", "copilot", "junie", "freehand", "gemini", null)) for (c in PaneControl.entries) assertFalse("$a $c", takesWhileWorking(a, c))
        for (a in atOnce) assertFalse(a, takesWhileWorking(a, PaneControl.SESSION))
        assertTrue(takesWhileWorking("hermes", PaneControl.MODEL, "/model sample"))
        assertFalse(takesWhileWorking("hermes", PaneControl.MODEL, "/model"))
        assertFalse(takesWhileWorking("hermes", PaneControl.THINKING, "/reasoning high"))
    }

    private fun goes(agent: String, status: Status) {
        open(agent, status)
        vm.runCommand(w, "/model sample")
        rig.settle(12)
        assertTrue("$agent $status: ${vm.error} ${vm.menuWaitWhy(w)}", rig.writes().any { "/model sample" in it })
        assertFalse(agent, vm.menuActionWaiting(w))
        assertNull("$agent: ${vm.error}", vm.error)
    }
    @Test fun claudeWorking() = goes("claude", Status.WORKING)
    @Test fun codexWorking() = goes("codex", Status.WORKING)
    @Test fun grokWorking() = goes("grok", Status.WORKING)
    @Test fun agyWorking() = goes("agy", Status.WORKING)
    @Test fun vibeWorking() = goes("vibe", Status.WORKING)
    @Test fun opencodeWorking() = goes("opencode", Status.WORKING)
    @Test fun museWorking() = goes("muse", Status.WORKING)
    @Test fun piWorking() = goes("pi", Status.WORKING)
    @Test fun ompWorking() = goes("omp", Status.WORKING)
    @Test fun kiroIdle() = goes("kiro", Status.IDLE)
    @Test fun copilotIdle() = goes("copilot", Status.IDLE)
    @Test fun hermesIdle() = goes("hermes", Status.IDLE)

    /** Working: a row. Idle: it goes by itself, once. */
    private fun waitsForTheTurn(agent: String) {
        open(agent, Status.WORKING)
        vm.runCommand(w, "/model")
        rig.settle(8)
        nothingWritten()
        assertNull("$agent: ${vm.error}", vm.error)
        assertEquals("Open the model list", row().what)
        assertTrue(row().why, row().why.contains("is working"))
        assertTrue(vm.canStopFor(row(), w))
        rig.status(Status.IDLE)
        rig.settle(12)
        assertEquals("$agent: ${vm.error} ${vm.menuWaitWhy(w)}", 1, rig.writes().count { "/model" in it })
        assertFalse(vm.menuActionWaiting(w))
    }
    @Test fun hermesWaitsWithItsList() = waitsForTheTurn("hermes")
    @Test fun kiroWaits() = waitsForTheTurn("kiro")
    @Test fun copilotWaits() = waitsForTheTurn("copilot")

    @Test fun noAgentGetsAChangeOverAnOpenQuestion() {
        for (agent in atOnce + waits) {
            open(agent, Status.NEEDS_YOU)
            vm.runCommand(w, "/model sample")
            rig.settle(4)
            nothingWritten()
            assertTrue("$agent ${row().why}", row().why.contains("waiting for an answer"))
            assertFalse("no turn to end", vm.canStopFor(row(), w))
            assertNull("$agent: ${vm.error}", vm.error)
            vm.cancelControlWait(row().key)
            assertTrue(vm.controlRows(w).isEmpty())
        }
    }

    // ---- The wait ------------------------------------------------------------------------------

    @Test fun aLostLinkALockAndTimeAwayHoldItAndThenItGoes() {
        open("claude", Status.IDLE)
        rig.state("link", Link.RECONNECTING)
        vm.runCommand(w, "/model sample")
        rig.settle(4)
        nothingWritten()
        assertEquals("Change the model to sample", row().what)
        rig.state("locked", true)
        rig.state("link", Link.CONNECTED)
        rig.settle(4)
        nothingWritten()
        assertTrue(vm.menuActionWaiting(w))
        rig.state("locked", false)
        rig.settle(12)
        assertEquals("${vm.error} ${vm.menuWaitWhy(w)}", 1, rig.prompts().size)
        assertFalse(vm.menuActionWaiting(w))
    }

    @Test fun theNewestChoiceReplacesTheOlderOneOfItsKind() {
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model first")
        vm.runCommand(w, "/model second")
        vm.setThinking(w, "high")
        rig.settle(3)
        assertEquals(listOf("Change the model to second", "Change the thinking level to high"), vm.controlRows(w).map { it.what })
        rig.status(Status.IDLE)
        rig.settle(60)
        assertEquals("${rig.writes()}", 0, rig.writes().count { "/model first" in it })
        assertEquals("${rig.writes()}", 1, rig.writes().count { "/model second" in it })
    }

    @Test fun removeEndsIt() {
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model sample")
        rig.settle(2)
        vm.cancelControlWait(row().key)
        rig.status(Status.IDLE)
        rig.settle(8)
        nothingWritten()
    }

    @Test fun anotherSessionInThePaneEndsItAndSaysSo() {
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model sample")
        rig.settle(2)
        rig.status(Status.IDLE, terminal = "t2")
        rig.settle(8)
        nothingWritten()
        assertFalse(vm.menuActionWaiting(w))
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().contains("another agent or session"))
    }

    // ---- Send now --------------------------------------------------------------------------------

    @Test fun sendNowAsksSaysWhatIsLostStopsOnceAndOffersToGoOn() {
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model sample")
        rig.settle(2)
        vm.askControlNow(row(), w)
        assertNotNull(vm.controls.stopAsk)
        assertTrue(stopAskText("Kiro").contains("are lost"))
        rig.settle(4)
        nothingWritten()
        rig.fake.onKey = { rig.fake.status = Status.IDLE }
        vm.confirmControlNow()
        rig.settle(4)
        assertEquals("${rig.writes()}", 1, rig.keys())
        rig.status(Status.IDLE)
        rig.settle(14)
        assertEquals("${vm.error} ${rig.writes()}", 1, rig.writes().count { "/model sample" in it })
        assertEquals("Change the model to sample", vm.controls.goOn?.what)
        assertEquals("nothing goes without your tap", 0, rig.writes().count { GO_ON_TEXT in it })
        vm.confirmGoOn()
        rig.settle(8)
        assertEquals("${rig.writes()}", 1, rig.writes().count { GO_ON_TEXT in it })
    }

    @Test fun sendNowNeverStopsATurnThatEndedOrAnotherSession() {
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model sample")
        rig.settle(1)
        vm.askControlNow(row(), w)
        rig.fake.status = Status.IDLE
        vm.confirmControlNow()
        rig.idle()
        assertEquals("the turn had ended", 0, rig.keys())
        vm.cancelControlWait(row().key)
        open("kiro", Status.WORKING)
        vm.runCommand(w, "/model sample")
        rig.settle(1)
        vm.askControlNow(row(), w)
        rig.fake.terminal = "t2"
        vm.confirmControlNow()
        rig.idle()
        assertEquals("another session", 0, rig.keys())
    }

    // ---- Nothing half done -----------------------------------------------------------------------

    @Test fun aFooterThatNeverConfirmsIsSaidOnceAndNotRepeated() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on"))
        vm.switchMode(w, "plan")
        rig.settle(80)
        assertTrue("${rig.keys()}", rig.keys() in 1..5)
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().startsWith("Mode not changed to Plan"))
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().contains("It is in Auto"))
        assertNull(vm.notice)
        assertFalse(vm.menuActionWaiting(w))
    }

    @Test fun aThinkingLevelThatIsNotConfirmedSaysSo() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on"))
        vm.setThinking(w, "high")
        rig.settle(30)
        assertEquals("${rig.writes()}", 1, rig.writes().count { "/effort high" in it })
        assertTrue(vm.error.orEmpty(), vm.error.orEmpty().contains("didn't confirm"))
    }

    private val list = "  Select model\n\n  ❯ 1. Sample one\n    2. Sample two\n\n  Enter to confirm · Esc to exit"

    @Test fun theAgentsOwnListLeftWithoutAChoiceIsClosed() {
        rig.open("claude", Status.WORKING, list)
        rig.fake.onKey = { if (it == "esc") rig.fake.screen = claudeFrame("⏵⏵ auto mode on") }
        vm.closeAgentMenu(w)
        rig.settle(12)
        assertEquals(1, rig.keys())
        assertTrue("${rig.writes()}", rig.writes().single().contains("'esc'"))
    }

    @Test fun aPermissionThatOpenedInsteadNeverGetsTheEsc() {
        rig.open("claude", Status.NEEDS_YOU, "  Bash command\n\n    ls sample\n\n  Do you want to proceed?\n  ❯ 1. Yes\n    2. No\n\n  Esc to cancel")
        vm.closeAgentMenu(w)
        rig.settle(12)
        nothingWritten()
    }

    @Test fun textTypedAtTheComputerHoldsAChangeAndSaysWhy() {
        rig.open("claude", Status.WORKING, claudeFrame("⏵⏵ auto mode on", box = "half a sentence"))
        vm.menuWaitPollMs = 300
        vm.switchMode(w, "plan")
        rig.settle(6)
        nothingWritten()
        assertNull(vm.error, vm.error)
        assertEquals(PaneControls.TYPED, row().why)
    }
}
