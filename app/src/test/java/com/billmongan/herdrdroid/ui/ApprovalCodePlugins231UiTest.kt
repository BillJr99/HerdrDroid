package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.1: the approval code and "Run as me" sit under the Approval code plugin, for the servers that they concern. */
@RunWith(AndroidJUnit4::class)
// Robolectric never comes to rest with a text field in a wider dialog (robolectric#8460). ApprovalCodeRest235Test shows that the app does.
@Config(qualifiers = "w320dp-h1600dp")
class ApprovalCodePlugins231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** Neither server has a tool until [setup] says so. */
    private fun screen(setup: AskRig.() -> Unit, test: AskRig.() -> Unit) {
        val rig = AskRig()
        for (side in listOf(rig.a, rig.b)) { side.plugins.listWorks = true; side.hasTool = false; side.codeTool.there = false }
        rig.setup()
        // 2.3.6: the approval-code settings are on the plugin's own page, so these tests open it, which is
        // what the Plugins row does for a person.
        rule.runOnUiThread { rig.vm.openPlugin(AppPlugin.APPROVAL_CODE) }
        // PluginScreen scrolls itself, so it is set directly (2.3.6).
        rule.setContent { PluginScreen(rig.vm, AppPlugin.APPROVAL_CODE, null, com.billmongan.herdrdroid.Screen.Tabs) }
        try {
            rule.waitUntil(10_000) { rule.runOnIdle { listOf(rig.a, rig.b).all { s ->
                rig.vm.pluginChecks.state(s.server.id, AppPlugin.APPROVAL_CODE) != PluginState.Checking && rig.vm.waiting.code.answered(s.server.id) } } }
            rule.waitForIdle()
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.plugin() {
        a.plugins.herdr[AppPlugin.APPROVAL_CODE.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/approval-code")
        a.plugins.links += "user-totp"
    }
    // 2.3.6: the settings are on the plugin's own page, whose settings block carries this tag.
    private fun lines(id: String) = rule.onNode(hasTestTag("approval-code-$id") and hasAnyAncestor(hasTestTag("plugin-settings-approval-code")))
    private fun own(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("approval-code-fixture-a")))

    @Test fun onlyAServerWithThePluginHasLines() = screen({ plugin() }) {
        lines(a.server.id).assertExists()
        lines(b.server.id).assertDoesNotExist()
    }

    @Test fun aServerThatIsNotConnectedSaysSoInsteadOfGoingMissing() = screen({ plugin() }) {
        rule.runOnUiThread { state("link", com.billmongan.herdrdroid.Link.OFFLINE) }
        rule.waitForIdle()
        rule.onNode(hasTestTag("approval-code-away-fixture-a") or hasTestTag("approval-code-fixture-a")).performScrollTo().assertExists()
        rule.onNodeWithTag("approval-code-away-fixture-b").assertDoesNotExist()
        lines(b.server.id).assertDoesNotExist()
        rule.runOnUiThread { state("current", b.server) }
        rule.waitForIdle()
        rule.onNodeWithTag("approval-code-away-fixture-b").performScrollTo().assertExists()
        rule.onNode(androidx.compose.ui.test.hasText("Not connected.") and hasAnyAncestor(hasTestTag("approval-code-away-fixture-b"))).assertExists()
    }

    @Test fun aServerWithItsOwnToolOffersManageAndCancelKeepsIt() = screen({ a.codeTool.there = true; a.plugins.theirs += "user-totp" }) {
        rule.onNodeWithTag("plugin-state-approval-code-fixture-a").performScrollTo().assertTextEquals("Installed. Manage keeps the server’s original as a backup.")
        rule.onNodeWithTag("plugin-button-approval-code-fixture-a").performScrollTo().assertTextEquals("Manage").performClick()
        rule.onNodeWithTag("plugin-confirm").assertTextEquals("Manage")
        rule.onNodeWithTag("plugin-cancel").performClick()
        assertEquals(true, a.plugins.uploaded.isEmpty())
        rule.onNodeWithTag("plugin-more-approval-code").assertDoesNotExist()
        rule.onNodeWithTag("plugin-remove-approval-code-fixture-a").assertDoesNotExist()
        own("code-create").assertExists()
        assertEquals("a tool that was there opens no setup", null, vm.waiting.code.setup)
    }

    @Test fun anOlderToolHasAnUpdateInItsRowAndNoSetupOfItsOwn() = screen({ a.codeTool.there = true; a.codeTool.plain = "key: present\nlocked out: no\n"
        a.plugins.theirs += "user-totp"; a.plugins.older += "user-totp" }) {
        rule.onNodeWithTag("plugin-state-approval-code-fixture-a").performScrollTo().assertTextEquals("Update available: this server has an older code tool.")
        rule.onNodeWithTag("plugin-button-approval-code-fixture-a").assertTextEquals("Manage")
        own("code-plain").assertExists(); own("code-replace").assertDoesNotExist(); own("code-create").assertDoesNotExist(); own("code-queue-limit").assertDoesNotExist()
    }

    @Test fun aNewToolWithoutAKeyOffersItsSetup() = screen({ plugin(); a.codeTool.beside = "key: present\nlocked out: no\n" }) {
        own("code-waits").performScrollTo().assertExists()
        own("code-set-up-new").performScrollTo().performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { !vm.waiting.code.looking } }; rule.waitForIdle()
        rule.onNodeWithTag("code-from-fixture-a").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("code-key-file").assertExists()
        rule.onNodeWithText("stays as it is", substring = true).assertExists()
    }

    @Test fun anInstallOpensTheSetupForThatServer() = screen({ a.codeTool.there = true }) {
        rule.runOnUiThread { vm.pluginChecks.run(a.server.id, AppPlugin.APPROVAL_CODE, PluginAct.INSTALL) }
        rule.waitUntil(10_000) { rule.runOnIdle { vm.waiting.code.setup != null } }
        rule.onNodeWithText("${a.server.label} makes a new key", substring = true).assertExists()
        assertEquals("no key before the phone's lock was opened", 0, a.codeTool.made)
        rule.runOnUiThread { vm.waiting.code.close() }; rule.waitForIdle()
        own("code-create").performScrollTo().assertExists()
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
