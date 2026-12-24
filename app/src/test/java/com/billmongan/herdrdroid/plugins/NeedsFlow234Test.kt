package com.billmongan.herdrdroid.plugins

import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.discoverBoard
import com.billmongan.herdrdroid.ssh.ExecResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 2.3.4: from Install on a server that lacks Python to the installed plugin. Every server here is made up. */
@RunWith(RobolectricTestRunner::class)
class NeedsFlow234Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val p = AppPlugin.APPROVAL_CODE
    private fun rig(test: AskRig.() -> Unit) = AskRig().run {
        for (s in listOf(a, b)) { s.plugins.listWorks = true; s.plugins.there = setOf("git") }
        try { test() } finally { close() }
    }
    private fun AskRig.until(what: String, done: () -> Boolean) {
        repeat(500) { idle(); if (done()) return; Thread.sleep(10) }
        throw AssertionError("never: $what")
    }
    private val AskRig.checks get() = vm.pluginChecks
    private fun AskRig.step(plugin: AppPlugin = p) = checks.needsStep(a.server.id, plugin)
    private fun AskRig.work(plugin: AppPlugin = p) = checks.work(a.server.id, plugin)
    private fun AskRig.said() = checkNotNull(work()).text
    private fun AskRig.ask(plugin: AppPlugin = p): NeedsStep? {
        val job = checkNotNull(checks.askNeeds(a.server.id, plugin)); until("asked") { job.isCompleted }
        return step(plugin)
    }
    private fun AskRig.install(plugin: AppPlugin = p) {
        val job = checkNotNull(checks.installNeeds(a.server.id, plugin)); until("installed") { job.isCompleted && work(plugin)?.running != true }
    }

    @Test fun aYesInstallsWhatIsMissingAndThenThePlugin() = rig {
        assertEquals(NeedsPlan(PackageManager.APT, listOf(PluginNeed.PYTHON_USR, PluginNeed.PS), sudo = true), (ask() as NeedsStep.Ask).plan)
        assertTrue("a question changes nothing", a.plugins.needsRan.isEmpty() && a.plugins.ran.isEmpty())
        install()
        assertEquals(1, a.plugins.needsRan.size)
        assertEquals("Installed and checked.", said())
        assertTrue(checks.state(a.server.id, p) is PluginState.Installed); assertNull(step())
        until("the code's setup opens") { vm.waiting.code.setup?.server?.id == a.server.id }
        assertTrue("no other server", b.plugins.needsRan.isEmpty())
    }

    @Test fun notNowRunsNothing() = rig {
        ask(); checks.closeNeeds(a.server.id, p)
        assertNull(step()); assertNull(checks.installNeeds(a.server.id, p))
        assertTrue(a.plugins.needsRan.isEmpty() && a.plugins.ran.isEmpty())
    }

    @Test fun whatIsStillMissingStopsThePlugin() = rig {
        a.plugins.onNeeds = {}
        a.plugins.needsEnd = ExecResult(100, "E: broken packages\npython-at \n", "")
        ask(); install()
        assertTrue(said(), work()?.failed == true && "exit 100" in said() && "broken packages" in said())
        a.plugins.needsEnd = ExecResult(0, "done\npython-at \n", "")
        ask(); install()
        assertTrue(said(), work()?.failed == true && "still lacks" in said())
        assertTrue("the plugin was not touched", a.plugins.ran.isEmpty())
    }

    @Test fun aPythonInAnotherPlaceIsSaid() = rig {
        a.plugins.onNeeds = { a.plugins.there = setOf("git", "python3"); a.plugins.lacks = setOf("usr-python3") }
        a.plugins.needsEnd = ExecResult(0, "done\npython-at /usr/local/bin/python3\n", "")
        ask(); install()
        assertTrue(said(), "put Python at /usr/local/bin/python3" in said()); assertTrue(a.plugins.ran.isEmpty())
    }

    @Test fun aLostConnectionIsNotKnownAndNeverRepeated() = rig {
        a.plugins.needsBreak = true
        ask(); install()
        assertTrue(said(), "not known" in said())
        assertTrue("not known" in (step() as NeedsStep.ByHand).why)
        assertEquals(1, a.plugins.needsRan.size)
        // It went through after all: Check again finds it and asks the plugin's own question.
        a.plugins.onNeeds()
        assertEquals(NeedsStep.Ready, ask())
        assertEquals(1, a.plugins.needsRan.size); assertTrue(a.plugins.ran.isEmpty())
    }

    @Test fun aTimeOutIsNotKnownEither() = rig {
        a.plugins.onNeeds = {}; a.plugins.needsEnd = ExecResult(-2, "", "")
        ask(); install()
        assertTrue(said(), "not known" in said())
    }

    @Test fun sudoThatWantsAPasswordInTheEndGivesTheCommand() = rig {
        a.plugins.onNeeds = {}; a.plugins.needsEnd = ExecResult(77, "", "")
        ask(); install()
        assertEquals("sudo apt-get install python3 procps", (step() as NeedsStep.ByHand).command)
    }

    @Test fun oneInstallAtATimeOnAServer() = rig {
        val gate = CompletableDeferred<Unit>(); a.plugins.needsGate = gate
        ask(); ask(AppPlugin.COGLOAD)
        val first = checkNotNull(checks.installNeeds(a.server.id, p)); idle()
        assertTrue(work()?.running == true); assertTrue(said(), "Installing python3 and procps on ${a.server.label}" in said())
        assertNull(checks.installNeeds(a.server.id, AppPlugin.COGLOAD))
        assertTrue("Wait for that" in work(AppPlugin.COGLOAD)?.text.orEmpty())
        gate.complete(Unit); until("done") { first.isCompleted && work()?.running != true }
        assertEquals(1, a.plugins.needsRan.size)
    }

    @Test fun aLockDuringTheInstallDoesNotStopThePlugin() = rig {
        val gate = CompletableDeferred<Unit>(); a.plugins.needsGate = gate
        ask(); checks.installNeeds(a.server.id, p); idle()
        state("locked", true); gate.complete(Unit)
        until("the plugin") { checks.state(a.server.id, p) is PluginState.Installed && work()?.running != true }
        state("locked", false)
    }

    @Test fun hermesIsNotInstalledAndIsNamedBeforePython() = rig {
        val job = checks.check(a.server.id); until("checked") { job.isCompleted }
        val state = checks.state(a.server.id, AppPlugin.HERMES_TELEGRAM) as PluginState.Absent
        assertEquals(PluginNeed.HERMES.why, state.missing); assertTrue(state.lacks.isEmpty())
        assertEquals(listOf(PluginNeed.PYTHON), (checks.state(a.server.id, AppPlugin.COGLOAD) as PluginState.Absent).lacks)
    }

    @Test fun aPlainInstallOrUpdateNeverInstallsSystemSoftware() = rig {
        for (act in listOf(PluginAct.INSTALL, PluginAct.UPDATE)) {
            val job = checkNotNull(checks.run(a.server.id, AppPlugin.COGLOAD, act)); until("ran") { job.isCompleted }
        }
        checks.updates.updateAll(listOf(PluginUpdate(a.server.id, AppPlugin.COGLOAD), PluginUpdate(b.server.id, AppPlugin.COGLOAD)))
        until("updated") { listOf(a, b).all { checks.work(it.server.id, AppPlugin.COGLOAD)?.running == false } }
        assertTrue(a.plugins.needsRan.isEmpty() && b.plugins.needsRan.isEmpty())
    }

    @Test fun theBoardGoesOnWithItsOwnSetup() = rig {
        val found = checkNotNull(vm.discoverBoard(a.server.id, manual = true)); until("offer") { found.isCompleted }
        val ask = ask(AppPlugin.BOARD) as NeedsStep.Ask
        assertEquals(BoardSetupKind.NO_PLUGIN, ask.board); assertEquals(listOf(PluginNeed.PYTHON, PluginNeed.PYTHON_312), ask.plan.needs)
        assertNull(vm.boardSetupStatus[a.server.id])
        install(AppPlugin.BOARD)
        until("its setup") { vm.boardSetupStatus[a.server.id] != null }
        assertFalse(work(AppPlugin.BOARD)?.failed == true)
    }
}
