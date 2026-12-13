package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.15: Compose UI tests verifying neon pink chat-draft badges and accessible status descriptions
 * across [ServersScreen], [PaneCard] (Tabs), and [SessionDrawer], including clearing and precedence.
 */
@RunWith(AndroidJUnit4::class)
class ChatDraftColor2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun server(id: String, name: String) =
        Server(id = id, name = name, host = "127.0.0.1", port = 22, user = "fixture", herdrPath = "herdr")

    private fun pane(id: String, agent: String, status: Status, session: String = "s-$id") =
        Pane(id, "w1:t$id", "w1", agent, status, agent, "/fixture/$agent", tabLabel = agent, sessionId = session, terminalId = "t$id")

    private class Quiet : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    @Test fun serversScreenShowsDraftBadgeAndAccessibleStatusAndClearsWhenSentOrCleared() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val s1 = server("s1", "Alpha")
        val s2 = server("s2", "Beta")
        try {
            val ssh = HerdrSsh(s1.host, s1.port, s1.user, Credentials(null, null), null, { null })
            vm.javaClass.getDeclaredField("herdr").apply { isAccessible = true }.set(
                vm, Herdr(ssh, s1.herdrPath, Backend.TUI, null, Quiet()),
            )
            state(vm, "servers", listOf(s1, s2))
            state(vm, "current", s1)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane("p1", "claude", Status.IDLE)))

            rule.setContent { ServersScreen(vm) }
            rule.onNodeWithTag("server-draft-badge-s1", useUnmergedTree = true).assertDoesNotExist()
            rule.onNodeWithTag("server-status-s1", useUnmergedTree = true).assertContentDescriptionEquals("Alpha: up")

            // Add a composer draft on s1/p1 -> draft badge + accessible description appear on Alpha only.
            rule.runOnIdle { vm.setComposerDraft("p1", "unsent reply") }
            rule.onNodeWithTag("server-draft-badge-s1", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithTag("server-status-s1", useUnmergedTree = true).assertContentDescriptionEquals("Alpha: unsent chat draft")
            rule.onNodeWithTag("server-draft-badge-s2", useUnmergedTree = true).assertDoesNotExist()

            // When Alpha has a Needs-you agent, primary status reports needs you while keeping the draft cue.
            rule.runOnIdle { state(vm, "panes", listOf(pane("p1", "claude", Status.NEEDS_YOU))) }
            rule.onNodeWithTag("server-status-s1", useUnmergedTree = true).assertContentDescriptionEquals("Alpha: needs you, unsent chat draft")
            rule.onNodeWithTag("server-draft-badge-s1", useUnmergedTree = true).assertIsDisplayed()

            // Clearing the draft removes the draft badge and restores "Alpha: needs you".
            rule.runOnIdle { vm.clearComposerDraft("p1") }
            rule.onNodeWithTag("server-draft-badge-s1", useUnmergedTree = true).assertDoesNotExist()
            rule.onNodeWithTag("server-status-s1", useUnmergedTree = true).assertContentDescriptionEquals("Alpha: needs you")

            // A draft left on a pane that disappeared (closed pane) never keeps the server neon pink.
            rule.runOnIdle {
                vm.setComposerDraft("p1", "unsent before close")
                state(vm, "panes", emptyList<Pane>())
            }
            rule.onNodeWithTag("server-draft-badge-s1", useUnmergedTree = true).assertDoesNotExist()
            rule.onNodeWithTag("server-status-s1", useUnmergedTree = true).assertContentDescriptionEquals("Alpha: up")
        } finally {
            rule.runOnUiThread {
                state(vm, "current", s1)
                vm.clearComposerDraft("p1")
                vm.clearForTest()
            }
        }
    }

    @Test fun paneCardShowsPinkBeforeWorkingAndIdleAndKeepsTheOrangeQuestion() {
        val pWorking = pane("p0", "hermes", Status.WORKING)
        val pIdle = pane("p1", "claude", Status.IDLE)
        val pNeeds = pane("p2", "codex", Status.NEEDS_YOU)
        rule.setContent {
            HerdrTheme(dark = false) {
                androidx.compose.foundation.layout.Column {
                    PaneCard(pWorking, "", null, null, checking = false, chatDraft = true) {}
                    PaneCard(pIdle, "", null, null, checking = false, chatDraft = true) {}
                    PaneCard(pNeeds, "", null, null, checking = false, chatDraft = true) {}
                }
            }
        }
        rule.onAllNodesWithText("Draft").assertCountEquals(3)
        rule.onNodeWithText("Working").assertDoesNotExist()
        rule.onNodeWithText("Idle").assertDoesNotExist()
        rule.onNodeWithText("Needs you").assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-badge-p0", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-badge-p1", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("pane-draft-badge-p2", useUnmergedTree = true).assertIsDisplayed()
    }

    /** 2.2.17 L2: PaneCard renders the stale badge tag only when Pane.stale is true. */
    @Test fun paneCardRendersStaleBadgeTagWhenStale() {
        val pStale = pane("p0", "claude", Status.WORKING).copy(stale = true)
        val pFresh = pane("p1", "claude", Status.WORKING).copy(stale = false)
        rule.setContent {
            HerdrTheme(dark = false) {
                androidx.compose.foundation.layout.Column {
                    PaneCard(pStale, "", null, null, checking = false, chatDraft = false) {}
                    PaneCard(pFresh, "", null, null, checking = false, chatDraft = false) {}
                }
            }
        }
        rule.onNodeWithTag("pane-stale-p0", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("pane-stale-p1", useUnmergedTree = true).assertDoesNotExist()
    }

    /** 2.2.17 L1: SessionDrawer and AgentScreen render stale badge tags when stalePanes marks the pane. */
    @Test fun sessionDrawerAndAgentScreenRenderStaleBadgeTags() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val s1 = server("s1", "Alpha")
        val p0 = pane("p0", "claude", Status.WORKING)
        val p1 = pane("p1", "codex", Status.WORKING)
        try {
            val ssh = HerdrSsh(s1.host, s1.port, s1.user, Credentials(null, null), null, { null })
            vm.javaClass.getDeclaredField("herdr").apply { isAccessible = true }.set(
                vm, Herdr(ssh, s1.herdrPath, Backend.TUI, null, Quiet()),
            )
            state(vm, "servers", listOf(s1))
            state(vm, "current", s1)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(p0, p1))
            state(vm, "stalePanes", setOf("s1|p0"))

            val showAgent = androidx.compose.runtime.mutableStateOf(false)
            rule.setContent {
                HerdrTheme(dark = false) {
                    if (!showAgent.value) SessionDrawer(vm) else AgentScreen(vm, "p0", readScreen = {})
                }
            }
            rule.onNodeWithTag("drawer-pane-stale-s1-p0", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithText("stale", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithTag("drawer-pane-stale-s1-p1", useUnmergedTree = true).assertDoesNotExist()

            rule.runOnIdle { showAgent.value = true }
            rule.onNodeWithTag("pane-title-stale", useUnmergedTree = true).assertIsDisplayed()
            rule.runOnIdle { state(vm, "stalePanes", emptySet<String>()) }
            rule.onNodeWithTag("pane-title-stale", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun sessionDrawerShowsChatAnswerDraftOnBothPaneAndServerAndClears() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val s1 = server("s1", "Alpha")
        val s2 = server("s2", "Beta")
        val p1 = pane("p1", "codex", Status.DONE)
        val p2 = pane("p2", "claude", Status.IDLE)
        try {
            state(vm, "servers", listOf(s1, s2))
            state(vm, "current", s1)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(p2))
            state(vm, "serverPanes", mapOf(s2.id to listOf(p1)))

            val draft = AppViewModel.ChatAnswerDraft(null, Prompt("Continue?", emptyList()), null, "Yes please")
            vm.setChatAnswerDraft(s2.id, p1.id, draft)

            rule.setContent { SessionDrawer(vm) }
            rule.onNodeWithTag("drawer-pane-draft-s2-p1", useUnmergedTree = true).assertIsDisplayed()
            val drawerList = rule.onNodeWithTag("session-drawer-list")
            drawerList.performScrollToKey("s:${s2.id}")
            rule.onNodeWithTag("drawer-server-draft-s2", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithTag("drawer-server-status-s2", useUnmergedTree = true).assertContentDescriptionEquals("Beta: unsent chat draft")
            rule.onNodeWithTag("drawer-server-draft-s1", useUnmergedTree = true).assertDoesNotExist()

            rule.runOnIdle { vm.setChatAnswerDraft(s2.id, p1.id, null) }
            rule.onNodeWithTag("drawer-server-draft-s2", useUnmergedTree = true).assertDoesNotExist()
            drawerList.performScrollToIndex(0)
            rule.onNodeWithTag("drawer-pane-draft-s2-p1", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            rule.runOnUiThread {
                vm.setChatAnswerDraft(s2.id, p1.id, null)
                vm.clearForTest()
            }
        }
    }
}
