package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginWork
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: Settings, Plugins as it is drawn and tapped. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class PluginsSettings2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun screen(font: Float = 1f, test: AskRig.() -> Unit) {
        val rig = AskRig()
        rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) { PluginsSettings(rig.vm) }
            }
        }
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.settled(id: String = a.server.id) = rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }
    private fun button(p: AppPlugin) = rule.onNodeWithTag("plugin-button-${p.key}").performScrollTo()

    @Test fun oneButtonForEachState() {
        val p = AppPlugin.APPROVALS
        val installed = PluginState.Installed("1.0.0", true)
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, PluginState.Absent(), null))
        assertEquals("grey with the reason", PluginButton("Install", false, PluginAct.INSTALL), pluginButton(p, PluginState.Absent("no Hermes"), null))
        assertEquals(PluginButton("Installed", false), pluginButton(p, installed, null))
        assertEquals(PluginButton("Update", true, PluginAct.UPDATE), pluginButton(p, installed.copy(newer = "1.1.0"), null))
        assertEquals(PluginButton("Turn on", true, PluginAct.ENABLE), pluginButton(p, installed.copy(enabled = false), null))
        assertEquals("looks again", PluginButton("Retry", true), pluginButton(p, PluginState.Unknown("why"), null))
        assertEquals(PluginButton("Checking…", false), pluginButton(p, PluginState.Checking, null))
        assertEquals(PluginButton("Working…", false), pluginButton(p, PluginState.Absent(), PluginWork("Uploading", running = true)))
        val own = installed.copy(own = "/work/mine", newer = "1.1.0")
        assertEquals(PluginAct.UPDATE, pluginButton(p, own, null).act)
        assertEquals("an old Board in another folder too", PluginAct.UPDATE, pluginButton(AppPlugin.BOARD, own, null).act)
        val changed = own.copy(changed = true)
        assertEquals("a changed copy is never offered an update there", PluginButton("Installed", false), pluginButton(AppPlugin.BOARD, changed, null))
        assertTrue(checkNotNull(pluginStateText(AppPlugin.BOARD, changed)).startsWith("Installed, changed on this server."))
        assertEquals(PluginButton("Installed", false), pluginButton(AppPlugin.HERDR_BRIDGE, own, null))
        assertTrue("Update that folder yourself" in checkNotNull(pluginStateText(AppPlugin.HERDR_BRIDGE, own)))
        assertTrue(checkNotNull(pluginStateText(p, PluginState.Unknown("why"))).startsWith("Could not check"))
    }

    @Test fun installAsksOnceThenRunsAndTheButtonTurnsGrey() = screen {
        settled()
        button(AppPlugin.APPROVALS).assertIsEnabled().performClick()
        rule.onNodeWithTag("plugin-confirm-text").assertTextContains("herdr plugin link ~/.local/share/herdrdroid/plugins/approvals", substring = true)
        assertEquals(emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-cancel").performClick()
        assertEquals(emptyList<String>(), a.plugins.ran)
        button(AppPlugin.APPROVALS).performClick()
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        button(AppPlugin.APPROVALS).assertIsNotEnabled().assertTextEquals("Installed")
        rule.onNodeWithTag("plugin-state-approvals").assertTextEquals("Version 1.0.0.")
        rule.onNodeWithTag("plugin-remove-approvals").assertExists()
    }

    @Test fun aPluginThatWasThereAlreadyOffersItsSettingsAndTurnsThemOnOnlyAfterTheQuestion() = screen {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.0.0", true, "/work/mine")
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, "/work/other")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        rule.onNodeWithTag("plugin-settings-on-cogload").assertDoesNotExist()
        assertEquals(emptySet<String>(), vm.approvalNoticeServers)
        rule.onNodeWithTag("plugin-settings-on-approvals").performScrollTo().performClick()
        rule.onNodeWithTag("plugin-confirm-text").assertTextContains("sends each agent there one short notice", substring = true)
        assertEquals(emptySet<String>(), vm.approvalNoticeServers)
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitForIdle()
        assertEquals(setOf(a.server.id), vm.approvalNoticeServers)
        rule.onNodeWithTag("plugin-settings-on-approvals").assertDoesNotExist()
        rule.onNodeWithTag("plugin-setting-APPROVAL_NOTICE").assertTextContains("on for", substring = true)
    }

    @Test fun aSettingSaysThatItsPluginIsMissingAndLeadsToTheList() {
        val rig = AskRig(); rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true; rig.b.plugins.there = setOf("python3")
        var opened = 0
        rule.setContent { Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) { ApprovalNoticeSettings(rig.vm) { opened++ } } }
        try {
            rig.settled(); rig.settled(rig.b.server.id)
            rule.onNodeWithTag("plugin-missing-approvals-${rig.a.server.id}").assertExists()
            rule.onNodeWithTag("plugin-missing-approvals-${rig.b.server.id}").assertTextContains("Needs an approval queue", substring = true)
            rule.onNodeWithTag("plugin-missing-open-approvals-${rig.b.server.id}").performScrollTo().performClick()
            assertEquals(1, opened); assertEquals(rig.b.server.id, rig.vm.pluginChecks.chosen)
        } finally { rule.runOnUiThread { rig.close() } }
    }

    @Test fun theMenuShowsTheChosenServersOwnState() = screen {
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        button(AppPlugin.COGLOAD).assertTextEquals("Installed")
        rule.onNodeWithTag("plugins-server").performScrollTo().performClick()
        rule.onNodeWithTag("plugins-server-${b.server.id}").performClick()
        settled(b.server.id)
        button(AppPlugin.COGLOAD).assertTextEquals("Install")
    }

    @Test @Config(qualifiers = "w320dp-h480dp") fun aSmallScreenWithLargeTextKeepsEveryButtonOnScreen() = screen(font = 2f) {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("0.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals", com.billmongan.herdrdroid.plugins.PluginFiles.CHANGED)
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        for (tag in AppPlugin.entries.map { "plugin-button-${it.key}" } + "plugin-remove-approvals" + "plugin-replace-approvals" + "plugin-settings-on-approvals" + "plugins-server") {
            val b = rule.onNodeWithTag(tag).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
    }
}
