package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WorkInfo
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ChatMenuItem
import com.billmongan.herdrdroid.ui.ChatMenuKeys
import com.billmongan.herdrdroid.ui.ChatMenuState
import com.billmongan.herdrdroid.ui.ChatOverflowMenu
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.TmpCloseOffer
import com.billmongan.herdrdroid.ui.WorkScreen
import com.billmongan.herdrdroid.ui.chatMenuItems
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (Bill, 2026-12-04: "the 3 dot menu in the top right in chat view is kind of a mess"): the Chat view's
 * top-right menu is short and grouped; the debug tools moved to Settings, Diagnostics (SettingsDiagnostics2215UiTest);
 * Background and Ctrl+Enter live in the running pill's view and Close session in the drawer, and both are checked
 * here where they now live.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class ChatMenu2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "menu2215", name = "M", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private val removed = listOf(
        "Copy debug bundle", "Share debug bundle", "Export pane screen", "Pane reads…",
        "Background task (Ctrl+B)", "Ctrl+Enter (Claude send now)", "Close session…",
    )

    private val full = ChatMenuState(
        live = false, fullTerminal = false, hasPane = true, hasAgent = true, canFind = true, hasHistory = true,
        headerShowsModel = false, sessions = true, thinking = true, modeInfo = null,
        modeMenus = listOf("Permissions" to "Permissions: auto…"), warningDetails = true,
    )

    @Test fun itemsComeInThreeGroupsMostUsedFirst() {
        val items = chatMenuItems(full)
        assertEquals(listOf("Terminal view", "Find in chat", "History", "Files",
            "Change model…", "Sessions…", "Thinking…", "Permissions: auto…",
            "Export as Markdown", "Warning details", "Usage history, all agents"), items.map { it.label })
        assertEquals(listOf(1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3), items.map { it.group })
        removed.forEach { r -> assertFalse(r, items.any { it.label.startsWith(r.removeSuffix("…")) }) }
        assertEquals("mode:Permissions", items.first { it.label.startsWith("Permissions") }.key)
    }

    // 2.2.17 (Bill: "model picker isn't in the three dot menu"): it is there with a model in the header too.
    @Test fun changeModelIsInTheMenuAlsoWhereTheHeaderShowsAModel() {
        assertTrue(chatMenuItems(full.copy(headerShowsModel = true)).any { it.key == ChatMenuKeys.MODEL && it.label == "Change model…" })
        assertTrue(chatMenuItems(full).any { it.key == ChatMenuKeys.MODEL })
    }

    // An agent with no model change says so, greyed; never nothing.
    @Test fun anAgentWithNoModelChangeShowsItGreyedWithTheReason() {
        val item = chatMenuItems(full.copy(noModelChange = "mystery")).single { it.key == ChatMenuKeys.MODEL }
        assertFalse(item.enabled)
        assertEquals("Change model: not available for mystery", item.label)
    }

    @Test fun liveChatKeepsOnlyWhatAppliesToIt() {
        val items = chatMenuItems(full.copy(live = true))
        assertEquals(listOf(ChatMenuKeys.FIND, ChatMenuKeys.HISTORY, ChatMenuKeys.FILES,
            ChatMenuKeys.EXPORT_MARKDOWN, ChatMenuKeys.WARNINGS, ChatMenuKeys.USAGE), items.map { it.key })
    }

    @Test fun temporaryCloseAppearsOnlyForARegisteredTemporaryPane() {
        // S2 (PLAN 3.2): the top-right menu offers the guarded close only for a verified
        // registered temporary pane, in group 3, and never as the generic close.
        val pane = Pane("p1", "w2:t101", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp1", terminalId = "t1")
        val offer = TmpCloseOffer("srv", "p1", "w2:t101", "pi-tmp1", com.billmongan.herdrdroid.herdr.Occupant.of(pane))
        val items = chatMenuItems(full.copy(registeredTmp = offer))
        assertEquals("Close temporary pane…", items.last().label)
        assertEquals(ChatMenuKeys.TMP_CLOSE, items.last().key)
        assertEquals(3, items.last().group)
        assertFalse(chatMenuItems(full).any { it.key == ChatMenuKeys.TMP_CLOSE })
        assertFalse(chatMenuItems(full.copy(live = true, registeredTmp = offer)).any { it.key == ChatMenuKeys.TMP_CLOSE })
    }

    @Test fun aStaleVerifiedOfferNeverMatchesANewSession() {
        // The offer race: a verified offer for one server/pane/occupant must not render or be
        // clickable for a different session, however similar its ids look.
        val pane = Pane("p1", "w2:t101", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp1", terminalId = "t1", sessionId = "s1")
        val offer = TmpCloseOffer("srv", "p1", "w2:t101", "pi-tmp1", com.billmongan.herdrdroid.herdr.Occupant.of(pane))
        assertTrue(offer.matches("srv", pane))
        assertFalse(offer.matches("other", pane))
        assertFalse(offer.matches(null, pane))
        assertFalse(offer.matches("srv", null))
        assertFalse(offer.matches("srv", pane.copy(tabId = "w2:t999")))
        assertFalse(offer.matches("srv", pane.copy(tabLabel = "pi-tmp2")))
        assertFalse(offer.matches("srv", pane.copy(sessionId = "s2")))
        assertFalse(offer.matches("srv", pane.copy(terminalId = "t2")))
        assertFalse(offer.matches("srv", pane.copy(id = "p2")))
    }

    @Test fun readOnlyModeIsShownDisabledOnlyWithoutModeMenus() {
        val withInfo = chatMenuItems(full.copy(modeMenus = emptyList(), modeInfo = "plan"))
        val info = withInfo.single { it.key == ChatMenuKeys.MODE_INFO }
        assertEquals("Mode: plan", info.label)
        assertFalse(info.enabled)
        assertFalse(chatMenuItems(full.copy(modeInfo = "plan")).any { it.key == ChatMenuKeys.MODE_INFO })
        assertEquals("Chat view", chatMenuItems(full.copy(fullTerminal = true)).first().label)
    }

    @Test fun menuDrawsDividersBetweenGroupsInOrder() {
        val items = chatMenuItems(full)
        val picked = mutableListOf<ChatMenuItem>()
        rule.setContent { ChatOverflowMenu(true, items, onDismiss = {}) { picked += it } }
        val tops = items.map { rule.onNodeWithTag("chat-menu-" + it.key).assertIsDisplayed().getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        assertEquals(2, rule.onAllNodesWithTag("chat-menu-divider").fetchSemanticsNodes().size)
        rule.onNodeWithText("Sessions…").performClick()
        rule.runOnIdle { assertEquals(listOf(ChatMenuKeys.SESSIONS), picked.map { it.key }) }
    }

    /** An idle Claude pane on a connected server (no writes needed). */
    private class Idle : Herdr.Commands {
        override val connection: Any? = Any()
        private val pane = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.endsWith("'pane' 'get' 'p1'") -> ExecResult(0, """{"result":{"pane":$pane}}""", "")
            command.contains("'pane' 'read'") -> ExecResult(0, "──\n❯ \n──", "")
            else -> ExecResult(0, "", "")
        }
        // The menu's temporary-close probe sends tmp_pane.py on stdin; this pane is not a
        // registered temporary one, so the registry reads as unknown and no item is offered.
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult =
            ExecResult(0, "", "")
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun claudeVm(connected: Boolean = true): AppViewModel = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            if (connected) field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Idle()))
            state(v, "current", server)
            state(v, "link", if (connected) Link.CONNECTED else Link.OFFLINE)
            v.holdReconnectForTest()
            state(v, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t1")))
            v.openPane("p1")
        }
    }.also { vm = it }

    @Test fun claudeChatMenuHasTheTidyItemsAndNoneOfTheMovedOnes() {
        val v = claudeVm()
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNodeWithContentDescription("More").performClick()
        val shown = listOf(ChatMenuKeys.VIEW, ChatMenuKeys.FILES, ChatMenuKeys.SESSIONS, ChatMenuKeys.USAGE)
        val tops = shown.map { rule.onNodeWithTag("chat-menu-$it").assertIsDisplayed().getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        rule.onNodeWithText("Terminal view").assertIsDisplayed()
        removed.forEach { rule.onNodeWithText(it, substring = true).assertDoesNotExist() }
        rule.onNodeWithText("Terminal view").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Chat view").assertIsDisplayed()
        removed.forEach { rule.onNodeWithText(it, substring = true).assertDoesNotExist() }
    }

    private fun res(path: String) = checkNotNull(ChatMenu2215UiTest::class.java.getResource(path)).readText().replace("\r", "")

    @Test fun backgroundAndCtrlEnterAreInTheRunningPillsView() {
        val v = claudeVm(connected = false)
        val screen = res("/screens/claude/captured-2.1.332-background/foreground-tick-a.txt")
        rule.runOnUiThread {
            state(v, "workScreens", mapOf("p1" to screen))
            state(v, "work", mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)))
        }
        rule.runOnIdle { assertTrue(v.claudeKeyOffer("p1") is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready) }
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        rule.onNodeWithText("Background it (Ctrl+B)").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Send now (Ctrl+Enter)").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun closeSessionIsOnTheSessionsLongPressMenuInTheDrawerWithItsConfirmation() {
        val v = claudeVm(connected = false)
        rule.setContent { SessionDrawer(v) }
        val name = rule.runOnIdle { com.billmongan.herdrdroid.ui.sessionName(v.pane("p1")!!) }
        rule.onNodeWithText(name).performTouchInput { longClick() }
        rule.onNodeWithText("Close session…").assertIsDisplayed().performClick()
        rule.onNodeWithText("Close session").assertIsDisplayed()
    }
}
