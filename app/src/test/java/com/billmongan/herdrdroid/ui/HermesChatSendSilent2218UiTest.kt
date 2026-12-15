package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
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
import com.billmongan.herdrdroid.hermes.HermesPhase
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * hd2218-chat-send-silent, UI half. In a CHAT phase whose conversation has no reply target (the
 * socket is not attached to this conversation), Send used to be disabled with no explanation:
 * Bill saw nothing happen and had to fall back to the terminal. Tapping Send must either send or
 * leave a visible cause with a way forward, and must never drop the draft.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1200dp")
class HermesChatSendSilent2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val draft = "why did nothing happen"

    @Test fun tappingSendWithoutAReplyTargetShowsTheCauseAndKeepsTheDraft() {
        assertSendNeverSilent(useIme = false)
    }

    @Test fun theKeyboardSendActionWithoutAReplyTargetShowsTheCauseAndKeepsTheDraft() {
        assertSendNeverSilent(useIme = true)
    }

    private fun assertSendNeverSilent(useIme: Boolean) {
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
            if (useIme) {
                rule.onNodeWithText(draft).performImeAction()
            } else {
                rule.onNodeWithContentDescription("Send").performClick()
            }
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
}
