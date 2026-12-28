package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.CommandTab
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneNews
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.QuestionsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.8: the chat view no longer draws the "View command tab" line; the Questions view still does. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ViewCommandTab238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "paint", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val computer = object : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(1, "", "fixture")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(1, "", "fixture")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, "", "")
    }
    private lateinit var vm: AppViewModel
    private var questions by mutableStateOf(false)

    @After fun close() { if (::vm.isInitialized) rule.runOnUiThread { vm.clearForTest() } }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun start() = rule.runOnUiThread {
        vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, computer))
        state("current", server)
        state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        val pane = Pane("p1", "tab", "w1", "codex", Status.IDLE, "", "/fixture", terminalId = "t-p1", scrollOffset = 0, sessionId = null)
        state("panes", listOf(pane))
        vm.paneReader.screens.take("paint", PaneNews.Screen(pane.id, "t-p1", "", "idle", "d", 0, 0, listOf("raw terminal row"), 1, null, false, agent = pane.agent!!), 1)
        vm.openPane("p1")
        vm.bangCards.output = CommandTab("paint", "w1:t2", "p1", Any())
    }

    private fun count(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    @Test fun chatHasNoViewCommandTabAndQuestionsStillDoes() {
        start()
        rule.setContent { if (questions) QuestionsScreen(vm) else AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        assertEquals("chat view", 0, count("View command tab"))
        rule.runOnUiThread { questions = true }
        rule.waitForIdle()
        assertEquals("questions view", 1, count("View command tab"))
    }
}
