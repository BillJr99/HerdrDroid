package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd235: one question is one count. The same Hermes messaging prompt reaches the app as a pane card and again in the
 * gateway snapshot; both feeds are on the phone at once, so the badge and Waiting on you must show it once.
 */
@RunWith(AndroidJUnit4::class)
class WaitingCountHd235Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture",
        herdrPath = "herdr")

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun state(vm: AppViewModel, name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    private fun card(sessionId: String, promptId: String) = HermesPromptCard("fixture",
        GatewayPromptKey(sessionId, promptId, 1L),
        HermesSession(sessionId, "Gateway conversation", "", 0.0, "telegram", true, null), false, 1L)

    private fun gateway(sessionId: String, promptId: String) =
        com.billmongan.herdrdroid.hermes.GatewayPrompt(sessionId, "telegram", promptId, "clarify", 1, digest = "fixture")

    @Test fun theSamePromptInBothSourcesCountsOnce() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", server)
            state(vm, "hermesPromptCards", listOf(card("example-conversation", "example-prompt")))
            state(vm, "hermesGatewayPrompts", listOf(gateway("example-conversation", "example-prompt")))
            assertEquals(1, vm.openQuestionCount())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun twoRealPromptsCountTwo() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "current", server)
            state(vm, "hermesPromptCards", listOf(card("example-conversation", "example-prompt")))
            state(vm, "hermesGatewayPrompts", listOf(gateway("other-conversation", "other-prompt")))
            assertEquals(2, vm.openQuestionCount())
        } finally {
            vm.clearForTest()
        }
    }
}
