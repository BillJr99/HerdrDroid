package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.openWhatsNewTarget
import androidx.compose.foundation.layout.Column
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.herdr.ApprovalNotice
import com.billmongan.herdrdroid.herdr.CrossServerNotice
import com.billmongan.herdrdroid.needText
import com.billmongan.herdrdroid.plugins.AppPlugin
import com.billmongan.herdrdroid.FakePlugins
import com.billmongan.herdrdroid.plugins.PluginState
import com.billmongan.herdrdroid.plugins.pluginChecks
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.5: the left menu, the pages of settings, the search over them, and the list and pages of plugins. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h6000dp")
class Pages235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        for (s in listOf(rig.a, rig.b)) s.plugins.listWorks = true
        rig.a.plugins.herdr[AppPlugin.APPROVALS.id] = FakePlugins.Entry("9.0.0", true, "/home/dev/.local/share/herdrdroid/plugins/approvals")
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.screens(font: Float = 1f) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font),
                LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {})) {
                when (val s = vm.screen) {
                    is Screen.Settings -> SettingsScreen(vm, s.back)
                    is Screen.Part -> SettingsPartScreen(vm, s)
                    is Screen.Plugins -> PluginsScreen(vm, s.back)
                    is Screen.Plugin -> PluginScreen(vm, AppPlugin.entries.single { it.key == s.plugin }, s.server, s.back)
                    Screen.Usage -> UsageScreen(vm)
                    Screen.Servers -> ServersScreen(vm)
                    Screen.Cogload -> CogloadScreen(vm)
                    Screen.Questions -> QuestionsScreen(vm)
                    Screen.WhatsNew -> WhatsNewScreen(vm)
                    else -> SessionDrawer(vm)
                }
            }
        }
    }
    private fun AskRig.show(screen: Screen) { rule.runOnUiThread { vm.screen = screen }; rule.waitForIdle() }
    private fun AskRig.settled() {
        rule.waitUntil(10_000) { rule.runOnIdle { AppPlugin.entries.none { p -> listOf(a, b).any { vm.pluginChecks.state(it.server.id, p) == PluginState.Checking } } } }
        rule.waitForIdle()
    }
    private fun said(): List<String> {
        val all = mutableListOf<String>()
        fun walk(n: SemanticsNode) {
            // A link named "Approval code" is not the setting on the page it opens.
            val row = n.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("plugin-row-") == true
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { if (!row || it.text != AppPlugin.APPROVAL_CODE.label) all += it.text }
            n.children.forEach(::walk)
        }
        walk(rule.onRoot().fetchSemanticsNode())
        return all
    }

    /** The search promises a place for each setting: it is there, and nowhere else. */
    @Test fun everySettingIsOnExactlyOneScreen() = rig {
        // Private panes is available only on servers with Coordinator recommendations turned on.
        val advice = AppPlugin.ADVICE
        a.plugins.herdr[advice.id] = FakePlugins.Entry("1.2.3", true, "/home/dev/" + advice.home)
        a.plugins.script = { _, _ -> org.json.JSONObject("""{"ok":true,"running":true,"names":[],"panes":[]}""") }
        screens()
        val pages = SettingsPart.entries.associate { it.title to Screen.Part(it, Screen.Home) } + mapOf("Usage" to Screen.Usage, "Servers" to Screen.Servers,
            "Coordinator" to Screen.Cogload, "Plugins" to Screen.Plugins(Screen.Home))
        val plugins = AppPlugin.entries.associate { it.key to Screen.Plugin(it.key, null, Screen.Tabs) }
        val all = (pages + plugins).mapValues { (_, screen) ->
            show(screen)
            if (screen is Screen.Plugins || screen is Screen.Plugin) settled()
            said()
        }
        for (e in SETTINGS_INDEX) {
            val on = all.filterValues { any -> any.any { it == e.label || it.startsWith(e.label + " (") } }.keys
            val want = setOf(e.plugin?.key ?: e.where)
            assertEquals(e.label, want, on)
        }
    }

    /** With the largest letters on a small phone a title may wrap between words, never inside one. */
    @Test @Config(sdk = [34], qualifiers = "w320dp-h640dp") fun noTitleBreaksInsideAWord() = rig {
        screens(font = 2f)
        val pages = SettingsPart.entries.associate { it.title to Screen.Part(it, Screen.Home) } + mapOf("Coordinator" to Screen.Cogload, "Waiting on you" to Screen.Questions,
            "Usage" to Screen.Usage, "HerdrDroid" to Screen.Servers, "What's new" to Screen.WhatsNew, "Plugins" to Screen.Plugins(Screen.Home), "Settings" to Screen.Settings(Screen.Home))
        for ((title, screen) in pages) {
            show(screen)
            val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            val bar = rule.onAllNodes(androidx.compose.ui.test.hasText(title) and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading), useUnmergedTree = true).fetchSemanticsNodes().first()
            bar.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(got)
            val r = got.single()
            for (line in 0 until r.lineCount - 1) assertTrue("$title breaks at ${r.getLineEnd(line)}", title[r.getLineEnd(line) - 1] == ' ')
            assertTrue("$title is cut", (0 until r.lineCount).none { r.getLineRight(it) > r.size.width })
        }
    }

    /** 2.3.6 row 32: at 360 dp with normal letters "Waiting on you" is one line, not two. */
    @Test @Config(sdk = [34], qualifiers = "w360dp-h800dp") fun waitingOnYouIsOneLineAt360Dp() = rig {
        screens()
        show(Screen.Questions)
        val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        val bar = rule.onAllNodes(androidx.compose.ui.test.hasText("Waiting on you") and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading), useUnmergedTree = true).fetchSemanticsNodes().first()
        bar.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(got)
        assertEquals("Waiting on you wraps at 360 dp", 1, got.single().lineCount)
    }

    @Test fun eachEntryOfTheLeftMenuOpensItsScreenAndBackReturns() = rig {
        screens()
        val from = Screen.Agent(vm.panes.first().id)
        val entries = mapOf("Waiting on you" to Screen.Questions, "Coordinator" to Screen.Cogload, "Usage" to Screen.Usage, "Servers" to Screen.Servers, "Plugins" to Screen.Plugins(from),
            "Voice Control" to Screen.Part(SettingsPart.VOICE, from), "Notifications" to Screen.Part(SettingsPart.NOTIFICATIONS, from),
            "Diagnostics" to Screen.Part(SettingsPart.DIAGNOSTICS, from), "Settings" to Screen.Settings(from))
        for ((entry, screen) in entries) {
            show(from)
            rule.onNodeWithText(entry).performScrollTo().performClick(); rule.waitForIdle()
            assertEquals(entry, screen, rule.runOnIdle { vm.screen })
            if (screen is Screen.Part || screen is Screen.Settings || screen is Screen.Plugins) {
                rule.onNodeWithContentDescription("Back").performClick()
                assertEquals("back from $entry", from, rule.runOnIdle { vm.screen })
            }
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w360dp-h500dp") fun theListKeepsItsPlaceAndASectionStartsAtItsTop() = rig {
        screens(font = 1.6f); show(Screen.Settings(Screen.Tabs))
        rule.onNodeWithTag("settings-appearance").assertTextContains("Match phone", substring = true)
        rule.onNodeWithTag("settings-updates").performScrollTo()
        val place = rule.runOnIdle { vm.pagePlaces["settings"] }
        assertTrue("scrolled: $place", (place ?: 0) > 0)
        rule.onNodeWithTag("settings-updates").performClick(); rule.waitForIdle()
        assertEquals(Screen.Part(SettingsPart.UPDATES, Screen.Settings(Screen.Tabs)), rule.runOnIdle { vm.screen })
        assertEquals(0, rule.runOnIdle { vm.pagePlaces["UPDATES"] })
        rule.onNodeWithTag("whats-new").performScrollTo().performClick(); rule.waitForIdle()
        assertEquals(Screen.WhatsNew, rule.runOnIdle { vm.screen })
        rule.runOnUiThread { vm.leavePage() }; rule.waitForIdle()
        rule.onNodeWithContentDescription("Back").performClick(); rule.waitForIdle()
        assertEquals(Screen.Settings(Screen.Tabs) to place, rule.runOnIdle { vm.screen to vm.pagePlaces["settings"] })
    }

    @Test fun theSearchFindsWhatMovedAndGoesThere() = rig {
        screens()
        fun find(words: String, label: String): Screen {
            show(Screen.Settings(Screen.Tabs))
            rule.onNodeWithTag("settings-find").performTextReplacement(words)
            rule.onNode(androidx.compose.ui.test.hasTestTag("settings-found") and androidx.compose.ui.test.hasText(label)).performClick(); rule.waitForIdle()
            return rule.runOnIdle { vm.screen }
        }
        val settings = Screen.Settings(Screen.Tabs)
        assertEquals(Screen.Part(SettingsPart.NOTIFICATIONS, settings), find("quiet", "Quiet hours"))
        assertEquals(Screen.Usage, find("limit 80", "Tell me when a limit passes 80% or 95%, or resets"))
        rule.runOnUiThread { vm.leavePage() }
        assertEquals("back to the search", settings, rule.runOnIdle { vm.screen })
        assertEquals(Screen.Plugin(AppPlugin.ADVICE.key, null, settings), find("recommend coordinator", "Ask the coordinator for a recommendation"))
        assertEquals(Screen.Cogload, find("pause messages", "Pause messages"))
        assertEquals(Screen.Servers, find("keep connected", "Keep connected in the background"))
        assertEquals(settings, rule.runOnIdle { vm.serversBack })
        assertEquals(Screen.Plugin(AppPlugin.APPROVAL_CODE.key, null, settings), find("run as me", "Run as me"))
        show(settings); rule.onNodeWithTag("settings-find").performTextReplacement("zzz")
        rule.onNodeWithText("Nothing found.").assertIsDisplayed()
    }

    /** Opened from a menu later, a page does not go back to an old place. */
    @Test fun anOldWayBackIsForgotten() = rig {
        rule.runOnUiThread {
            vm.screen = Screen.Settings(Screen.Tabs); vm.openFrom(Screen.Usage)
            vm.screen = Screen.Questions; vm.screen = Screen.Usage; vm.leavePage()
            assertTrue("${vm.screen}", vm.screen !is Screen.Settings)
        }
    }

    /** Updates, What's new, a page from there, and Back the same way: by the arrow and by the phone's own Back. */
    @Test fun backFromWhatsNewKeepsTheWay() = rig {
        val updates = Screen.Part(SettingsPart.UPDATES, Screen.Settings(Screen.Home))
        rule.runOnUiThread {
            for (target in listOf(com.billmongan.herdrdroid.herdr.WhatsNewTarget.PLUGINS, com.billmongan.herdrdroid.herdr.WhatsNewTarget.COORDINATOR)) {
                vm.screen = updates; vm.openWhatsNew(); vm.openWhatsNewTarget(target)
                (vm.screen as? Screen.Plugins)?.let { vm.screen = it.back } ?: vm.leavePage()
                assertEquals("$target", Screen.WhatsNew, vm.screen)
                vm.leavePage()
                assertEquals("$target", updates, vm.screen)
            }
            vm.openWhatsNew(); vm.screen = Screen.Questions; vm.screen = Screen.WhatsNew; vm.leavePage()
            assertTrue("${vm.screen}", vm.screen != updates)
        }
    }

    /** The coordinator link opens the current server. A card opens the server that sent it. */
    @Test fun theCoordinatorPageIsAboutOneServer() = rig {
        screens(); show(Screen.Cogload)
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertDoesNotExist()
        rule.onNodeWithTag("coordinator-advice-always-${b.server.id}").assertDoesNotExist()
        fun top(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
        assertTrue(top("coordinator-settings-advice") < top("cogload-draft") && top("cogload-draft") < top("coordinator-settings-pause"))
        rule.onNodeWithTag("coordinator-recommendations-link").performScrollTo().performClick()
        assertEquals(Screen.Plugin(AppPlugin.ADVICE.key, a.server.id, Screen.Cogload), rule.runOnIdle { vm.screen })
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertExists()
        rule.onNodeWithTag("coordinator-advice-always-${b.server.id}").assertDoesNotExist()
        rule.runOnUiThread { vm.screen = Screen.Questions; vm.openAdviceSettings(b.server.id) }; rule.waitForIdle()
        assertEquals(Screen.Plugin(AppPlugin.ADVICE.key, b.server.id, Screen.Questions), rule.runOnIdle { vm.screen })
        rule.onNodeWithTag("coordinator-advice-always-${b.server.id}").assertExists()
        rule.onNodeWithTag("coordinator-advice-always-${a.server.id}").assertDoesNotExist()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(Screen.Questions, rule.runOnIdle { vm.screen })
    }

    @Test fun theGearOfWaitingOnYouOpensTheTimedDefault() = rig {
        screens(); show(Screen.Questions)
        rule.onNodeWithTag("waiting-settings").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Pick a reversible recommended option after a wait").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(Screen.Questions, rule.runOnIdle { vm.screen })
    }

    @Test fun theListShowsUpdatesAndEachRowOpensItsOwnServerDetails() = rig {
        val old = FakePlugins.Entry("0.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        a.plugins.herdr[AppPlugin.COGLOAD.id] = old; b.plugins.herdr[AppPlugin.COGLOAD.id] = old
        val list = Screen.Plugins(Screen.Home)
        screens(); show(list); settled()
        rule.onNodeWithTag("plugin-row-cogload").assertTextContains("Update available")
        rule.onNodeWithTag("plugin-row-board").assertTextContains("Not installed").performClick(); settled()
        assertEquals(Screen.Plugin(AppPlugin.BOARD.key, null, list), rule.runOnIdle { vm.screen })
        rule.onNodeWithTag("plugin-status-board-fixture-a").assertTextEquals("Not installed")
        rule.onNodeWithTag("plugin-status-cogload-fixture-a").assertDoesNotExist()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(list, rule.runOnIdle { vm.screen }); settled()
        rule.onNodeWithTag("plugin-row-cogload").performClick(); settled()
        rule.onNodeWithTag("plugin-status-cogload-fixture-a").assertTextEquals("Update available")
        rule.onNodeWithTag("plugin-status-board-fixture-a").assertDoesNotExist()
    }

    @Test fun oneCheckCoversEveryServerAndNamesTheSilentOne() = rig {
        a.plugins.herdr.clear()
        a.plugins.herdr[AppPlugin.COGLOAD.id] = FakePlugins.Entry("0.1.0", true, "/home/dev/.local/share/herdrdroid/plugins/cogload")
        screens(); show(Screen.Plugins(Screen.Home)); settled()
        rule.runOnUiThread { seed(error = "Connection refused") }
        rule.onNodeWithTag("plugins-check").assertIsEnabled().performClick()
        rule.waitUntil(10_000) { rule.runOnIdle { !vm.pluginChecks.updates.checking } }; rule.waitForIdle()
        rule.onNodeWithTag("plugins-silent").assertTextContains(b.server.label, substring = true)
        rule.onNodeWithTag("plugins-up-to-date").assertDoesNotExist()
        assertEquals("a check changes nothing", emptyList<String>(), a.plugins.ran)
        rule.onNodeWithTag("plugin-update-now-cogload-fixture-a").performClick()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>().also { a.plugins.gate = it }
        rule.onNodeWithTag("plugin-confirm").performClick()
        rule.waitUntil(20_000) { rule.runOnIdle { vm.pluginChecks.work("fixture-a", AppPlugin.COGLOAD)?.running == true } }; rule.waitForIdle()
        rule.onNodeWithTag("plugins-working").assertExists()
        rule.onNodeWithTag("plugins-up-to-date").assertDoesNotExist()
        gate.complete(Unit)
        rule.waitUntil(20_000) { rule.runOnIdle { vm.pluginChecks.updates.ready.isEmpty() && vm.pluginChecks.work("fixture-a", AppPlugin.COGLOAD)?.running == false } }; rule.waitForIdle()
        rule.onNodeWithTag("plugins-up-to-date").assertTextEquals("Up to date on ${a.server.label}.")
    }

    @Test fun aServerThatWasCheckedInPartIsNotUpToDate() = rig {
        // The rig's own older plugin would be an update to install, and the result names that instead.
        a.plugins.herdr.clear()
        a.plugins.hermes = null; b.plugins.hermes = null
        screens(); show(Screen.Plugins(Screen.Home)); settled()
        fun check() {
            rule.onNodeWithTag("plugins-check").assertIsEnabled().performClick()
            rule.waitUntil(10_000) { rule.runOnIdle { !vm.pluginChecks.updates.checking } }; rule.waitForIdle()
        }
        check()
        val hermes = AppPlugin.entries.first { it.host == com.billmongan.herdrdroid.plugins.PluginHost.HERMES }.label
        rule.onNodeWithTag("plugins-partly").assertTextContains("$hermes on ${a.server.label}", substring = true)
        rule.onNodeWithTag("plugins-up-to-date").assertDoesNotExist()
        a.plugins.hermes = "[]"
        check()
        rule.onNodeWithTag("plugins-up-to-date").assertTextEquals("Up to date on ${a.server.label}.")
        b.plugins.hermes = "[]"
        check()
        rule.onNodeWithTag("plugins-up-to-date").assertTextEquals("Everything is up to date.")
        rule.onNodeWithTag("plugins-partly").assertDoesNotExist()
    }

    @Test fun pickingTheSameServerKeepsTheAgent() {
        val here = com.billmongan.herdrdroid.store.Server(id = "a", name = "Harbor", host = "harbor.example", port = 22, user = "dev", herdrPath = "herdr")
        val picked = mutableListOf<String>()
        // One under the other, as its screens have them: without a column the second field lies over the first and takes the tap.
        rule.setContent { Column { ServerAndAgentFields(listOf(here, here.copy(id = "b", name = "Meadow")), here, { picked += it.id }, listOf("claude"), "claude", "") {} } }
        fun pick(n: Int) { rule.onAllNodes(androidx.compose.ui.test.hasText("Change"))[0].performClick(); rule.onAllNodes(androidx.compose.ui.test.hasText(if (n == 0) "Harbor" else "Meadow") and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isPopup()))[0].performClick(); rule.waitForIdle() }
        pick(0)
        assertEquals(emptyList<String>(), picked)
        pick(1)
        assertEquals(listOf("b"), picked)
    }

    @Test @Config(sdk = [34], qualifiers = "w320dp-h640dp") fun theTwoButtonsOfServersDoNotTouch() = rig {
        screens(); show(Screen.Servers)
        val find = rule.onNodeWithText("Find on this network").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val add = rule.onNodeWithContentDescription("Add server").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$find $add", find.right <= add.left || find.bottom <= add.top)
    }

    /** 2.3.5: the two buttons lay over the end of the list, one of them without a background. */
    @Test @Config(sdk = [34], qualifiers = "w320dp-h640dp") fun theButtonsOfServersAreUnderTheList() = rig {
        screens(); show(Screen.Servers)
        val bar = rule.onNodeWithTag("servers-buttons").fetchSemanticsNode().boundsInRoot
        val list = rule.onNode(androidx.compose.ui.test.hasScrollAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("$list $bar", list.bottom <= bar.top)
    }

    @Test fun theColumnsOfATableLineUp() {
        rule.setContent { MarkdownText("| File | Lines |\n|---|---|\n| a-long-name.css | 48 |\n| b.js | 1200 |", 16f, androidx.compose.ui.text.font.FontFamily.Default) }
        fun left(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().positionInRoot.x
        assertEquals(listOf(left("File"), left("File")), listOf(left("a-long-name.css"), left("b.js")))
        assertEquals(listOf(left("Lines"), left("Lines")), listOf(left("48"), left("1200")))
        assertTrue(left("Lines") > left("File"))
    }

    @Test fun anAgentHasTheNameOfTheLeftMenuOnItsCardToo() {
        val p = Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "/fixture/demo", tabLabel = "website", terminalId = "t1")
        rule.setContent { PaneCard(p, "", null, null, checking = false) {} }
        assertEquals("Claude · website", sessionName(p))
        rule.onNodeWithText("Claude · website").assertIsDisplayed()
        rule.onNodeWithText("demo").assertIsDisplayed()
    }

    @Test fun theKeysOfACardAreExplainedInTheReadmeAndNotOnEachCard() {
        rule.setContent { Column { PromptCard(Prompt("Plant now?", listOf(Choice("Yes", "1", true), Choice("No", "2", false)), selected = "1"), "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}) } }
        rule.onNodeWithText("Yes").assertExists()
        rule.onNodeWithText("types its key", substring = true).assertDoesNotExist()
        assertTrue("Each button of a card types its key into the tab" in java.io.File("../README.md").readText())
    }

    @Test fun oneAgentNeedsYou() = assertEquals(listOf("1 needs you", "2 need you"), listOf(1, 2).map(::needText))

    @Test fun theWordsForSeveralServers() {
        val old = PluginState.Installed("1.0.0", true, newer = "1.1.0")
        val (current, absent, off) = listOf(pluginStatus(old.copy(newer = null), false), pluginStatus(PluginState.Absent(), false), pluginStatus(old, away = true))
        fun all(vararg s: Pair<String, String>) = pluginStands(s.toList())
        assertEquals("Installed", all("Harbor" to current, "Meadow" to current))
        assertEquals("one that is away is named by the check", "Installed", all("Harbor" to current, "Meadow" to off))
        assertEquals("Not on Meadow", all("Harbor" to current, "Meadow" to absent))
        assertEquals("Update available on Harbor", all("Harbor" to pluginStatus(old, false), "Meadow" to current))
        assertEquals("Not installed", all("Harbor" to absent, "Meadow" to absent))
        assertEquals("Not connected", all("Harbor" to off, "Meadow" to off))
        assertEquals("1 update available · 2 not installed", all("Harbor" to pluginStatus(old, false), "Meadow" to absent, "Orchard" to absent))
        assertEquals("Not connected", pluginStatus(old, away = true))
    }

    /** Each guide quotes the notice the app sends to agents. */
    @Test fun theGuidesHaveTheWholeNotices() {
        val readme = java.io.File("../README.md").readText()
        assertTrue(ApprovalNotice.DEFAULT in readme)
        val messaging = java.io.File("../docs/cross-server-messages.md").readText()
        val example = listOf("claude on labbox", "codex on labbox")
        assertTrue(checkNotNull(CrossServerNotice.text(example)) in messaging)
        assertTrue(checkNotNull(CrossServerNotice.text(example, ask = true)).substringAfter("codex on labbox") in messaging)
    }

    @Test @Config(sdk = [34], qualifiers = "w320dp-h9000dp") fun atTheLargestFontEveryControlIsWideEnoughAndOnTheScreen() = rig {
        screens(font = 2f)
        val tap = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
        for (screen in listOf(Screen.Settings(Screen.Home), Screen.Plugins(Screen.Home)) + SettingsPart.entries.map { Screen.Part(it, Screen.Home) }) {
            show(screen); if (screen is Screen.Plugins) settled()
            val density = rule.density
            for (n in rule.onAllNodes(tap).fetchSemanticsNodes()) with(density) {
                val b = n.boundsInRoot
                val name = "$screen: ${n.config.getOrNull(SemanticsProperties.Text) ?: n.config.getOrNull(SemanticsProperties.ContentDescription)}"
                assertTrue("$name $b", b.left >= 0f && b.right <= 320.dp.toPx() + 1)
                assertTrue("$name is ${n.touchBoundsInRoot.height.toDp()} high", n.touchBoundsInRoot.height.toDp().value >= 47f)
            }
        }
    }
}
