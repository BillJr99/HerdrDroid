package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.AskSide
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginChecks
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.outdated
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.plugins.updateLine
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.2: the one prompt about plugins that are older on a server than in the app. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h900dp")
class PluginUpdates232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun rig(test: AskRig.() -> Unit) = AskRig().run {
        for (s in listOf(a, b)) { s.plugins.listWorks = true; s.old(AppPlugin.COGLOAD) }
        vm.screen = Screen.Home
        try { test() } finally { rule.runOnUiThread { close() } }
    }
    private fun AskSide.old(p: AppPlugin, version: String = "0.1.0") {
        plugins.herdr[p.id] = FakePlugins.Entry(version, true, "/home/dev/.local/share/herdrdroid/plugins/${p.key}")
    }
    private fun shown() = rule.onAllNodesWithTag("plugin-updates").fetchSemanticsNodes().isNotEmpty()
    private fun line(p: AppPlugin, s: AskSide) = rule.onNodeWithTag("plugin-update-${p.key}-${s.server.id}")
    private fun AskRig.looked(vararg sides: AskSide = arrayOf(a, b)) {
        rule.waitUntil(10_000) { rule.runOnIdle { sides.all { s -> AppPlugin.entries.none { vm.pluginChecks.state(s.server.id, it) == PluginState.Checking } } } }
        rule.waitForIdle()
    }
    private fun AskRig.open() { rule.setContent { PluginUpdatePrompt(vm) }; looked() }

    @Test fun onePromptNamesEachPluginAndServerAndUpdatesOnlyAfterTheTap() = rig {
        a.old(AppPlugin.APPROVALS)
        open()
        rule.waitUntil(10_000) { shown() }
        val shipped = rule.runOnIdle { vm.pluginChecks.bundled(AppPlugin.COGLOAD) }
        line(AppPlugin.COGLOAD, a).assertTextEquals("Coordinator on ${a.server.label}: 0.1.0 to $shipped")
        line(AppPlugin.COGLOAD, b).assertExists(); line(AppPlugin.APPROVALS, a).assertExists(); line(AppPlugin.APPROVALS, b).assertDoesNotExist()
        assertEquals("nothing by itself", emptyList<String>(), a.plugins.ran + b.plugins.ran)
        rule.onNodeWithTag("plugin-updates-all").performClick()
        rule.waitUntil(20_000) { rule.runOnIdle { "Plugins updated: 3." in listOf(vm.toast, vm.lastToast) } }
        assertFalse(shown())
        for ((s, p) in listOf(a to AppPlugin.COGLOAD, a to AppPlugin.APPROVALS, b to AppPlugin.COGLOAD))
            assertEquals(null, (vm.pluginChecks.state(s.server.id, p) as PluginState.Installed).newer)
    }

    @Test fun notNowIsQuietUntilTheAppBringsSomethingElse() = rig {
        open(); rule.waitUntil(10_000) { shown() }
        rule.onNodeWithTag("plugin-updates-not-now").performClick(); rule.waitForIdle()
        assertFalse(shown())
        assertEquals(emptyList<String>(), a.plugins.ran + b.plugins.ran)
        // As the app has it after a new start.
        fun next(): Int = rule.runOnIdle { PluginChecks(vm).also { c -> vm.viewModelScope.launch { c.updates.look(a.server.id) } } }.let { again ->
            rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { again.state(a.server.id, it) == PluginState.Checking } } }
            rule.runOnIdle { again.updates.offer.size }
        }
        assertEquals("the next start", 0, next())
        val prefs = vm.getApplication<android.app.Application>().getSharedPreferences("plugins", 0)
        assertTrue("for each server", prefs.getString("updates_not_now", "")!!.let { a.server.id in it && b.server.id in it })
        prefs.edit().putString("updates_not_now", "{\"${a.server.id}\":\"1 another app\"}").commit()
        assertEquals("after an update of the app", 1, next())
    }

    @Test fun anOlderCodeToolIsPromptedOnceInPlainWords() = rig {
        a.plugins.herdr.clear(); b.plugins.herdr.clear()
        a.plugins.theirs += "user-totp"; a.plugins.older += "user-totp"
        open(); rule.waitUntil(10_000) { shown() }
        line(AppPlugin.APPROVAL_CODE, a).assertExists(); line(AppPlugin.APPROVAL_CODE, b).assertDoesNotExist()
        rule.onNodeWithText(com.billmongan.herdrdroid.plugins.OLDER_STAYS).assertExists()
        assertEquals("nothing by itself", emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-updates-not-now").performClick(); rule.waitForIdle()
        rule.runOnIdle { vm.viewModelScope.launch { vm.pluginChecks.updates.look(a.server.id) } }; rule.waitForIdle()
        assertFalse(shown())
    }

    @Test fun chooseOpensThePluginsScreen() = rig {
        open(); rule.waitUntil(10_000) { shown() }
        rule.onNodeWithTag("plugin-updates-choose").performClick(); rule.waitForIdle()
        assertEquals(Screen.Plugins(Screen.Home), rule.runOnIdle { vm.screen })
        rule.runOnIdle { vm.screen = Screen.Home }; rule.waitForIdle()
        assertFalse("asked once", shown())
    }

    @Test fun neverOverACardThePluginsScreenOrTheLock() = rig {
        a.ask("Q-1")
        rule.runOnUiThread { read(); vm.screen = Screen.Questions }
        open()
        assertFalse("over the waiting list", shown())
        rule.runOnIdle { vm.screen = Screen.Plugins(Screen.Home) }; rule.waitForIdle(); assertFalse(shown())
        rule.runOnIdle { vm.screen = Screen.Home; state("locked", true) }; rule.waitForIdle(); assertFalse("locked", shown())
        rule.runOnIdle { state("locked", false) }
        rule.waitUntil(10_000) { shown() }
    }

    @Test fun aServerThatConnectsLaterIsLookedAtThen() = rig {
        a.plugins.herdr.clear()
        seed(error = "Connection refused")
        rule.setContent { PluginUpdatePrompt(vm) }; looked(a)
        assertFalse(shown())
        rule.runOnUiThread { seed(error = null) }
        rule.waitUntil(10_000) { shown() }
        line(AppPlugin.COGLOAD, b).assertExists()
    }

    @Test fun theDrawerCountsTheOutdatedOnes() = rig {
        a.old(AppPlugin.APPROVALS)
        rule.setContent { SessionDrawer(vm) }
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id); vm.pluginChecks.check(b.server.id) }
        looked()
        val n = rule.runOnIdle { vm.pluginChecks.updates.ready.size }
        assertTrue("the fixture has updates", n > 0)
        rule.onNodeWithTag("session-drawer-list").performScrollToKey("link-Plugins")
        rule.onNodeWithTag("drawer-plugins").assertExists()
        rule.onNodeWithTag("drawer-plugins-badge", useUnmergedTree = true).assertTextEquals(n.toString())
    }

    @Test fun onlyTheAppsOwnUnchangedCopiesAreOffered() {
        val old = PluginState.Installed("1.0.0", true, newer = "1.1.0")
        assertTrue(outdated(old))
        for (s in listOf(old.copy(newer = null), old.copy(enabled = false), old.copy(own = "/work/mine"), old.copy(changed = true), old.copy(theirs = true, newer = null),
            PluginState.Absent(), PluginState.Unknown("why"), PluginState.Checking)) assertFalse("$s", outdated(s))
        assertTrue(outdated(old.copy(version = null, theirs = true)))
        assertEquals("Approval code on Desk: this server has an older code tool", updateLine(AppPlugin.APPROVAL_CODE, "Desk", old.copy(version = null, theirs = true)))
        assertEquals("Board on Desk: 1.0.0 to 1.1.0", updateLine(AppPlugin.BOARD, "Desk", old))
        assertEquals("Board on Desk: newer copy of 1.1.0", updateLine(AppPlugin.BOARD, "Desk", old.copy(version = "1.1.0")))
    }
}
