package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.PluginWork
import com.billmongan.herdrdroid.plugins.pluginChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the list on the Plugins screen as it is drawn and tapped. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class PluginsSettings2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun screen(plugin: AppPlugin? = AppPlugin.APPROVALS, font: Float = 1f, test: AskRig.() -> Unit) {
        val rig = AskRig()
        rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        rule.showPluginPages(rig, font, plugin = plugin)
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.settled(id: String = a.server.id) = rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }
    private fun status(p: AppPlugin, server: String = "fixture-a") = rule.onNodeWithTag("plugin-status-${p.key}-$server").performScrollTo()
    private fun direct(p: AppPlugin) = rule.onNodeWithTag("plugin-more-${p.key}").assertDoesNotExist()
    private fun button(p: AppPlugin, server: String = "fixture-a") = rule.onNodeWithTag("plugin-button-${p.key}-$server").performScrollTo()

    @Test fun automaticAnswersRequireSeparateConfirmations() {
        val rig = AskRig()
        val vm = rig.vm
        val server = rig.a.server.id
        val visible = mutableStateOf(true)
        try {
            rule.setContent {
                if (visible.value) androidx.compose.foundation.layout.Column {
                    AutomaticControls(vm, server)
                }
            }
            val questions = rule.onNodeWithTag("auto-answer-questions-$server")
            val approvals = rule.onNodeWithTag("auto-answer-approvals-$server")
            questions.assertIsOff().performClick()
            rule.onNodeWithText("Cancel").performClick()
            questions.assertIsOff().performClick()
            rule.runOnIdle { visible.value = false }
            rule.waitForIdle()
            rule.runOnIdle { visible.value = true }
            rule.onNodeWithTag("auto-answer-confirm-$server").assertDoesNotExist()
            questions.assertIsOff().performClick()
            rule.onNodeWithText("Turn on").performClick()
            questions.assertIsOn()
            approvals.assertIsOff().performClick()
            rule.onNodeWithText("delete files or publish work", substring = true).assertExists()
            rule.onNodeWithText("Cancel").performClick()
            approvals.assertIsOff().performClick()
            rule.onNodeWithText("Turn on").performClick()
            approvals.assertIsOn()
            assertTrue(rig.b.server.id !in vm.pluginChecks.recommendations.autoAnswerApprovals)
            questions.performClick().assertIsOff()
            approvals.performClick().assertIsOff()
            rule.onNodeWithTag("auto-answer-confirm-$server").assertDoesNotExist()
        } finally {
            rule.runOnUiThread { rig.close() }
        }
    }

    @Test fun removalTracksOwnershipAndAvailabilityForEveryPlugin() {
        val installed = PluginState.Installed("1.0", true)
        for (p in AppPlugin.entries) {
            fun allowed(state: PluginState, live: Boolean = true, busy: Boolean = false) =
                removalReason(p, state, live, busy) == null
            assertEquals(p.label, p != AppPlugin.BOARD, allowed(installed))
            assertEquals(p.label, p != AppPlugin.BOARD && p != AppPlugin.HERDR_BRIDGE, allowed(installed.copy(enabled = false)))
            assertTrue(p.label, !allowed(installed.copy(theirs = true)))
            assertTrue(p.label, !allowed(installed.copy(own = "/work/mine")))
            assertTrue(p.label, !allowed(installed, live = false))
            assertTrue(p.label, !allowed(installed, busy = true))
            assertTrue(p.label, !allowed(PluginState.Checking))
            assertTrue(p.label, !allowed(PluginState.Absent()))
        }
    }

    @Test fun oneButtonForEachState() {
        val p = AppPlugin.APPROVALS
        val installed = PluginState.Installed("1.0.0", true)
        assertEquals(PluginButton("Install", true, PluginAct.INSTALL), pluginButton(p, PluginState.Absent(), null))
        assertEquals("grey with the reason", PluginButton("Install", false, PluginAct.INSTALL), pluginButton(p, PluginState.Absent("no Hermes"), null))
        assertEquals(PluginButton("Installed", false), pluginButton(p, installed, null))
        assertEquals(PluginButton("Update from 1.0.0 to 1.1.0", true, PluginAct.UPDATE), pluginButton(p, installed.copy(newer = "1.1.0"), null))
        assertEquals("a version it cannot read is just Update", PluginButton("Update", true, PluginAct.UPDATE), pluginButton(p, installed.copy(version = null, newer = "1.1.0"), null))
        assertEquals("Update from 1.0.0 to 1.1.0", updateButton(PluginState.Installed("1.0.0", true, newer = "1.1.0")))
        assertEquals("Update", updateButton(PluginState.Installed("1.0.0", true)))
        assertEquals("Update", updateButton(PluginState.Installed("1.0.0", true, newer = "1.1.0").copy(version = null)))
        assertEquals(PluginButton("Turn on", true, PluginAct.ENABLE), pluginButton(p, installed.copy(enabled = false), null))
        assertEquals("looks again", PluginButton("Retry", true), pluginButton(p, PluginState.Unknown("why"), null))
        assertEquals(PluginButton("Checking…", false), pluginButton(p, PluginState.Checking, null))
        assertEquals(PluginButton("Working…", false), pluginButton(p, PluginState.Absent(), PluginWork("Uploading", running = true)))
        val own = installed.copy(own = "/work/mine", newer = "1.1.0")
        val install = PluginButton("Install", true, PluginAct.INSTALL)
        assertEquals(install, pluginButton(p, own, null))
        assertEquals("an old Board in another folder too", install, pluginButton(AppPlugin.BOARD, own, null))
        val changed = own.copy(changed = true)
        assertEquals(install, pluginButton(AppPlugin.BOARD, changed, null))
        assertEquals(install, pluginButton(AppPlugin.APPROVALS, own.copy(newer = null), null))
        assertEquals("disabled outside plugin offers Install directly", install, pluginButton(p, own.copy(enabled = false), null))
        assertEquals(install, pluginButton(p, own.copy(own = "another folder"), null))
        assertTrue(checkNotNull(pluginStateText(AppPlugin.BOARD, changed)).startsWith("Installed, changed on this server."))
        assertEquals(install, pluginButton(AppPlugin.HERDR_BRIDGE, own, null))
        assertEquals(install, pluginButton(AppPlugin.HERDR_BRIDGE, own.copy(own = AppPlugin.HERDR_BRIDGE.folder), null))
        assertTrue(checkNotNull(pluginStateText(p, PluginState.Unknown("why"))).startsWith("Could not check"))
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    fun questionsNamesTheSettingsFileAndShowsQueueing() = screen(AppPlugin.QUESTIONS) {
        settled()
        button(AppPlugin.QUESTIONS).performClick()
        rule.onNodeWithTag("plugin-confirm-text").assertTextContains("~/.claude/settings.json", substring = true)
            .assertTextContains("AskUserQuestion", substring = true)
        assertFalse(a.plugins.questionsOn)
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.QUESTIONS)?.running == false } }
        rule.onNodeWithTag("question-hooks-questions-fixture-a").performScrollTo()
            .assertTextContains("Questions queue by themselves: on", substring = true)
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/reports/tests/questions/automatic.png",
            roborazziOptions = com.github.takahirom.roborazzi.RoborazziOptions(taskType = com.github.takahirom.roborazzi.RoborazziTaskType.Record))
    }

    @Test fun installAsksOnceThenRunsAndTheButtonGoes() = screen {
        settled()
        rule.onNodeWithTag("plugin-destination-approvals-${a.server.id}").assertTextEquals("Applies on ${a.server.label}")
        button(AppPlugin.APPROVALS).assertIsEnabled().performClick()
        rule.onNodeWithTag("plugin-confirm-text").assertTextContains("herdr plugin link ~/.local/share/herdrdroid/plugins/approvals", substring = true)
        assertEquals(emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-cancel").performClick()
        assertEquals(emptyList<String>(), a.plugins.ran)
        button(AppPlugin.APPROVALS).performClick()
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        // 2.3.5: nothing to do, so no button.
        status(AppPlugin.APPROVALS).assertTextEquals("Up to date")
        rule.onNodeWithTag("plugin-button-approvals-fixture-a").assertDoesNotExist()
        direct(AppPlugin.APPROVALS)
        rule.onNodeWithTag("plugin-remove-approvals-fixture-a").assertExists()
    }

    @Test fun somethingOfYoursInTheWayAsksAndKeepingIsTheFirstChoice() = screen {
        a.plugins.edited["approvals/approvals.py"] = "0".repeat(64)
        settled()
        fun ask() {
            button(AppPlugin.APPROVALS).performClick(); rule.onNodeWithTag("plugin-confirm").performClick()
            rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.asks?.size == 1 } }
        }
        ask()
        rule.onNodeWithTag("plugin-clash-text").assertTextContains("~/.local/share/herdrdroid/plugins/approvals/approvals.py was changed", substring = true)
        rule.onNodeWithTag("plugin-clash-keep").performClick()
        assertEquals(emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-work-approvals-fixture-a").performScrollTo().assertTextContains("Your files stay as they are", substring = true)
        ask()
        rule.onNodeWithTag("plugin-clash-replace").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        rule.onNodeWithTag("plugin-work-approvals-fixture-a").performScrollTo().assertTextContains("Your old files are in", substring = true)
    }

    @Test fun aPluginThatWasThereAlreadyShowsItsSwitchWhichStaysOffUntilTapped() = screen {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.0.0", true, "/work/mine")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        assertEquals(emptySet<String>(), vm.approvalNoticeServers)
        rule.onNodeWithTag("approval-notice-${a.server.id}").performScrollTo().assertIsOff().performClick().assertIsOn()
        assertEquals(setOf(a.server.id), vm.approvalNoticeServers)
        rule.onNodeWithTag("approval-notice-${b.server.id}").assertDoesNotExist()
    }

    @Test fun approvalsWithoutAQueueSaysWhatItGivesThere() = screen {
        a.plugins.there = setOf("python3")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        button(AppPlugin.APPROVALS).assertIsEnabled().assertTextEquals("Install")
        rule.onNodeWithTag("plugin-state-approvals-fixture-a").assertTextContains("tells agents how to ask you questions", substring = true)
    }

    @Test fun everyServerHasARowOfItsOwnAndNoneIsChosen() = screen(AppPlugin.COGLOAD) {
        a.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        b.plugins.herdr["herdrdroid.cogload"] = FakePlugins.Entry("0.9.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id); vm.pluginChecks.check(b.server.id) }
        settled(); settled(b.server.id)
        rule.onNodeWithTag("plugins-server").assertDoesNotExist()
        status(AppPlugin.COGLOAD).assertTextEquals("Up to date")
        button(AppPlugin.COGLOAD, b.server.id).assertTextEquals("Update from 0.9.0 to 1.0.0")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithTag("plugin-row-approvals").performScrollTo().performClick()
        settled(); settled(b.server.id)
        button(AppPlugin.APPROVALS, b.server.id).performClick(); rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(b.server.id, AppPlugin.APPROVALS)?.running == false } }
        status(AppPlugin.APPROVALS, b.server.id).assertTextEquals("Up to date")
        button(AppPlugin.APPROVALS).assertTextEquals("Install")
        assertEquals("only the server whose button was tapped", emptyList<String>(), a.plugins.ran)
    }

    @Test fun aSlowServerHoldsUpOnlyItsOwnRows() = screen(AppPlugin.COGLOAD) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        // The gate holds one read: the look that the screen itself began has to be over.
        settled(); settled(b.server.id)
        a.plugins.gate = gate
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id); vm.pluginChecks.check(b.server.id) }
        settled(b.server.id)
        status(AppPlugin.COGLOAD).assertTextEquals("Checking…")
        button(AppPlugin.COGLOAD, b.server.id).assertTextEquals("Install").assertIsEnabled()
        gate.complete(Unit); settled()
    }

    @Test fun aServerThatIsAwaySaysWhy() = screen(AppPlugin.COGLOAD) {
        settled(); settled(b.server.id)
        rule.runOnUiThread { seed(error = "Connection refused"); state("servers", vm.servers.map { if (it.id == b.server.id) it.copy(useKey = false, passwordCipher = null) else it }) }
        rule.waitForIdle()
        rule.onNodeWithTag("plugin-state-cogload-${b.server.id}").performScrollTo().assertTextEquals("Sign in needed. It was not there at the last look.")
        button(AppPlugin.COGLOAD, b.server.id).assertTextEquals("Sign in").performClick()
        assertEquals(com.billmongan.herdrdroid.Screen.Servers, rule.runOnIdle { vm.screen })
        assertEquals("Not connected.", awayText(signIn = false, known = null))
        assertEquals("Not connected. It was there at the last look.", awayText(signIn = false, known = true))
    }

    @Test fun eachRowNamesTheBundledVersion() = screen {
        val shipped = Regex("""^version = "([^"]+)"""", RegexOption.MULTILINE).find(java.io.File("../plugins/approvals/plugin.toml").readText())!!.groupValues[1]
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry(shipped, true, "/home/dev/.local/share/herdrdroid/plugins/approvals")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        status(AppPlugin.APPROVALS).assertTextEquals("Up to date")
        direct(AppPlugin.APPROVALS)
        rule.onNodeWithTag("plugin-version-approvals").performScrollTo().assertTextEquals("Version $shipped in this app.")
    }

    /** 2.3.5: a second dialog waits until the first one is closed. */
    @Test fun onlyOneDialogShowsAtATime() {
        val shown = mutableStateOf(setOf("one", "two"))
        val turns = androidx.compose.runtime.mutableStateListOf<Any>()
        rule.setContent { for (name in listOf("one", "two", "three")) androidx.compose.runtime.key(name) { if (name in shown.value) InTurn(turns) { androidx.compose.material3.Text(name) } } }
        rule.onNodeWithText("one").assertExists(); rule.onNodeWithText("two").assertDoesNotExist()
        rule.runOnIdle { shown.value = setOf("one", "two", "three") }
        rule.onNodeWithText("one").assertExists(); rule.onNodeWithText("three").assertDoesNotExist()
        rule.runOnIdle { shown.value = setOf("two", "three") }
        rule.onNodeWithText("two").assertExists(); rule.onNodeWithText("three").assertDoesNotExist()
    }

    /** 2.3.6: the Coordinator's settings are on its own page now, so the row opens it and Back returns here. */
    @Test fun theCoordinatorsSettingsOpenOnItsPageAndBackReturnsHere() = screen(null) {
        settled()
        rule.onNodeWithTag("plugin-row-cogload").performScrollTo().performClick()
        assertEquals(Screen.Plugin(AppPlugin.COGLOAD.key, null, Screen.Plugins(Screen.Tabs)), rule.runOnIdle { vm.screen })
        rule.onNodeWithTag("plugin-settings-cogload").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(Screen.Plugins(Screen.Tabs), rule.runOnIdle { vm.screen })
    }

    @Test fun savesListsTheManifestPaths() = screen {
        settled()
        direct(AppPlugin.APPROVALS)
        for (leaf in AppPlugin.APPROVALS.leaves) rule.onNodeWithText("~/$leaf").assertExists()
        assertTrue(AppPlugin.APPROVALS.leaves.isNotEmpty())
    }

    @Test fun aPartialPluginWarnsUntilDismissed() = screen {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id); vm.pluginChecks.check(b.server.id) }
        settled(); settled(b.server.id)
        rule.onNodeWithTag("plugin-partial-approvals").performScrollTo()
            .assertTextContains("On ${a.server.label} but not on ${b.server.label}.")
        // 2.3.1: the line names the servers, so there is no button that lists them again.
        rule.onNodeWithText("See").assertDoesNotExist()
        rule.onNodeWithTag("plugin-partial-dismiss-approvals").performScrollTo().performClick()
        rule.onNodeWithTag("plugin-partial-approvals").assertDoesNotExist()
    }

    @Test fun leftoversAreOfferedAfterARemove() = screen {
        fun run(act: PluginAct) {
            rule.runOnUiThread { vm.pluginChecks.run(a.server.id, AppPlugin.APPROVALS, act) }
            rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        }
        run(PluginAct.INSTALL); run(PluginAct.REMOVE)
        a.plugins.leftoverPresent += "\$HOME/.local/share/herdrdroid/plugins/approvals"
        rule.onNodeWithTag("plugin-leftovers-approvals-fixture-a").performScrollTo().performClick()
        rule.onNodeWithTag("plugin-confirm-text")
            .assertTextContains("~/.local/share/herdrdroid/plugins/approvals", substring = true)
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        rule.onNodeWithTag("plugin-work-approvals-fixture-a").assertTextContains("Removed leftovers", substring = true)
        assertTrue(a.plugins.leftoverPresent.isEmpty())
    }

    @Test @Config(qualifiers = "w320dp-h480dp") fun aSmallScreenWithLargeTextKeepsEveryButtonOnScreen() = screen(font = 2f) {
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("0.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals", com.billmongan.herdrdroid.plugins.PluginFiles.CHANGED)
        rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }
        settled()
        direct(AppPlugin.APPROVALS)
        // The changed Approvals has no main button of its own: replacing it is the user's choice.
        fun fits(tag: String) {
            val b = rule.onNodeWithTag(tag).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= 320.dp && b.bottom - b.top >= 40.dp)
        }
        fits("plugin-remove-approvals-fixture-a")
        fits("plugin-replace-approvals-fixture-a")
        for (p in AppPlugin.entries.filter { it != AppPlugin.APPROVALS && vm.pluginChecks.state(a.server.id, it) is PluginState.Absent }) {
            rule.onNodeWithContentDescription("Back").performClick()
            rule.onNodeWithTag("plugin-row-${p.key}").performScrollTo().performClick()
            settled()
            fits("plugin-button-${p.key}-${a.server.id}")
        }
    }
}
