package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Follow list and detail navigation without mounting the rest of the app. */
internal fun ComposeContentTestRule.showPluginPages(rig: AskRig, font: Float = 1f, back: Screen = Screen.Tabs, plugin: AppPlugin? = null) {
    val vm = rig.vm
    vm.screen = Screen.Plugins(back)
    if (plugin != null) vm.openPlugin(plugin)
    setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            when (val page = vm.screen) {
                is Screen.Part -> SettingsPartScreen(vm, page)
                is Screen.Plugins -> PluginsScreen(vm, page.back)
                is Screen.Plugin -> PluginScreen(vm, AppPlugin.entries.single { it.key == page.plugin }, page.server, page.back)
                else -> Unit
            }
        }
    }
}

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
    private val approvals = FakePlugins.Entry("1.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig(); rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.settled(id: String = a.server.id) =
        rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }

    @Test fun disabledPluginsKeepPowerControlsButHideSettings() = rig {
        val p = AppPlugin.APPROVALS
        approvals.enabled = false
        a.plugins.herdr[p.id] = approvals
        rule.showPluginPages(this, plugin = p); settled()
        rule.onNodeWithTag("plugin-settings-${p.key}").assertDoesNotExist()
        rule.onNodeWithTag("plugin-on-${p.key}-${a.server.id}").assertExists()
        assertEquals(false, vm.pluginChecks.has(a.server.id, p))
    }

    @Test fun anEnabledPluginWithoutAWorkerExplainsItsState() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = approvals
        rule.showPluginPages(this, plugin = p); settled()
        rule.onNodeWithText("On. Runs when needed.").performScrollTo().assertIsDisplayed()
    }

    @Test fun onlyInstalledServersHaveASwitchAndQueueOffAsksOnce() = rig {
        val p = AppPlugin.APPROVAL_QUEUE
        a.plugins.links += p.links.map { it.name }
        a.plugins.herdr[p.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + p.home)
        rule.showPluginPages(this, plugin = p); settled(); settled(b.server.id)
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
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        a.plugins.herdr[AppPlugin.APPROVAL_CODE.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + AppPlugin.APPROVAL_CODE.home)
        a.plugins.herdr[AppPlugin.LOOP.id] = FakePlugins.Entry("1.1.0", true, "/home/dev/" + AppPlugin.LOOP.home)
        a.plugins.links += "user-totp"
        a.plugins.links += AppPlugin.LOOP.links.map { it.name }
        val other = a.plugins.script
        a.plugins.script = { command, data ->
            if (command == "list") org.json.JSONObject("""{"ok":true,"version":"1.1.0","running":true,"targets":{},"loops":[]}""")
            else other(command, data)
        }
        val settings = mapOf(
            AppPlugin.COGLOAD to "plugin-settings-cogload",
            AppPlugin.ADVICE to "coordinator-advice-always-${a.server.id}",
            AppPlugin.APPROVALS to "approval-notice-${a.server.id}",
            AppPlugin.APPROVAL_CODE to "approval-code-${a.server.id}",
            AppPlugin.LOOP to "loop-start-${a.server.id}",
        )
        rule.showPluginPages(this); settled()
        for (p in AppPlugin.entries) {
            rule.onNodeWithTag("plugin-row-${p.key}").performScrollTo().performClick()
            assertEquals("the ${p.label} row opened its own page", p.key, rule.runOnIdle { (vm.screen as Screen.Plugin).plugin })
            settled(); settled(b.server.id)
            rule.onNodeWithText(p.does).performScrollTo().assertIsDisplayed()
            for (server in vm.servers) rule.onNodeWithTag("plugin-status-${p.key}-${server.id}").assertExists()
            for ((owner, tag) in settings) {
                if (p == owner) rule.onNodeWithTag(tag).assertExists() else rule.onNodeWithTag(tag).assertDoesNotExist()
            }
            if (p !in settings) rule.onNodeWithText("Use the server controls above to change this plugin.").assertExists()
            rule.onNodeWithContentDescription("Back").performClick()
            rule.waitForIdle()
            assertEquals(Screen.Plugins(Screen.Tabs), rule.runOnIdle { vm.screen })
        }
    }

    /** The page says what the plugin does, and holds this plugin's settings and no other plugin's. */
    @Test fun aPluginPageHoldsItsOwnSettingsAndNoOtherPlugins() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        rule.showPluginPages(this, plugin = AppPlugin.APPROVALS); settled()
        rule.onNodeWithText(AppPlugin.APPROVALS.does).assertIsDisplayed()
        rule.onNodeWithTag("plugin-setting-APPROVAL_NOTICE").assertExists()
        // The coordinator's advice is not here: it is the ADVICE plugin's setting.
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("settings-pause-messages").assertDoesNotExist()
    }

    /** Plugins with only server controls point to those controls. */
    @Test fun aPluginWithOnlyServerControlsPointsToThem() = rig {
        rule.showPluginPages(this, plugin = AppPlugin.HERMES_TELEGRAM); settled()
        rule.onNodeWithText("Use the server controls above to change this plugin.").performScrollTo().assertExists()
    }

    /** The Plugins screen is the short list: name, one line, state. It holds no settings. */
    @Test fun listActionsUseTheSelectedServerAndWaitForConfirmation() = rig {
        val p = AppPlugin.APPROVALS
        a.plugins.herdr[p.id] = approvals
        rule.showPluginPages(this); settled(); settled(b.server.id)
        rule.onNodeWithTag("plugin-remove-${p.key}-${a.server.id}").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(p.id in a.plugins.herdr)
        rule.onNodeWithTag("plugin-button-${p.key}-${b.server.id}").performScrollTo().performClick()
        rule.onNodeWithText("Cancel").performClick()
        assertTrue(p.id !in b.plugins.herdr)
    }

    @Test fun thePluginsScreenIsTheShortList() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        rule.showPluginPages(this); settled()
        rule.onNodeWithTag("plugins-check").assertExists()
        for (p in AppPlugin.entries) for (server in vm.servers) {
            rule.onNodeWithTag("plugin-status-${p.key}-${server.id}", useUnmergedTree = true).assertExists()
        }
        rule.onNodeWithTag("plugin-setting-APPROVAL_NOTICE").assertDoesNotExist()
        rule.onNodeWithTag("settings-pause-messages").assertDoesNotExist()
    }

    /** The coordinator page keeps who coordinates and the pause, and links to the recommendations page. */
    @Test fun theCoordinatorPageLinksToRecommendations() = rig {
        vm.screen = Screen.Cogload
        rule.setContent { CogloadScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithText("Recommendations").performScrollTo().assertExists()
        val server = a.server.id
        rule.onNodeWithTag("coordinator-advice-always-$server").assertDoesNotExist()
        rule.onNodeWithTag("coordinator-recommendations-link").performScrollTo().performClick()
        assertEquals(Screen.Plugin(AppPlugin.ADVICE.key, server, Screen.Cogload), rule.runOnIdle { vm.screen })
    }
}
