package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.SubagentTemplates
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.SEND_AS_SUBAGENT_ITEM
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.17: "Send as subagent" in the composer "⋯" menu, on every agent tab, through the normal send path. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class SendAsSubagent2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private class Computer(val agent: String) : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = mutableListOf<String>()
        private val p = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab-p1","agent":"$agent","agent_status":"idle","cwd":"/fixture","terminal_id":"t-p1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$p]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.contains("send-") || command.contains("'agent' 'prompt'")) writes += command
            if (command.endsWith("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":$p}}""", "")
            if (command.contains("'pane' 'read'")) return ExecResult(0, "──\n❯ \n──", "")
            return ExecResult(0, "", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, "", "")
    }

    private fun setUp(pc: Computer): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "sub-fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        rule.runOnUiThread {
            field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, pc))
            state<Server?>("current").value = server
            state<Link>("link").value = Link.CONNECTED
            state<List<Pane>>("panes").value = listOf(Pane("p1", "tab-p1", "w1", pc.agent, Status.IDLE, "", "/fixture", tabLabel = pc.agent, terminalId = "t-p1"))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.openPane("p1")
        }
        return vm
    }

    private fun waitFor(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(50)
            if (rule.runOnIdle { done() }) return
            Thread.sleep(10)
        }
        fail("timed out")
    }

    private fun relink(vm: AppViewModel) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = Link.CONNECTED
    }

    private fun itemOn(agent: String) {
        val vm = setUp(Computer(agent))
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).assertExists()
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun claudeTabHasIt() = itemOn("claude")
    @Test fun codexTabHasIt() = itemOn("codex")
    @Test fun grokTabHasIt() = itemOn("grok")
    @Test fun museTabHasIt() = itemOn("muse")
    @Test fun vibeTabHasIt() = itemOn("vibe")
    @Test fun ompTabHasIt() = itemOn("omp")
    @Test fun piTabHasIt() = itemOn("pi")
    @Test fun opencodeTabHasIt() = itemOn("opencode")
    @Test fun agyTabHasIt() = itemOn("agy")
    @Test fun kiroTabHasIt() = itemOn("kiro")

    @Test fun aTypedMessageGoesOutWrappedThroughTheNormalSendAndTheBoxClears() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Summarize the README")
            rule.onNodeWithText("⋯").performClick()
            // Reads that go past the fake mark the link lost; the send needs it up when it starts.
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            try { waitFor { pc.writes.any { "'agent' 'prompt' 'p1'" in it } || pc.writes.any { "send-text" in it } } } catch (e: AssertionError) {
                throw AssertionError("draft=${vm.composerDraft("p1")} notice=${vm.notice} writes=${pc.writes} log=${com.billmongan.herdrdroid.diag.DiagLog.text().takeLast(1500)}", e)
            }
            rule.runOnIdle {
                val sent = pc.writes.first { "'agent' 'prompt' 'p1'" in it || "send-text" in it }
                assertTrue(sent, sent.contains("Agent tool"))
                assertTrue(sent, sent.contains("Summarize the README"))
                assertTrue(sent, sent.contains("TASK BEGINS (id "))
                assertTrue(sent, sent.contains(SubagentTemplates.REPLY_LINE))
                assertEquals("", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun anEmptyBoxSendsNothingAndSaysWhy() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals(SubagentTemplates.blockedReason(""), vm.notice)
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun aSlashCommandIsNotWrapped() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("/model")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals("/model", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
