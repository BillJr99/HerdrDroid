package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.1: the approval code and "Run as me" sit under the Approvals plugin, for the servers that they concern. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class ApprovalCodePlugins231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** Neither server has a tool until [setup] says so. */
    private fun screen(setup: AskRig.() -> Unit, test: AskRig.() -> Unit) {
        val rig = AskRig()
        for (side in listOf(rig.a, rig.b)) { side.plugins.listWorks = true; side.hasTool = false; side.codeTool.there = false }
        rig.setup()
        rule.setContent { Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) { PluginsSettings(rig.vm) } }
        try {
            rule.waitUntil(10_000) { rule.runOnIdle { listOf(rig.a, rig.b).all { s ->
                rig.vm.pluginChecks.state(s.server.id, AppPlugin.APPROVALS) != PluginState.Checking } } }
            rule.waitForIdle()
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.plugin() {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")
    }
    private fun lines(id: String) = rule.onNode(hasTestTag("approval-code-$id") and hasAnyAncestor(hasTestTag("plugin-approvals")))
    private fun own(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("approval-code-fixture-a")))

    @Test fun onlyAServerWithThePluginHasLines() = screen({ plugin() }) {
        lines(a.server.id).assertExists()
        lines(b.server.id).assertDoesNotExist()
    }

    @Test fun nothingThereShowsNothing() = screen({}) {
        lines(a.server.id).assertDoesNotExist()
        lines(b.server.id).assertDoesNotExist()
    }

    @Test fun aServerWithRunAsMeOnKeepsItsLines() = screen({ vm.changeRunAsMe(a.server.id, true) }) {
        lines(a.server.id).assertExists()
        own("run-as-me-switch").performScrollTo().assertIsOn()
    }

    @Test fun aServerWithAToolHasCreateAndRunAsMeWithoutThePlugin() = screen({ a.codeTool.there = true }) {
        lines(a.server.id).assertExists()
        own("run-as-me-switch").performScrollTo().assertIsOff().performClick()
        assertEquals(setOf(a.server.id), vm.runAsMeServers)
        own("code-create").performScrollTo().performClick()
        rule.onNodeWithTag("code-make").assertExists()
    }
}
