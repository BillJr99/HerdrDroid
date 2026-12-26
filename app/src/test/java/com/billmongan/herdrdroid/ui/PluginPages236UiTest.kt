package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.6: every plugin has a page of its own. The page holds what the plugin does, how it stands on each server and
 * only this plugin's settings; the Plugins screen is the short list, and the coordinator page keeps only who
 * coordinates, the order, the pause and the quota.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1600dp")
class PluginPages236UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val approvals = FakePlugins.Entry("1.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig(); rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.settled(id: String = a.server.id) =
        rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }

    private fun AskRig.openPlugins() {
        vm.screen = Screen.Plugins(Screen.Tabs)
        rule.setContent { PluginsScreen(vm, Screen.Tabs) }
    }

    private fun AskRig.openPlugin(plugin: AppPlugin) {
        vm.screen = Screen.Plugin(plugin.key, null, Screen.Plugins(Screen.Tabs))
        rule.setContent { PluginScreen(vm, plugin, null, Screen.Plugins(Screen.Tabs)) }
    }

    @Test fun onlyInstalledServersHaveASwitchAndQueueOffAsksOnce() = rig {
        val p = AppPlugin.APPROVAL_QUEUE
        a.plugins.links += p.links.map { it.name }
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + p.home)
        openPlugin(p); settled(); settled(b.server.id)
        rule.onNodeWithTag("plugin-on-${p.key}-${b.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("plugin-button-${p.key}-${b.server.id}").assertExists()
        rule.onNodeWithTag("plugin-on-${p.key}-${a.server.id}").performScrollTo().performClick()
        rule.onNodeWithText("Turn off").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { a.plugins.herdr[p.id]?.enabled == false } }
        assertEquals(1, a.plugins.ran.count { "'disable'" in it })
        assertEquals(0, a.plugins.ran.count { "'unlink'" in it || "link-remove" in it })
    }

    /** Every plugin has a page, and the Plugins screen row for it opens that page. */
    @Test fun everyPluginHasAPageAndTheRowOpensIt() = rig {
        openPlugins(); settled()
        for (p in AppPlugin.entries) {
            rule.onNodeWithTag("plugin-row-${p.key}").performScrollTo().performClick()
            assertEquals("the ${p.label} row opened its own page", p, rule.runOnIdle { (vm.screen as Screen.Plugin).plugin })
            rule.runOnUiThread { vm.leavePage() }
            rule.waitForIdle()
            assertEquals(Screen.Plugins(Screen.Tabs), rule.runOnIdle { vm.screen })
        }
    }

    /** The page says what the plugin does, and holds this plugin's settings and no other plugin's. */
    @Test fun aPluginPageHoldsItsOwnSettingsAndNoOtherPlugins() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        openPlugin(AppPlugin.APPROVALS); settled()
        rule.onNodeWithText(AppPlugin.APPROVALS.does).assertIsDisplayed()
        rule.onNodeWithTag("plugin-setting-APPROVAL_NOTICE").assertExists()
        // The coordinator's advice is not here: it is the ADVICE plugin's setting.
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("settings-pause-messages").assertDoesNotExist()
    }

    /** A plugin with no settings of its own says so, rather than showing another plugin's. */
    @Test fun aPluginWithNoSettingsSaysSo() = rig {
        openPlugin(AppPlugin.HERMES_TELEGRAM); settled()
        rule.onNodeWithText("This plugin has no settings.").performScrollTo().assertExists()
    }

    /** The Plugins screen is the short list: name, one line, state. It holds no settings. */
    @Test fun thePluginsScreenIsTheShortList() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        openPlugins(); settled()
        rule.onNodeWithTag("plugins-check").assertExists()
        for (p in AppPlugin.entries) rule.onNodeWithTag("plugin-status-${p.key}-${a.server.id}").assertExists()
        rule.onNodeWithTag("plugin-setting-APPROVAL_NOTICE").assertDoesNotExist()
        rule.onNodeWithTag("settings-pause-messages").assertDoesNotExist()
    }

    /** The coordinator page keeps who coordinates and the pause, and links to the recommendations page. */
    @Test fun theCoordinatorPageLinksToRecommendations() = rig {
        vm.screen = Screen.Cogload
        rule.setContent { CogloadScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithText("Recommendations").performScrollTo().assertExists()
        rule.onNodeWithTag("plugin-setting-COORDINATOR_ADVICE").assertDoesNotExist()
    }
}
