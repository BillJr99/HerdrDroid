package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.hermes.HermesGatewayPort
import com.billmongan.herdrdroid.hermes.HermesSession
import com.billmongan.herdrdroid.questions.GatewayPrompt
import com.billmongan.herdrdroid.questions.GatewayPromptKey
import com.billmongan.herdrdroid.questions.HermesPromptCard
import com.billmongan.herdrdroid.questions.HermesQuestionWatch
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HermesPromptLifecycle2212Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @Test fun webSocketBackgroundStopsObserverAndForgetsCards() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val observer = Recorder()
        try {
            state(vm, "current", fixtureServer("wss://fixture.invalid"))
            state(vm, "hermesPromptCards", listOf(card()))
            field(vm, "hermesQuestionWatch").set(vm, HermesQuestionWatch(observer))
            vm.onBackground()
            assertFalse(observer.open)
            assertEquals(1, observer.closed)
            assertTrue(vm.hermesPromptCards.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun anAnsweredChatPromptIsInTheHistory() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AppViewModel(app)
        try {
            state(vm, "current", fixtureServer(null))
            val chat = com.billmongan.herdrdroid.hermes.HermesChat(Recorder(), vm.viewModelScope)
            val prompt = com.billmongan.herdrdroid.hermes.HermesNativePrompt(
                com.billmongan.herdrdroid.hermes.HermesNativePromptTarget("session", "prompt", 1L, 1, Any(), Any()),
                com.billmongan.herdrdroid.hermes.HermesNativePromptKind.APPROVAL, "Run the pump?", null, null, listOf("once", "deny"), false)
            AppViewModel::class.java.getDeclaredMethod("recordHermesPromptAnswer", com.billmongan.herdrdroid.hermes.HermesChat::class.java,
                com.billmongan.herdrdroid.hermes.HermesNativePrompt::class.java, String::class.java).apply { isAccessible = true }.invoke(vm, chat, prompt, "once")
            val kept = answerHistory(app).single()
            assertEquals("Run the pump?" to "once", kept.question to kept.answer)
            assertEquals("arrived", kept.arrival.words)
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun directConnectionKeepsObserverWhenBackgroundedButTeardownClosesIt() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val observer = Recorder()
        state(vm, "current", fixtureServer(null))
        state(vm, "watching", true)
        state(vm, "hermesPromptCards", listOf(card()))
        field(vm, "hermesQuestionWatch").set(vm, HermesQuestionWatch(observer))
        try {
            vm.onBackground()
            assertTrue(observer.open)
            assertEquals(listOf(card()), vm.hermesPromptCards)
        } finally {
            vm.clearForTest()
        }
        assertFalse(observer.open)
        assertEquals(1, observer.closed)
    }

    @Test fun disappearingObservationSourceNotifiesTheListThatItsSummaryIsGone() = runBlocking {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val summary = card()
        val observer = Recorder()
        try {
            state(vm, "current", fixtureServer(null))
            state(vm, "hermesPromptCards", listOf(summary))
            field(vm, "hermesFeedPrompts").set(vm, listOf(GatewayPrompt(summary.key, summary.session, true)))
            field(vm, "hermesQuestionWatch").set(vm, HermesQuestionWatch(observer))
            vm.readHermesPrompts()
            assertFalse(observer.open)
            assertTrue(vm.hermesPromptCards.isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun returningAfterTenBackgroundFailuresAllowsAnImmediateRead() = kotlinx.coroutines.test.runTest {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            vm.onBackground()
            val failures = field(vm, "hermesFeedFailures")
            val retry = field(vm, "hermesFeedRetryAt")
            failures.setInt(vm, 10)
            retry.setLong(vm, System.currentTimeMillis() + 300_000L)
            vm.onForeground()
            assertEquals(0, failures.getInt(vm))
            assertTrue(retry.getLong(vm) <= System.currentTimeMillis() + 1_000L)
            assertTrue(testScheduler.currentTime < 1_000L)
        } finally {
            vm.clearForTest()
        }
    }

    private fun card() = HermesPromptCard(
        "fixture", GatewayPromptKey("example-conversation", "example-prompt", 1L),
        HermesSession("example-conversation", "Gateway conversation", "", 0.0, "telegram", true, null),
        true, 1L,
    )

    private fun fixtureServer(url: String?) =
        Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture",
            herdrPath = "herdr", wsUrl = url)

    private fun field(vm: AppViewModel, name: String) =
        vm.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        (field(vm, "$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    private class Recorder : HermesGatewayPort {
        override var open = true
        override val frames = MutableSharedFlow<JSONObject>()
        var closed = 0
        override suspend fun connect() = error("A lifecycle check must not connect")
        override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject =
            error("A lifecycle check must not call the gateway")
        override fun respond(id: Any, result: JSONObject) = error("A lifecycle check must not send")
        override fun decline(id: Any, method: String) = error("A lifecycle check must not send")
        override fun close() { open = false; closed++ }
    }
}
