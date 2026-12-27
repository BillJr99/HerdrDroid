package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
 * says so where its feature shows (M1/M2), and the Plugins list row flags a recommendations worker
 * that really stopped, not a check that could not run (L3).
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

    /** L3: the Plugins list row flags a recommendations worker that stopped, but not a check that could not run. */
    @Test fun l3PluginsRowFlagsAStoppedAdviceWorker() = rig {
        val p = AppPlugin.ADVICE
        a.plugins.herdr[p.id] = entry(p)
        a.plugins.script = { _, _ -> JSONObject().put("ok", true).put("running", false).put("last_error", "it stopped") }
        done(vm.pluginChecks.check(a.server.id))
        vm.pluginChecks.recommendations.refresh(a.server.id, force = true)
        quiet(a.server.id)
        rule.setContent { PluginsScreen(vm, Screen.Tabs) }
        rule.waitForIdle()
        // Opening the list rechecks the server, which clears then refills the worker problem. Wait for
        // that pass to finish, or the row is read mid-refresh without its suffix.
        rule.waitUntil(10_000) {
            rule.runOnIdle {
                !vm.pluginChecks.recommendations.busy(a.server.id) &&
                    vm.pluginChecks.recommendations.problem(a.server.id) != null
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("plugin-stands-${p.key}").assert(hasText("On, but not running", substring = true))
    }

    /** M2: the code card says the plugin is off and carries the way back. */
    @Test fun m2ApprovalCodeCardOffersTurnOnWhenOff() = rig {
        val p = AppPlugin.APPROVAL_CODE
        a.plugins.herdr[p.id] = entry(p, enabled = false, version = "1.0.0")
        a.plugins.links += p.links.map { it.name }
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
        a.plugins.links += p.links.map { it.name }
        done(vm.pluginChecks.check(a.server.id)); done(vm.pluginChecks.check(b.server.id))
        rule.setContent { Box(Modifier.width(360.dp).height(1900.dp)) { QuestionsScreen(vm) } }
        rule.onNodeWithTag("queue-off").assertExists()
        rule.onNodeWithTag("queue-turn-on").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { a.plugins.ran.any { "'enable'" in it } } }
        assertTrue(a.plugins.ran.any { "'enable'" in it })
    }
}
