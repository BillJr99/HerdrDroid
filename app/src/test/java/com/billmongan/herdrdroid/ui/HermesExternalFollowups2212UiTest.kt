package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.hermes.Ask
import com.billmongan.herdrdroid.hermes.HermesChat
import com.billmongan.herdrdroid.hermes.HermesPhase
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1200dp")
class HermesExternalFollowups2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun rotationOrRecreationKeepsExternalConversationSelected() {
        val (vm, chat) = seedChat()
        val ext = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
        val shown = mutableStateOf(true)
        try {
            rule.runOnUiThread {
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<HermesSession?>(chat, "external").value = ext
                field(chat, "storedId").set(chat, ext.id)
                state<String>(chat, "title").value = ext.title
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "External message"))
            }
            rule.setContent {
                if (shown.value) HermesLiveChat(vm, onReturnToPane = {})
            }
            rule.onNodeWithText("External message").assertIsDisplayed()
            rule.runOnUiThread { shown.value = false }
            rule.waitForIdle()
            rule.runOnUiThread { shown.value = true }
            rule.waitForIdle()
            rule.runOnUiThread {
                assertNotNull(state<HermesSession?>(chat, "external").value)
                assertNotNull(chat.readOnlyReason)
                assertEquals(HermesPhase.CHAT, chat.phase)
                chat.returnToPane()
                assertNull(state<HermesSession?>(chat, "external").value)
                assertNull(chat.readOnlyReason)
                assertEquals(HermesPhase.PICKER, chat.phase)
            }
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun readOnlyConversationHidesApprovalAndClarifyFooterCardsAndMarksStaleItems() {
        val (vm, chat) = seedChat()
        val ext = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
        try {
            rule.runOnUiThread {
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<HermesSession?>(chat, "external").value = ext
                field(chat, "storedId").set(chat, ext.id)
                state<String>(chat, "title").value = ext.title
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "Read-only reply"))
                state<Boolean>(chat, "externalStale").value = true
                state<List<Ask>>(chat, "asks").value = listOf(
                    Ask.Approval("a1", "printf test", "desc", listOf("once", "deny")),
                    Ask.Clarify("c1", listOf(Ask.Question("q1", "Clarify prompt?", listOf("A")))),
                )
            }
            rule.setContent { HermesLiveChat(vm, onReturnToPane = {}) }
            rule.onNodeWithText("Read-only reply").assertIsDisplayed()
            rule.onNodeWithText("Showing last seen messages (not live).").assertIsDisplayed()
            rule.onNodeWithText("HERMES WANTS TO RUN").assertDoesNotExist()
            rule.onNodeWithText("HERMES IS ASKING").assertDoesNotExist()
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun liveExternalViewHidesCliPaneCommandsAndRestoresThemOnThisPane() {
        val (vm, chat) = seedChat()
        val ext = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
        val pane = Pane("w1:p1", "w1:t1", "w1", "hermes", Status.IDLE, "hermes", "/fixture")
        try {
            rule.runOnUiThread {
                state<List<Pane>>(vm, "panes").value = listOf(pane)
                vm.openPane(pane.id)
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<HermesSession?>(chat, "external").value = ext
                field(chat, "storedId").set(chat, ext.id)
                state<String>(chat, "title").value = ext.title
                state<List<HermesSession>>(chat, "sessions").value = listOf(ext)
            }
            rule.setContent { AgentScreen(vm, pane.id, readScreen = {}) }
            rule.onNodeWithText("Hermes · this pane  ▾").performClick()
            rule.onNodeWithText("Live chat (streaming, approvals as buttons)", substring = true).performClick()
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Change model…").assertDoesNotExist()
            rule.onNodeWithText("Terminal view").assertDoesNotExist()
            rule.onNodeWithText("Background task (Ctrl+B)").assertDoesNotExist()
            rule.onNodeWithText("Close session…").assertDoesNotExist()

            rule.onNodeWithText("Usage history, all agents").performClick()
            rule.runOnUiThread { vm.openPane(pane.id) }
            rule.waitForIdle()
            rule.onNodeWithText("Telegram conversation  ▾").performClick()
            rule.onNodeWithText("This pane (the Hermes CLI)", substring = true).performClick()
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Change model…").assertIsDisplayed()
            // 2.2.15: the pane's CLI commands are back (Terminal view); Close session moved to the drawer's
            // long-press menu (ChatMenu2215UiTest), so it is in neither menu here.
            rule.onNodeWithText("Terminal view").assertIsDisplayed()
            rule.onNodeWithText("Close session…").assertDoesNotExist()
        } finally {
            vm.clearForTest()
        }
    }

    private fun seedChat(): Pair<AppViewModel, HermesChat> {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val ssh = HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })
        val chat = HermesChat(ssh, vm.viewModelScope)
        rule.runOnUiThread {
            state<Boolean>(vm, "foreground").value = false
            vm.holdReconnectForTest()
            @Suppress("UNUSED_VARIABLE")
            val h = Herdr(ssh, "/fixture/herdr")
            field(vm, "hermes").set(vm, chat)
        }
        return vm to chat
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun <T> state(owner: Any, property: String): MutableState<T> =
        field(owner, "$property\$delegate").get(owner) as MutableState<T>
}
