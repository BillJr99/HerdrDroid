package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ChatMenuItem
import com.billmongan.herdrdroid.ui.ChatMenuKeys
import com.billmongan.herdrdroid.ui.openChatTool
import com.billmongan.herdrdroid.ui.ChatMenuState
import com.billmongan.herdrdroid.ui.ChatOverflowMenu
import com.billmongan.herdrdroid.ui.SessionDrawer
import com.billmongan.herdrdroid.ui.TmpCloseOffer
import com.billmongan.herdrdroid.ui.WorkScreen
import com.billmongan.herdrdroid.ui.chatMenuItems
import org.junit.After
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.15 (the user, 2026-12-04: "the 3 dot menu in the top right in chat view is kind of a mess"): the Chat view's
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

    @Test fun itemsComeInFourGroupsMostUsedFirst() {
        val items = chatMenuItems(full)
        assertEquals(listOf("Terminal view", "Search chats", "History", "Files", "Changes", "Second opinion (say done when)", "Ask two agents",
            "Change model…", "Sessions…", "Thinking…", "Permissions: auto…",
            "Export as Markdown", "Warning details", "Usage", "Summary"), items.map { it.label })
        assertEquals(listOf(1, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 4), items.map { it.group })
        removed.forEach { r -> assertFalse(r, items.any { it.label.startsWith(r.removeSuffix("…")) }) }
        assertEquals("mode:Permissions", items.first { it.label.startsWith("Permissions") }.key)
    }

    @Test fun secondOpinionSaysWhatItDoes() {
        assertEquals("Another agent checks this work", chatMenuItems(full).single { it.key == ChatMenuKeys.CHALLENGE }.note)
    }

    // 2.2.17 (the user: "model picker isn't in the three dot menu"): it is there with a model in the header too.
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

    @Test fun terminalAndEmptyChatStillOfferSharedTools() {
        val items = chatMenuItems(full.copy(fullTerminal = true, canFind = false, hasPane = false, hasAgent = false))
        assertTrue(items.map { it.key }.containsAll(listOf(ChatMenuKeys.FIND, ChatMenuKeys.ASK_TWO, ChatMenuKeys.SUMMARY)))
        assertFalse(items.any { it.key == ChatMenuKeys.CHANGES })
    }

    /** 2.3.6 (Bill: "Take out the orange notification dot by the three dot menu"): no dot, and no "Unread" line in the menu. */
    @Test fun theThreeDotMenuHasNoDotAndNoUnreadLine() {
        rule.setContent {
            com.billmongan.herdrdroid.ui.ChatMoreButton {}
            ChatOverflowMenu(true, chatMenuItems(full), onDismiss = {}) {}
        }
        rule.onNodeWithContentDescription("More").assertExists()
        rule.onNodeWithContentDescription("More, unread summary").assertDoesNotExist()
        rule.onAllNodesWithText("Unread").fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test fun toolsReturnToTheScreenThatOpenedThem() {
        val v = claudeVm()
        rule.runOnIdle {
            for (back in listOf(Screen.Home, Screen.Tabs, Screen.Agent("p1"))) {
                for ((key, page) in listOf(ChatMenuKeys.FIND to Screen.SearchAll, ChatMenuKeys.ASK_TWO to Screen.AskTwo)) {
                    v.screen = back
                    v.openChatTool(key)
                    assertEquals(page, v.screen)
                    assertEquals(back, v.chatToolBack)
                }
                v.screen = back
                v.openChatTool(ChatMenuKeys.SUMMARY)
                assertEquals(Screen.Away(back), v.screen)
            }
        }
    }

    @Test fun liveChatKeepsOnlyWhatAppliesToIt() {
        val items = chatMenuItems(full.copy(live = true))
        assertEquals(listOf(ChatMenuKeys.FIND, ChatMenuKeys.HISTORY, ChatMenuKeys.FILES, ChatMenuKeys.CHANGES, ChatMenuKeys.ASK_TWO,
            ChatMenuKeys.EXPORT_MARKDOWN, ChatMenuKeys.WARNINGS, ChatMenuKeys.USAGE, ChatMenuKeys.SUMMARY), items.map { it.key })
    }

    @Test fun temporaryCloseAppearsOnlyForARegisteredTemporaryPane() {
        // S2 (PLAN 3.2): the top-right menu offers the guarded close only for a verified
        // registered temporary pane, in group 3, and never as the generic close.
        val pane = Pane("p1", "w2:t101", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp1", terminalId = "t1")
        val offer = TmpCloseOffer("srv", "p1", "w2:t101", "pi-tmp1", com.billmongan.herdrdroid.herdr.Occupant.of(pane))
        val items = chatMenuItems(full.copy(registeredTmp = offer))
        assertEquals("Close temporary pane…", items[items.lastIndex - 1].label)
        assertEquals(ChatMenuKeys.TMP_CLOSE, items[items.lastIndex - 1].key)
        assertEquals(3, items[items.lastIndex - 1].group)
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
        assertEquals(3, rule.onAllNodesWithTag("chat-menu-divider").fetchSemanticsNodes().size)
        rule.onNodeWithText("Sessions…").performClick()
        rule.runOnIdle { assertEquals(listOf(ChatMenuKeys.SESSIONS), picked.map { it.key }) }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun claudeVm(connected: Boolean = true): AppViewModel = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            if (connected) field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, TerminalSendUi2215Test.Idle(app)))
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
        // 2.2.18 (the user): Ctrl+Enter moves or interrupts running work, so it is no longer offered here.
        rule.onNodeWithText("Send now (Ctrl+Enter)").assertDoesNotExist()
    }

    // 2.2.18: a greyed Claude message's Send immediately says it sends into the running turn, not that it backgrounds.
    @Test fun claudeGreyedMessageSubtitleSaysItSendsIntoTheTurn() {
        rule.setContent {
            com.billmongan.herdrdroid.ui.UserBubble("pick this up", 1f, sending = true, onQuote = {}, onSendNow = {},
                sendNowNote = com.billmongan.herdrdroid.herdr.sendImmediatelyNote("claude"))
        }
        rule.onNodeWithText("pick this up").performTouchInput { longClick() }
        rule.onNodeWithText("Send immediately").assertIsDisplayed()
        rule.onNodeWithText("Sends queued messages into Claude's running turn (its send-now key, after you confirm)").assertIsDisplayed()
        rule.onNodeWithText("Moves running commands to the background until it goes").assertDoesNotExist()
    }

    // 2.2.18 (the user: "Yes, send it now"): queued messages behind a running task get Send now beside Background.
    @Test fun readyWithAQueueOffersBackgroundAndSendNow() {
        val v = claudeVm(connected = false)
        val screen = res("/screens/claude/captured-2.1.334-queued/queued-behind-foreground-task.ansi")
        rule.runOnUiThread {
            state(v, "workScreens", mapOf("p1" to screen))
            state(v, "work", mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)))
        }
        rule.runOnIdle { assertTrue(v.claudeKeyOffer("p1") is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready) }
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        rule.onNodeWithText("Background it (Ctrl+B)").assertIsDisplayed()
        rule.onNodeWithText("Send now (interrupt)").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun readyBackgroundButtonSaysMovingToTheBackgroundWhileBusy() {
        val v = claudeVm(connected = false)
        val screen = res("/screens/claude/captured-2.1.332-background/foreground-tick-a.txt")
        rule.runOnUiThread {
            state(v, "workScreens", mapOf("p1" to screen))
            state(v, "work", mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)))
            state(v, "backgroundingPanes", setOf("p1"))
        }
        rule.runOnIdle { assertTrue(v.claudeKeyOffer("p1") is com.billmongan.herdrdroid.herdr.ClaudeOffer.Ready) }
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        rule.onNodeWithText("Moving to the background…").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithText("Sending…").assertDoesNotExist()
    }

    private fun queuedOnlyButtonLabel(busy: Boolean, expected: String, absent: String) {
        // The button is enabled exactly when the pane is not busy (WorkScreen: enabled = !busy).
        val v = claudeVm(connected = false)
        val screen = res("/screens/claude/sim/sendnow-queued.ansi")
        rule.runOnUiThread {
            state(v, "workScreens", mapOf("p1" to screen))
            state(v, "work", mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), agentOwnedOnly = true)))
            state(v, "backgroundingPanes", if (busy) setOf("p1") else emptySet<String>())
        }
        // The offer and the rendered button come from the same state, read in one pass.
        val offer = rule.runOnIdle { v.claudeKeyOffer("p1") }
        assertTrue("expected QueuedOnly offer (busy=$busy), got $offer", offer is com.billmongan.herdrdroid.herdr.ClaudeOffer.QueuedOnly)
        rule.setContent { WorkScreen(v, Screen.Work("p1")) }
        val button = rule.onNodeWithText(expected).assertIsDisplayed()
        if (busy) button.assertIsNotEnabled() else button.assertIsEnabled()
        rule.onNodeWithText(absent).assertDoesNotExist()
        rule.onNodeWithText("Send now (Ctrl+Enter)").assertDoesNotExist()
    }

    @Test fun queuedOnlyKeepsItsSendNowInterruptButton() =
        queuedOnlyButtonLabel(busy = false, expected = "Send now (interrupt)", absent = "Sending…")

    @Test fun queuedOnlyShowsSendingWhileBusy() =
        queuedOnlyButtonLabel(busy = true, expected = "Sending…", absent = "Send now (interrupt)")

    @Test fun closeSessionIsOnTheSessionsLongPressMenuInTheDrawerWithItsConfirmation() {
        val v = claudeVm(connected = false)
        rule.setContent { SessionDrawer(v) }
        val name = rule.runOnIdle { com.billmongan.herdrdroid.ui.sessionName(v.pane("p1")!!) }
        rule.onNodeWithText(name).performTouchInput { longClick() }
        rule.onNodeWithText("Close session…").assertIsDisplayed().performClick()
        rule.onNodeWithText("Close session").assertIsDisplayed()
    }
}
