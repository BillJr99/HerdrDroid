package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18 (Bill, 2026-12-15, card hd2218-question-type-other):
 * tapping "Type something else" (or omp Ask's "Other: type your own") on a question card in Chat
 * must open a visible text field, and tapping Send must type the answer into the agent.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class QuestionTypeOther2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private class FakeQuestionComputer(
        val agent: String,
        initialScreen: String,
        private val onMove: String? = null,
        private val onText: String? = null,
    ) : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = mutableListOf<String>()
        @Volatile var currentScreen: String = initialScreen
        private val paneJson =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab-p1","agent":"$agent","agent_status":"blocked","cwd":"/fixture","terminal_id":"t-p1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = ExecResult(
            0,
            """{"result":{"panes":[$paneJson]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
            """.trimMargin(),
            "",
        )

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.contains("send-keys")) {
                writes += command
                if (onMove != null && (command.contains("'down'") || command.contains("'up'"))) {
                    currentScreen = onMove
                }
                return ExecResult(0, "", "")
            }
            if (command.contains("send-text")) {
                writes += command
                if (onText != null) currentScreen = onText
                return ExecResult(0, "", "")
            }
            if (command.endsWith("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":$paneJson}}""", "")
            if (command.contains("'pane' 'read'")) return ExecResult(0, currentScreen, "")
            return ExecResult(0, "", "")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            val payload = input.toString(Charsets.UTF_8)
            writes += "$command << $payload"
            if (onText != null) currentScreen = onText
            return ExecResult(0, "", "")
        }
    }

    private fun setUp(pc: FakeQuestionComputer): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "type-other-fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        rule.runOnUiThread {
            field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, pc))
            state<Server?>("current").value = server
            state<Link>("link").value = Link.CONNECTED
            state<List<Pane>>("panes").value = listOf(
                Pane("p1", "tab-p1", "w1", pc.agent, Status.NEEDS_YOU, "", "/fixture", tabLabel = pc.agent, terminalId = "t-p1"),
            )
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.openPane("p1")
            state<String>("paneTextPane").value = "p1"
            state<String?>("paneReadProblem").value = null
            state<String>("paneText").value = pc.currentScreen
            state<AppViewModel.CardTarget?>("paneTextTarget").value = vm.cardTarget("p1")
        }
        return vm
    }

    private fun waitFor(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(100)
            if (rule.runOnIdle { done() }) return
            Thread.sleep(15)
        }
        fail("timed out waiting for expected writes")
    }

    private fun fixture(path: String): String =
        checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()

    @Test fun claudeMultiSelectTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val onOther = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-typed-134.ansi")
        val pc = FakeQuestionComputer("claude", before, onMove = onOther)
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Type something else", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Custom tab two")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            waitFor { pc.writes.size >= 2 && !vm.answerInFlight("p1") }
            assertTrue("expected down move before text, got ${pc.writes}", pc.writes[0].contains("'down'"))
            assertTrue("expected typed answer sent, got ${pc.writes}", pc.writes.drop(1).any { it.contains("Custom tab two") })
            assertTrue("expected enter sent with answer, got ${pc.writes}", pc.writes.drop(1).any { it.contains("'--enter'") || it.contains("'enter'") })
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun claudeSingleQuestionTypeSomethingElseOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2217/claude/multi-q1.txt")
        val onOther = fixture("captures/hd2217/claude/multi-q1-on-type-row.txt")
        val pc = FakeQuestionComputer("claude", before, onMove = onOther)
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Type something else", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("Purple")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            waitFor { pc.writes.size >= 2 && !vm.answerInFlight("p1") }
            assertTrue("expected down down move, got ${pc.writes}", pc.writes[0].contains("'down' 'down'"))
            assertTrue("expected Purple sent, got ${pc.writes}", pc.writes.drop(1).any { it.contains("Purple") })
            assertTrue("expected enter sent with answer, got ${pc.writes}", pc.writes.drop(1).any { it.contains("'--enter'") || it.contains("'enter'") })
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun ompAskOtherOpensFieldAndSendsKeys() {
        val before = fixture("captures/hd2215/omp/30-narrow-question.txt")
        val onOther = before.replace("│ ❯ ◉ Red ", "│   ◉ Red ").replace("│   ○ Other: type your own", "│ ❯ ○ Other: type your own")
        val afterText = fixture("captures/hd2215/omp/31-direct-text-no-space.txt")
        val pc = FakeQuestionComputer("omp", before, onMove = onOther, onText = afterText)
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithTag("chat-typed-answer-input").assertDoesNotExist()
            rule.onNodeWithText("Other: type your own", substring = true).performScrollTo().performClick()
            rule.onNodeWithTag("chat-typed-answer-input").assertIsDisplayed()
            rule.onNodeWithTag("chat-typed-answer-input").performTextInput("tiger")
            rule.onNodeWithTag("chat-typed-answer-send").performClick()
            waitFor { pc.writes.size >= 3 && !vm.answerInFlight("p1") }
            assertTrue("expected down move to Other, got ${pc.writes}", pc.writes[0].contains("'down' 'down' 'down'"))
            assertTrue("expected tiger pasted, got ${pc.writes}", pc.writes[1].contains("tiger"))
            assertTrue("expected enter after readback, got ${pc.writes}", pc.writes[2].contains("'enter'"))
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
