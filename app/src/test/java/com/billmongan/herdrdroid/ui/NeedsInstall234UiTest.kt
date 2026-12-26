package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.4: Install on a server that lacks something, as it is drawn and tapped, and the line about what a plugin works with. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h1600dp")
class NeedsInstall234UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val p = AppPlugin.COGLOAD

    private fun screen(setup: AskRig.() -> Unit, test: AskRig.() -> Unit) {
        val rig = AskRig()
        rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        rig.a.plugins.there = setOf("git")
        rig.setup()
        // 2.3.6: the Coordinator plugin's settings are on its own page.
        rule.runOnUiThread { rig.vm.openPlugin(p) }
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) {
            PluginScreen(rig.vm, p, null, com.billmongan.herdrdroid.Screen.Tabs)
        } }
        try {
            rule.waitUntil(10_000) { rule.runOnIdle { listOf(rig.a, rig.b).all { rig.vm.pluginChecks.state(it.server.id, p) != PluginState.Checking } } }
            rule.waitForIdle()
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }
    private fun tapInstall() { rule.onNodeWithTag("plugin-button-${p.key}-fixture-a").performScrollTo().assertIsEnabled().performClick() }
    private fun shown(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun oneQuestionNamesTheServerThePackagesAndTheCommand() = screen({}) {
        rule.onNodeWithTag("plugin-state-${p.key}-fixture-a").assertTextEquals("Needs Python 3, which is not on this server. Tap Install to add it.")
        tapInstall(); shown("plugin-confirm-text")
        for (said in listOf("not on ${a.server.label}: python3.", "sudo -n env DEBIAN_FRONTEND=noninteractive", "install python3\n", "herdr plugin link"))
            rule.onNodeWithTag("plugin-confirm-text").assertTextContains(said, substring = true)
        rule.onNodeWithTag("plugin-cancel").performClick()
        assertTrue(a.plugins.needsRan.isEmpty() && a.plugins.ran.isEmpty())
        tapInstall(); shown("plugin-confirm")
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.state(a.server.id, p) is PluginState.Installed && vm.pluginChecks.work(a.server.id, p)?.running == false } }
        assertEquals("one question for both", 1, a.plugins.needsRan.size)
        rule.onNodeWithTag("plugin-confirm-text").assertDoesNotExist()
    }

    @Test fun whatTheAppCantRunIsCopiedAndLookedAtAgain() = screen({ a.plugins.needsLook = "has-sudo\nmanager-dnf\nlook-end" }) {
        tapInstall(); shown("plugin-needs-command")
        rule.onNodeWithTag("plugin-needs-command").assertTextEquals("sudo dnf install python3")
        rule.onNodeWithTag("plugin-needs-copy").performClick()
        val clip = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("sudo dnf install python3", clip?.getItemAt(0)?.text.toString())
        a.plugins.onNeeds()
        rule.onNodeWithTag("plugin-needs-check").performClick()
        shown("plugin-confirm-text")
        rule.onNodeWithTag("plugin-confirm-text").assertTextContains("herdr plugin link", substring = true)
        assertTrue(a.plugins.needsRan.isEmpty())
    }

    @Test fun whatItWorksWithIsPlainAndOnlyThereWhileAServerLacksIt() = screen({}) {
        rule.onNodeWithTag("plugin-more-${p.key}").performScrollTo().performClick()
        rule.onNodeWithTag("plugin-works-with-${p.key}").assertTextEquals("Works with: herdr and Python 3.")
        rule.onNodeWithTag("plugin-status-${p.key}-fixture-b").assertTextEquals("Not installed")
        rule.onNodeWithTag("plugin-state-${p.key}-fixture-b").assertDoesNotExist()
        a.plugins.onNeeds()
        val job = rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        rule.waitUntil(10_000) { rule.runOnIdle { job.isCompleted } }; rule.waitForIdle()
        rule.onNodeWithTag("plugin-works-with-${p.key}").assertDoesNotExist()
        rule.onNodeWithTag("plugin-status-${p.key}-fixture-a").assertTextEquals("Not installed")
        rule.onNodeWithTag("plugin-state-${p.key}-fixture-a").assertDoesNotExist()
    }
}
