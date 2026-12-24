package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.cogload.CogloadPrefs
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.plugins.PluginAct
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.store.AppPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the Plugins screen: each plugin with its own settings where a server has it, and agent messaging. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h1600dp")
class PluginsScreen2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val approvals = FakePlugins.Entry("1.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")
    private val setting = "plugin-setting-APPROVAL_NOTICE"

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig(); rig.a.plugins.listWorks = true; rig.b.plugins.listWorks = true
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }
    private fun AskRig.open(font: Float = 1f, back: Screen = Screen.Home) {
        vm.screen = Screen.Plugins(back)
        rule.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { PluginsScreen(vm, back) } }
    }
    private fun AskRig.settled(id: String = a.server.id) = rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }
    private fun AskRig.look() { rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }.let { job -> rule.waitUntil(10_000) { rule.runOnIdle { job.isCompleted } } } }

    @Test fun settingsShowOnlyWhereTheirPluginIsAndMessagingAlways() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        open(); settled(); settled(b.server.id)
        rule.onNodeWithTag("approval-notice-${a.server.id}").assertExists()
        rule.onNodeWithTag("approval-notice-${b.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertIsSelected()
        rule.onNodeWithTag("coordinator-advice-${b.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("plugin-setting-MESSAGE_PAUSE").assertDoesNotExist()
        for (p in AppPlugin.entries) rule.onNodeWithTag("plugin-button-${p.key}-${a.server.id}").assertExists()
        rule.onNodeWithText("Agent cross-server messaging").performScrollTo().assertExists()
        rule.onNodeWithText("It needs no plugin on a server", substring = true).assertExists()
        // Two of the same control on one page are told apart by what they say.
        rule.onNodeWithContentDescription("Lower quota limit").assertExists()
        rule.onNodeWithContentDescription("Lower quota limit for questions and approvals").assertExists()
    }

    @Test fun coordinatorAdviceDefaultsOnAndRemembersEachServersChoice() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        b.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        open(); settled(); settled(b.server.id)
        rule.onNodeWithText("Ask the coordinator for a recommendation").assertExists()
        fun first(mode: String) = rule.onNodeWithTag("coordinator-advice-$mode-${a.server.id}")
        fun saved() = AppPrefs(app).let { it.coordinatorAdviceOff to it.coordinatorAdviceIdle }
        val here = setOf(a.server.id)
        first("always").assertIsSelected()
        first("never").performScrollTo().performClick().assertIsSelected()
        rule.onNodeWithTag("coordinator-advice-always-${b.server.id}").assertIsSelected()
        assertEquals(here to emptySet<String>(), saved())
        first("idle").performClick().assertIsSelected()
        first("never").assertIsNotSelected()
        assertEquals(emptySet<String>() to here, saved())
        first("always").performClick().assertIsSelected()
        assertEquals(emptySet<String>() to emptySet<String>(), saved())
    }

    @Test fun anInstallShowsTheSettingsAndARemovalHidesThem() = rig {
        open(); settled()
        rule.onNodeWithTag(setting).assertDoesNotExist()
        fun run(act: PluginAct) {
            rule.runOnUiThread { vm.pluginChecks.run(a.server.id, AppPlugin.APPROVALS, act) }
            rule.waitUntil(10_000) { rule.runOnIdle { vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS)?.running == false } }
        }
        run(PluginAct.INSTALL)
        rule.onNodeWithTag("approval-notice-${a.server.id}").performScrollTo().assertIsOn()
        run(PluginAct.REMOVE)
        rule.onNodeWithTag(setting).assertDoesNotExist()
    }

    @Test fun anOfflineServerKeepsWhatItHadAndSaysSo() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        a.plugins.listWorks = false
        open(); settled()
        rule.onNodeWithTag("approval-notice-${a.server.id}").assertExists()
        rule.onNodeWithTag("plugin-state-approvals-${a.server.id}").assertTextContains("It was there at the last look.", substring = true)
    }

    @Test fun aLookThatConfirmsAGonePluginHidesItsSettings() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        open(); settled()
        rule.onNodeWithTag(setting).assertExists()
        a.plugins.herdr.clear()
        a.plugins.herdr[AppPlugin.COGLOAD.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        look()
        rule.onNodeWithTag("plugin-button-approvals-${a.server.id}").assertTextContains("Install")
        // A fresh answer that the plugin is gone hides its settings, though their values stay.
        rule.onNodeWithTag(setting).assertDoesNotExist()
        // The pause shows while a server has the plugin, so it can be started here.
        rule.onNodeWithTag("plugin-setting-MESSAGE_PAUSE").assertExists()
    }

    /** What an app that is updated had stored: the keys are the old ones, and nothing is lost while its group is hidden. */
    @Test fun storedChoicesAreKept() {
        app.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).edit().putBoolean("agentMessagingEnabled", true)
            .putBoolean("crossServerNotice", true).putBoolean("askBeforeAgentMessages", true).putInt("crossServerNoticeQuota", 80).commit()
        rig {
            open(); settled()
            rule.onNodeWithText("Agent cross-server messaging").assertIsOn()
            rule.onNodeWithText("Tell agents about cross-server messaging").assertIsOn()
            rule.onNodeWithTag("ask-before-agent-messages").assertIsOn()
            rule.onNodeWithText("Skip agents at or above 80% of quota").assertExists()
            rule.runOnUiThread { vm.changeApprovalNotice(a.server.id, true) }
            rule.onNodeWithTag(setting).assertDoesNotExist()
            assertEquals(setOf(a.server.id), AppPrefs(app).approvalNoticeServers)
        }
    }

    @Test fun howOftenIsChosenForEachNoticeAndKept() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        vm.changeApprovalNotice(a.server.id, true); vm.changeAgentMessaging(true)
        open(); settled()
        rule.onNodeWithTag("approval-notice-hours").performScrollTo().performClick()
        rule.onNodeWithTag("approval-notice-hours-8").performClick()
        rule.onNodeWithText("How often: Every 8 hours at most").assertExists()
        rule.onNodeWithTag("notice-hours").performScrollTo().performClick()
        rule.onNodeWithTag("notice-hours-24").performClick()
        assertEquals(8 to 24, AppPrefs(app).run { approvalNoticeHours to crossServerNoticeHours })
    }

    @Test fun aPauseCanBeEndedWhereNoServerHasTheCoordinator() {
        CogloadPrefs.setQuiet(app, true)
        rig {
            open(); settled()
            rule.onNodeWithTag("settings-resume-messages").performScrollTo().performClick()
            rule.onNodeWithTag("settings-pause-messages").assertExists()
        }
    }

    @Test fun backGoesWhereItCameFrom() = rig {
        val from = Screen.Settings(Screen.Tabs)
        open(back = from)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(from, vm.screen) }
    }

    @Test fun aTextThatIsBeingEditedAndThePlaceSurviveARotation() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        val page = StateRestorationTester(rule)
        page.setContent { PluginsScreen(vm, Screen.Home) }
        settled()
        rule.onNodeWithTag("approval-notice-edit").performScrollTo().performClick()
        rule.onNodeWithTag("approval-notice-field").performTextReplacement("Half a sentence")
        page.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("approval-notice-field").assertTextContains("Half a sentence")
    }

    @Test @Config(qualifiers = "w320dp-h480dp") fun largeTextOnANarrowPhoneKeepsEveryControlOnScreen() = rig { fits() }
    @Test @Config(qualifiers = "w640dp-h320dp-land") fun largeTextOnAPhoneOnItsSideKeepsEveryControlOnScreen() = rig { fits(640) }

    private fun AskRig.fits(width: Int = 320) {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; a.plugins.herdr[AppPlugin.COGLOAD.id] = FakePlugins.Entry("1.0.0", true, "/work/other")
        look(); vm.changeApprovalNotice(a.server.id, true); vm.changeAgentMessaging(true)
        open(font = 2f); settled()
        for (tag in listOf("approval-notice-${a.server.id}", "approval-notice-hours", "approval-notice-now", "approval-notice-include-limited", "approval-notice-edit",
            "settings-pause-messages", "notice-hours", "notice-now", "ask-before-agent-messages")) {
            val b = rule.onNodeWithTag(tag).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$tag $b", b.left >= 0.dp && b.right <= width.dp && b.bottom - b.top >= 40.dp)
        }
        for (said in listOf("Lower quota limit", "Raise quota limit for questions and approvals")) {
            val b = rule.onNodeWithContentDescription(said).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$said $b", b.left >= 0.dp && b.right <= width.dp)
        }
    }

    /** What a screen reader goes through: the page, each plugin's name before its button and its settings, messaging last. */
    @Test fun headingsAndControlsAreReadInOrder() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        open(); settled()
        val read = mutableListOf<String>(); val headings = mutableListOf<String>()
        fun walk(n: SemanticsNode) {
            val said = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
            if (said != null) read += said
            if (n.config.contains(SemanticsProperties.Heading)) headings += said.orEmpty()
            n.children.forEach(::walk)
        }
        walk(rule.onRoot().fetchSemanticsNode())
        assertEquals(listOf("Plugins", "On your servers") + AppPlugin.entries.map { it.label } + listOf("Built in", "Agent messaging"), headings)
        val order = listOf(AppPlugin.APPROVALS.label, "Installed: ${AppPlugin.APPROVALS.label} on ${a.server.label}", "Tell agents how you answer", "On ${a.server.label}", "Agent messaging", "Agent cross-server messaging")
            .map { read.indexOf(it) }
        assertTrue("$order in $read", order.none { it < 0 } && order == order.sorted())
    }
}
