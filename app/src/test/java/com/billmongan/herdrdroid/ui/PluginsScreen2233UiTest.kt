package com.billmongan.herdrdroid.ui

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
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

/** 2.2.33: the Plugins screen: each plugin with its own settings where a server has it. */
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
    private fun AskRig.open(font: Float = 1f, back: Screen = Screen.Home) = rule.showPluginPages(this, font, back)
    private fun AskRig.detail(plugin: AppPlugin = AppPlugin.APPROVALS) {
        rule.onNodeWithTag("plugin-row-${plugin.key}").performScrollTo().performClick()
        settled(); settled(b.server.id)
    }
    private fun AskRig.settled(id: String = a.server.id) = rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { vm.pluginChecks.state(id, it) == PluginState.Checking } } }
    private fun AskRig.look() { rule.runOnUiThread { vm.pluginChecks.check(a.server.id) }.let { job -> rule.waitUntil(10_000) { rule.runOnIdle { job.isCompleted } } } }

    @Test fun everyPluginOffersSettingsAndBothQueueInstallsOfferRemoval() = rig {
        val plugin = AppPlugin.APPROVAL_QUEUE
        for (host in listOf(a, b)) {
            host.plugins.herdr[plugin.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + plugin.home)
            host.plugins.links += plugin.links.map { it.name }
        }
        open(); settled(); settled(b.server.id)
        for (p in AppPlugin.entries) rule.onNodeWithTag("plugin-open-" + p.key).performScrollTo().assertExists()
        rule.onNodeWithTag("plugin-open-" + plugin.key).performScrollTo().performClick()
        settled(); settled(b.server.id)
        rule.onNodeWithTag("plugin-more-" + plugin.key).assertDoesNotExist()
        for (host in listOf(a, b)) {
            rule.onNodeWithTag("plugin-remove-" + plugin.key + "-" + host.server.id).performScrollTo().performClick()
            rule.onNodeWithTag("plugin-confirm-text").assertTextContains(host.server.label, substring = true)
            rule.onNodeWithTag("plugin-cancel").performClick()
        }
    }

    @Test fun serverManagedQueueExplainsWhyOnlyTheOtherServerOffersRemoval() = rig {
        val plugin = AppPlugin.APPROVAL_QUEUE
        a.plugins.theirs += plugin.links.map { it.name }
        b.plugins.herdr[plugin.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/" + plugin.home)
        b.plugins.links += plugin.links.map { it.name }
        open(); detail(plugin)
        rule.onNodeWithTag("plugin-remove-approval-queue-fixture-a").assertDoesNotExist()
        rule.onNodeWithTag("plugin-kept-approval-queue-fixture-a").assertTextContains(a.server.label, substring = true)
        rule.onNodeWithTag("plugin-remove-approval-queue-fixture-b").assertExists()
    }

    @Test fun settingsShowOnlyWhereTheirPluginIsAndMessagingLivesInSettings() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        open(); settled(); settled(b.server.id)
        rule.onNodeWithText("Agent cross-server messaging").assertDoesNotExist()
        rule.onNodeWithText("It needs no plugin on a server", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Lower quota limit").assertDoesNotExist()
        detail()
        rule.onNodeWithTag("approval-notice-${a.server.id}").assertExists()
        rule.onNodeWithTag("approval-notice-${b.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("settings-pause-messages").assertDoesNotExist()
        rule.onNodeWithContentDescription("Lower quota limit for questions and approvals").assertExists()
    }

    @Test fun coordinatorAdviceDefaultsOnAndRemembersEachServersChoice() = rig {
        open(); detail(AppPlugin.ADVICE)
        rule.onNodeWithText("Ask the coordinator for a recommendation").assertExists()
        fun first(mode: String) = rule.onNodeWithTag("coordinator-advice-$mode-${a.server.id}")
        fun saved() = AppPrefs(app).let { it.coordinatorAdviceOff to it.coordinatorAdviceIdle }
        val here = setOf(a.server.id)
        first("always").assertIsSelected()
        first("never").performClick().assertIsSelected()
        rule.onNodeWithTag("coordinator-advice-always-${b.server.id}").assertIsSelected()
        assertEquals(here to emptySet<String>(), saved())
        first("idle").performClick().assertIsSelected()
        first("never").assertIsNotSelected()
        assertEquals(emptySet<String>() to here, saved())
        first("always").performClick().assertIsSelected()
        assertEquals(emptySet<String>() to emptySet<String>(), saved())
    }

    @Test fun anInstallShowsTheSettingsAndARemovalHidesThem() = rig {
        // Start on the detail page so the list cannot launch a competing check.
        rule.showPluginPages(this, back = Screen.Home, plugin = AppPlugin.APPROVALS)
        settled()
        settled(b.server.id)
        rule.onNodeWithTag("plugin-row-approvals-${a.server.id}").assertExists()
        rule.onNodeWithTag(setting).assertDoesNotExist()
        fun run(act: PluginAct) {
            val job = rule.runOnUiThread { checkNotNull(vm.pluginChecks.run(a.server.id, AppPlugin.APPROVALS, act)) }
            rule.waitUntil(10_000) { rule.runOnIdle { job.isCompleted } }
            rule.runOnIdle {
                val work = checkNotNull(vm.pluginChecks.work(a.server.id, AppPlugin.APPROVALS))
                assertTrue(work.text, !work.running && !work.failed && work.asks.isEmpty())
            }
            settled()
            rule.runOnIdle {
                val checks = vm.pluginChecks
                val plugin = AppPlugin.APPROVALS
                val state = checks.state(a.server.id, plugin)
                assertEquals("After $act, state=$state", act == PluginAct.INSTALL,
                    checks.shows(a.server.id, plugin) && !checks.off(a.server.id, plugin))
            }
        }
        run(PluginAct.INSTALL)
        val notice = "approval-notice-${a.server.id}"
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(notice).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag(notice).performScrollTo().assertIsOn()
        run(PluginAct.REMOVE)
        rule.onNodeWithTag(setting).assertDoesNotExist()
    }

    @Test fun anOfflineServerKeepsWhatItHadAndSaysSo() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        a.plugins.listWorks = false
        look() // A quick revisit uses the cached result until a fresh check fails.
        open(); detail()
        rule.onNodeWithTag("approval-notice-${a.server.id}").assertExists()
        rule.onNodeWithTag("plugin-state-approvals-${a.server.id}").assertTextContains("It was there at the last look.", substring = true)
    }

    @Test fun aLookThatConfirmsAGonePluginHidesItsSettings() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; look()
        open(); detail()
        rule.onNodeWithTag(setting).assertExists()
        a.plugins.herdr.clear()
        a.plugins.herdr[AppPlugin.COGLOAD.id] = FakePlugins.Entry("1.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        look()
        rule.onNodeWithTag("plugin-button-approvals-${a.server.id}").assertTextContains("Install")
        // A fresh answer that the plugin is gone hides its settings, though their values stay.
        rule.onNodeWithTag("plugin-kept-approvals-fixture-a").assertDoesNotExist()
        rule.onNodeWithTag("plugin-remove-approvals-fixture-a").assertDoesNotExist()
        rule.onNodeWithTag(setting).assertDoesNotExist()
    }

    /** What an app that is updated had stored: the keys are the old ones, and nothing is lost while its group is hidden. */
    @Test fun storedChoicesAreKept() {
        app.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).edit().putBoolean("agentMessagingEnabled", true)
            .putBoolean("crossServerNotice", true).putBoolean("askBeforeAgentMessages", true).putInt("crossServerNoticeQuota", 80).commit()
        rig {
            open(); settled()
            rule.runOnIdle { vm.openSetting(findSettings("Agent cross-server messaging").single { it.label == "Agent cross-server messaging" }) }
            rule.onNodeWithText("Agent cross-server messaging").assertIsOn()
            rule.onNodeWithText("Tell agents about cross-server messaging").assertIsOn()
            rule.onNodeWithTag("ask-before-agent-messages").assertIsOn()
            rule.onNodeWithText("Skip agents at or above 80% of quota").assertExists()
            rule.onNodeWithContentDescription("Back").performClick()
            detail()
            rule.runOnUiThread { vm.changeApprovalNotice(a.server.id, true) }
            rule.onNodeWithTag(setting).assertDoesNotExist()
            assertEquals(setOf(a.server.id), AppPrefs(app).approvalNoticeServers)
        }
    }

    @Test fun howOftenIsChosenForEachNoticeAndKept() = rig {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals
        vm.changeApprovalNotice(a.server.id, true); vm.changeAgentMessaging(true)
        open(); detail()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("approval-notice-hours").fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag("approval-notice-hours").performScrollTo().performClick()
        rule.onNodeWithTag("approval-notice-hours-8").performClick()
        rule.onNodeWithText("How often: Every 8 hours at most").assertExists()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { vm.openPart(SettingsPart.MESSAGING) }
        rule.onNodeWithTag("notice-hours").performScrollTo().performClick()
        rule.onNodeWithTag("notice-hours-24").performClick()
        assertEquals(8 to 24, AppPrefs(app).run { approvalNoticeHours to crossServerNoticeHours })
    }

    @Test fun backGoesWhereItCameFrom() = rig {
        val from = Screen.Settings(Screen.Tabs)
        open(back = from)
        rule.onNodeWithContentDescription("Back").performClick()
        rule.runOnIdle { assertEquals(from, vm.screen) }
    }

    @Test @Config(qualifiers = "w320dp-h480dp") fun largeTextOnANarrowPhoneKeepsEveryControlOnScreen() = rig { fits() }
    @Test @Config(qualifiers = "w640dp-h320dp-land") fun largeTextOnAPhoneOnItsSideKeepsEveryControlOnScreen() = rig { fits(640) }

    private fun AskRig.fits(width: Int = 320) {
        a.plugins.herdr[AppPlugin.APPROVALS.id] = approvals; a.plugins.herdr[AppPlugin.COGLOAD.id] = FakePlugins.Entry("1.0.0", true, "/work/other")
        look(); vm.changeApprovalNotice(a.server.id, true); vm.changeAgentMessaging(true)
        open(font = 2f); settled()
        fun fits(vararg tags: String) {
            for (tag in tags) {
                val b = rule.onNodeWithTag(tag).performScrollTo().getUnclippedBoundsInRoot()
                assertTrue("$tag $b", b.left >= 0.dp && b.right <= width.dp && b.bottom - b.top >= 40.dp)
            }
        }
        fun fitsLabel(said: String) {
            val b = rule.onNodeWithContentDescription(said).performScrollTo().getUnclippedBoundsInRoot()
            assertTrue("$said $b", b.left >= 0.dp && b.right <= width.dp)
        }
        fits("plugins-check", "plugin-row-approvals")
        rule.runOnIdle { vm.openPart(SettingsPart.MESSAGING) }
        fits("notice-hours", "notice-now", "ask-before-agent-messages")
        fitsLabel("Lower quota limit")
        rule.onNodeWithContentDescription("Back").performClick()
        detail()
        fits("approval-notice-${a.server.id}", "approval-notice-hours", "approval-notice-now", "approval-notice-include-limited",
            "plugin-remove-approvals-${a.server.id}", "plugin-on-approvals-${a.server.id}")
        fitsLabel("Raise quota limit for questions and approvals")
        rule.onNodeWithContentDescription("Back").performClick()
        detail(AppPlugin.COGLOAD)
        fits("plugin-settings-cogload")
    }

    /** Check the list's reading order and then the page that opens from the Approvals row. */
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
        assertEquals(listOf("Plugins", "Updates", "On your servers") + AppPlugin.entries.map { it.label }, headings)
        fun inOrder(vararg labels: String) {
            val order = labels.map { read.indexOf(it) }
            assertTrue("$order in $read", order.none { it < 0 } && order == order.sorted())
        }
        assertTrue("Agent messaging" !in read)
        detail()
        read.clear()
        walk(rule.onRoot().fetchSemanticsNode())
        inOrder(AppPlugin.APPROVALS.label, "On your servers", "Tell agents how you answer", "Send notices")
    }
}
