package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import kotlinx.coroutines.Deferred
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.6 fix round 3: the plugin switch keeps the features it feeds truthful. A switched-off plugin
 * says so where its feature shows, an on-but-not-running worker is named as such everywhere, and a
 * retry on one server's page rechecks every server.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1600dp")
class PluginToggleFix236UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val ours = "/home/dev/.local/share/herdrdroid/plugins/"

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig(); rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.done(job: Deferred<*>) {
        repeat(500) { idle(); if (job.isCompleted) return; Thread.sleep(10) }
        throw AssertionError("the check never finished")
    }

    private fun AskRig.quiet(server: String) {
        repeat(500) { idle(); if (!vm.pluginChecks.recommendations.busy(server)) return; Thread.sleep(10) }
        throw AssertionError("the advice check never finished")
    }

    private fun entry(p: AppPlugin, enabled: Boolean = true, version: String = "1.2.3") =
        FakePlugins.Entry(version, enabled, ours + p.home)

    /** L1: a reason is the worker not running, so PluginPower says that instead of a bare "Can't check". */
    @Test fun l1WorkerProblemSaysNotRunningWithReason() {
        rule.setContent {
            PluginPower("advice-x", on = true, busy = false, worker = true, running = false,
                problem = "Can't check. Refresh the plugin list.", retry = {}, change = {})
        }
        rule.onNodeWithText("On, but not running. Can't check. Refresh the plugin list.").assertExists()
    }

    /** M1: the host (or another phone) switched ADVICE off, so no "Can't check" sits beside the Off switch. */
    @Test fun m1DisabledAdviceHasNoWorkerProblem() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = entry(p)
        done(vm.pluginChecks.check(a.server.id))
        // The app still believes it is on; the computer now says off.
        a.plugins.herdr[p.id]?.enabled = false
        vm.pluginChecks.recommendations.refresh(a.server.id, force = true)
        quiet(a.server.id)
        assertEquals(null, vm.pluginChecks.recommendations.problem(a.server.id))
    }

    /** L3: the Plugins list row flags a recommendations worker that is on but not running. */
    @Test fun l3PluginsRowFlagsAStoppedAdviceWorker() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = entry(p)
        a.plugins.script = { _, _ -> JSONObject().put("ok", true).put("running", false).put("last_error", "it stopped") }
        done(vm.pluginChecks.check(a.server.id))
        vm.pluginChecks.recommendations.refresh(a.server.id, force = true)
        quiet(a.server.id)
        rule.setContent { PluginsScreen(vm, Screen.Tabs) }
        rule.waitForIdle()
        rule.onNodeWithTag("plugin-stands-${p.key}").assert(hasText("On, but not running", substring = true))
    }

    /** L2: Try again on one server's page rechecks every server, not only the one shown. */
    @Test fun l2RetryOnAServerPageChecksEveryServer() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = entry(p)
        b.plugins.herdr[p.id] = entry(p)
        b.plugins.listWorks = false
        done(vm.pluginChecks.check(a.server.id)); done(vm.pluginChecks.check(b.server.id))
        assertTrue(vm.pluginChecks.state(b.server.id, p) is PluginState.Unknown)
        b.plugins.listWorks = true
        // A reason makes the Try again button appear on the page for one server.
        a.plugins.script = { _, _ -> JSONObject().put("ok", true).put("running", false).put("last_error", "it stopped") }
        vm.openPlugin(p, a.server.id)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                PluginScreen(vm, p, a.server.id, Screen.Tabs)
            }
        }
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.recommendations.problem(a.server.id) != null } }
        rule.onNodeWithText("Try again").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.state(b.server.id, p) is PluginState.Installed } }
        assertTrue(vm.pluginChecks.state(b.server.id, p) is PluginState.Installed)
    }

    /** M2: the code card says the plugin is off and carries the way back. */
    @Test fun m2ApprovalCodeCardOffersTurnOnWhenOff() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.herdr[p.id] = entry(p, enabled = false, version = "1.0.0")
        done(vm.pluginChecks.check(a.server.id))
        rule.setContent { ServerApprovalCode(vm, a.server) }
        rule.onNodeWithTag("approval-code-off").assertExists()
        rule.onNodeWithTag("approval-code-turn-on").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { a.plugins.ran.any { "'enable'" in it } } }
        assertTrue(a.plugins.ran.any { "'enable'" in it })
    }

    /** M2: the waiting list says requests are hidden by a switched-off queue plugin, with a Turn on. */
    @Test fun m2WaitingListOffersTurnOnWhenQueueOff() = rig {
        val p = AppPlugin.APPROVAL_QUEUE
        a.plugins.herdr[p.id] = entry(p, enabled = false, version = "1.0.0")
        done(vm.pluginChecks.check(a.server.id)); done(vm.pluginChecks.check(b.server.id))
        rule.setContent { Box(Modifier.width(360.dp).height(1900.dp)) { QuestionsScreen(vm) } }
        rule.onNodeWithTag("queue-off").assertExists()
        rule.onNodeWithTag("queue-turn-on").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { a.plugins.ran.any { "'enable'" in it } } }
        assertTrue(a.plugins.ran.any { "'enable'" in it })
    }
}
