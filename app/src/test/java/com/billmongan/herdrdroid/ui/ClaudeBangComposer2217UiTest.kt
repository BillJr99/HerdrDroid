package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.terminalLaneClear
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.2.17: a typed "! command" draft in AgentScreen's Chat composer shows "Execute", routes
 * through submitBangCommand (never ordinary sendComposerText), clears the draft on send, and
 * refuses with zero writes when a helper's view is open.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ClaudeBangComposer2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "bang-ui", name = "B", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() {
        vm?.let { v -> rule.runOnUiThread { v.clearForTest() } }
        vm = null
    }

    private class Seam(viewport: String) : Herdr.Commands {
        private val sim = com.billmongan.herdrdroid.herdr.BangSim(viewport)
        override val connection: Any = Any()
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        private val pane =
            """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}""", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.contains("'agent' 'prompt'") || command.contains("'pane' 'send-text'") ||
                command.contains("'pane' 'send-keys'") || command.contains("'pane' 'run'") -> {
                writes += command
                sim.write(command)
                ExecResult(0, "", "")
            }
            command.contains("'pane' 'get'") -> ExecResult(0, """{"result":{"pane":$pane}}""", "")
            command.contains("'pane' 'read'") -> ExecResult(0, sim.screen, "")
            else -> ExecResult(0, "", "")
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value
    }

    private fun openAgent(seam: Seam): AppViewModel = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            // 2.2.19: Execute's reads after "!" pause on the main looper, which Robolectric does not advance here.
            field(v, "herdr").set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam)
                .also { it.bangReadPauseMs = 0 })
            state(v, "current", server)
            state(v, "locked", false)
            state(v, "link", Link.CONNECTED)
            v.holdReconnectForTest()
            val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", scrollOffset = 0, sessionId = "s1", terminalId = "t1")
            state(v, "panes", listOf(pane))
            v.screen = Screen.Agent(pane.id)
            assertNotNull("cardTarget must be ready (locked=${v.locked}, link=${v.link}, screen=${v.screen})", v.cardTarget("p1"))
            vm = v
        }
    }

    @Test fun typedBangDraftShowsRunAsCommandLabelAndDispatches() {
        val label = composerBangSendLabel(
            fullTerminal = false,
            typingAnswer = false,
            questionCard = null,
            agent = "claude",
            message = "! ls",
        )
        assertEquals("Execute", label)
        assertNull(composerBangSendLabel(false, false, null, "claude", "hello"))
        assertNull(composerBangSendLabel(true, false, null, "claude", "! ls"))
        assertNull(composerBangSendLabel(false, true, null, "claude", "! ls"))
        assertNull(composerBangSendLabel(false, false, Prompt("q", emptyList()), "claude", "! ls"))
        assertNull(composerBangSendLabel(false, false, null, "hermes", "! ls"))

        var sent = 0
        rule.setContent {
            ChatComposer(
                value = "! ls",
                onValueChange = {},
                placeholder = "Message Claude",
                canSend = true,
                onSend = { sent++ },
                compact = true,
                sendLabel = label,
            )
        }
        rule.onNodeWithText("Execute").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, sent) }
    }

    @Test fun agentScreenRoutesTypedBangThroughSubmitBangCommandAndClearsDraft() {
        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        val seam = Seam(mainScreen)
        val v = openAgent(seam)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNode(hasSetTextAction()).performTextInput("! ls")
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("Execute").assertIsDisplayed().performClick()

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && (seam.writes.none { it.contains("'pane' 'run' 'p1' 'ls'") } || rule.runOnIdle { v.composerDraft("p1").isNotEmpty() })) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
        assertTrue("expected submitBangCommand pane run write, got ${seam.writes}", seam.writes.any { it.contains("'pane' 'run' 'p1' 'ls'") })
        assertTrue("must not fall through to agent prompt: ${seam.writes}", seam.writes.none { it.contains("'agent' 'prompt'") })
        rule.runOnIdle { assertEquals("draft cleared after bang send", "", v.composerDraft("p1")) }
    }

    @Test fun agentScreenRefusesTypedBangOnHelperViewWithoutWriting() {
        val helperScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        val seam = Seam(helperScreen)
        val v = openAgent(seam)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNode(hasSetTextAction()).performTextInput("! ls")
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithText("Execute").assertIsDisplayed().performClick()

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && rule.runOnIdle { v.notice == null }) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue("helper view must not write: ${seam.writes}", seam.writes.isEmpty())
        rule.runOnIdle {
            assertTrue("expected helper-view notice, got ${v.notice}", v.notice.orEmpty().contains("helper's view"))
            assertEquals("draft preserved when refused", "! ls", v.composerDraft("p1"))
        }
    }

    @Test fun agentScreenClearsEmptyBashModeWithBackspaceWhenSendingOrdinaryText() {
        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        val emptyBashScreen = mainScreen.replace("❯ ", "! ")
        val seam = Seam(emptyBashScreen)
        val v = openAgent(seam)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.onNode(hasSetTextAction()).performTextInput("hello")
        rule.runOnIdle { state(v, "link", Link.CONNECTED) }
        rule.onNodeWithContentDescription("Send").assertIsDisplayed().performClick()

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && seam.writes.none { it.contains("'agent' 'prompt' 'p1' 'hello'") }) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        val write = seam.writes.firstOrNull { it.contains("'agent' 'prompt' 'p1' 'hello'") }
        assertNotNull("expected ordinary prompt write, got ${seam.writes} notice=${v.notice}", write)
        assertTrue("expected backspace clear before prompt: $write", write!!.contains("'pane' 'send-keys' 'p1' 'backspace' && "))
        assertTrue("backspace must precede prompt: $write", write.indexOf("backspace") < write.indexOf("'agent' 'prompt' 'p1' 'hello'"))
    }

    @Test fun forcedSendOverTypedBashDraftDoesNotWriteBackspace() {
        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        val typedBashScreen = mainScreen.replace("❯ ", "! ls")
        val seam = Seam(typedBashScreen)
        val v = openAgent(seam)
        rule.runOnUiThread {
            state(v, "link", Link.CONNECTED)
            v.sendMessage(checkNotNull(v.pane("p1")), "hello", force = true)
        }

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && seam.writes.none { it.contains("'agent' 'prompt' 'p1' 'hello'") }) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        val write = seam.writes.firstOrNull { it.contains("'agent' 'prompt' 'p1' 'hello'") }
        assertNotNull("expected forced prompt write, got ${seam.writes} notice=${v.notice}", write)
        assertTrue("forced send over typed bash draft must not send backspace: $write", !write!!.contains("backspace"))
    }

    @Test fun terminalLaneClearAcceptsMatchingExpectedDraftAndRejectsMismatch() {
        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        val v = openAgent(Seam(mainScreen))
        val sid = checkNotNull(v.current).id
        rule.runOnUiThread {
            v.setComposerDraft("p1", "! ls")
            assertTrue(v.terminalLaneClear(sid, "p1", expectedDraft = "! ls"))
            assertTrue(!v.terminalLaneClear(sid, "p1", expectedDraft = "! pwd"))
            assertTrue(!v.terminalLaneClear(sid, "p1"))
        }
    }
}
