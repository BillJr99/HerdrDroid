package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.hermes.HermesChat
import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesPhase
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertTrue
import org.robolectric.annotation.Config

/**
 * hd2218-chat-send-silent, UI half. In a CHAT phase whose conversation has no reply target (the
 * socket is not attached to this conversation), Send used to be disabled with no explanation:
 * the user saw nothing happen and had to fall back to the terminal. Tapping Send must either send or
 * leave a visible cause with a way forward, and must never drop the draft.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1200dp")
class HermesChatSendSilent2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val draft = "why did nothing happen"

    @Test fun tappingSendWithoutAReplyTargetShowsTheCauseAndKeepsTheDraft() {
        assertSendNeverSilent()
    }

    @Test fun anExternalConversationRefusalShowsTheSameCauseBanner() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val gateway = FakeGateway()
        val chat = HermesChat(gateway, vm.viewModelScope, pollDelayMs = 60_000)
        try {
            rule.runOnUiThread {
                state<Boolean>(vm, "foreground").value = false
                vm.holdReconnectForTest()
                field(vm, "hermes").set(vm, chat)
                val ext = HermesSession("ext-1", "Telegram conversation", "", 100.0, "telegram", false, null)
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<HermesSession?>(chat, "external").value = ext
                state<String>(chat, "title").value = ext.title
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "External message"))
                state<Any?>(chat, "externalAttachment").value =
                    externalAttachment(ext.id, "sub-1", checkNotNull(gateway.connectionIdentity))
            }
            rule.setContent { HermesLiveChat(vm, onReturnToPane = {}) }

            rule.onNodeWithText("Reply on Telegram").assertIsDisplayed()
            rule.onNodeWithText("Reply on Telegram").performTextInput("/help")
            rule.onNodeWithContentDescription("Send").performClick()
            rule.waitForIdle()

            // The banner must say why, not just offer a retry. The cause can be echoed by the
            // read-only note above the composer, so count what is on screen rather than one node.
            assertTrue(
                rule.onAllNodesWithText(
                    "Enter a message here. Send Hermes slash commands from the original conversation.",
                ).fetchSemanticsNodes().isNotEmpty(),
            )
            rule.onNodeWithText("Try again").assertIsDisplayed()
        } finally {
            vm.clearForTest()
            rule.waitForIdle()
        }
    }

    @Test fun editingTheDraftClearsAShownRefusal() {
        val (vm, chat) = seedChat()
        try {
            rule.runOnUiThread {
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<String>(chat, "title").value = "Hermes"
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "Last message"))
            }
            rule.setContent { HermesLiveChat(vm, onReturnToPane = {}) }

            rule.onNodeWithText("Message Hermes").performTextInput(draft)
            rule.onNodeWithContentDescription("Send").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Try again").assertIsDisplayed()

            rule.onNodeWithText(draft).performTextInput(" again")
            rule.waitForIdle()
            rule.onNodeWithText("Try again").assertDoesNotExist()
        } finally {
            vm.clearForTest()
            rule.waitForIdle()
        }
    }

    @Test fun aSuccessfulTryAgainClearsTheDraft() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val gateway = FakeGateway()
        val chat = HermesChat(gateway, vm.viewModelScope, pollDelayMs = 60_000)
        try {
            rule.runOnUiThread {
                state<Boolean>(vm, "foreground").value = false
                vm.holdReconnectForTest()
                field(vm, "hermes").set(vm, chat)
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<String>(chat, "title").value = "Hermes"
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "Last message"))
            }
            rule.setContent { HermesLiveChat(vm, onReturnToPane = {}) }
            rule.onNodeWithText("Message Hermes").performTextInput(draft)
            rule.onNodeWithContentDescription("Send").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Try again").assertIsDisplayed()

            rule.runOnUiThread {
                field(chat, "sessionId").set(chat, "fixture-session")
                field(chat, "cliConnection").set(chat, gateway.connectionIdentity)
            }
            rule.onNodeWithText("Try again").performClick()
            rule.waitForIdle()

            // The sent text now sits in the transcript, so check the composer: an empty one shows its placeholder.
            rule.onNodeWithText("Message Hermes").assertIsDisplayed()
        } finally {
            vm.clearForTest()
            rule.waitForIdle()
        }
    }

    @Test fun quotingClearsAShownRefusal() {
        val (vm, chat) = seedChat()
        try {
            rule.runOnUiThread {
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<String>(chat, "title").value = "Hermes"
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "Last message"))
            }
            rule.setContent { HermesLiveChat(vm, onReturnToPane = {}) }
            rule.onNodeWithText("Message Hermes").performTextInput(draft)
            rule.onNodeWithContentDescription("Send").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Try again").assertIsDisplayed()

            rule.onNodeWithText("Last message").performTouchInput { longClick() }
            rule.onNodeWithText("Quote in reply").performScrollTo().performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Try again").assertDoesNotExist()
        } finally {
            vm.clearForTest()
            rule.waitForIdle()
        }
    }

    private fun assertSendNeverSilent() {
        val (vm, chat) = seedChat()
        try {
            rule.runOnUiThread {
                state<HermesPhase>(chat, "phase").value = HermesPhase.CHAT
                state<String>(chat, "title").value = "Hermes"
                state<List<Item>>(chat, "items").value = listOf(TextItem("h1", "Last message"))
            }
            var returnedToPane = false
            rule.setContent { HermesLiveChat(vm, onReturnToPane = { returnedToPane = true }) }

            rule.onNodeWithText("Message Hermes").performTextInput(draft)
            rule.onNodeWithContentDescription("Send").performClick()
            rule.waitForIdle()

            rule.onNodeWithText("Try again").assertIsDisplayed()
            rule.onNodeWithText("Open terminal").assertIsDisplayed()
            rule.onNodeWithText(draft).assertIsDisplayed()
            rule.onNodeWithText("Open terminal").performClick()
            rule.waitForIdle()
            check(returnedToPane) { "Open terminal must return to the pane" }
        } finally {
            vm.clearForTest()
            rule.waitForIdle()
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

    /** The private [HermesChat.ExternalAttachment] that makes an external target reply-able. */
    private fun externalAttachment(sessionId: String, subscriptionId: String, connection: Any): Any {
        val type = Class.forName("com.billmongan.herdrdroid.hermes.HermesChat\$ExternalAttachment")
        val ctor = type.declaredConstructors.first { it.parameterCount == 4 }
        ctor.isAccessible = true
        return ctor.newInstance(sessionId, subscriptionId, connection, Any())
    }

    private class FakeGateway : HermesGatewayPort {
        override var open = false
        override var connectionIdentity: Any? = Any()
        override val frames = MutableSharedFlow<JSONObject>()

        override suspend fun connect() {
            open = true
        }

        override fun close() {
            open = false
        }

        override fun respond(id: Any, result: JSONObject) = Unit

        override fun decline(id: Any, method: String) = Unit

        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long) = JSONObject()
    }
}
