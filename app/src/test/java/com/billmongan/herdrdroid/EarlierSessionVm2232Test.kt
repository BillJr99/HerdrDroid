package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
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
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.ChatStore
import com.billmongan.herdrdroid.transcript.TextItem
import androidx.compose.ui.test.junit4.createComposeRule
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.32: what the app asks the log reader for, so a chat can be read back past the phone's copy and past a restart. */
@RunWith(AndroidJUnit4::class)
class EarlierSessionVm2232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "earlier", name = "T", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val dir = java.nio.file.Files.createTempDirectory("hd-earlier").toFile()
    private val store = ChatStore(dir, { it }, { it })
    private lateinit var vm: AppViewModel
    private val computer = Computer()

    @After fun close() {
        if (::vm.isInitialized) rule.runOnUiThread { vm.clearForTest() }
        dir.deleteRecursively()
    }

    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        val asked = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        @Volatile var log = """{"ok":false,"why":"no log"}"""
        override suspend fun bulk(command: String) = ExecResult(1, "", "fixture")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(1, "", "fixture")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            Regex("""'(\{.*\})'""").find(command)?.let { asked += JSONObject(it.groupValues[1]) }
            return ExecResult(0, log, "")
        }
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private fun pane(session: String, terminal: String = "t1", agent: String = "codex") =
        Pane("p1", "tab", "w1", agent, Status.IDLE, "", "/fixture", terminalId = terminal, scrollOffset = 0, sessionId = session)

    private fun start(p: Pane) = rule.runOnUiThread {
        vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, computer))
        state("current", server)
        state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        vm.chatStoreForTest = store
        state("panes", listOf(p))
    }

    /** A pane list arrives. */
    private fun listed(p: Pane) = rule.runOnUiThread {
        state("panes", listOf(p))
        AppViewModel::class.java.declaredMethods.single { it.name == "maintainChats" }.apply { isAccessible = true }
            .invoke(vm, emptyMap<String, Pane>(), listOf(p))
    }

    private fun chainAsked(): List<String> {
        rule.runOnUiThread { vm.openPane("p1"); runBlocking { vm.readTranscript("p1") } }
        return computer.asked.last().optJSONArray("chain")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
    }

    @Test fun theReaderIsToldTheSessionsThisPaneWasIn() {
        start(pane("a"))
        listed(pane("a")); listed(pane("a")); listed(pane("b"))
        assertEquals(listOf("a", "b"), chainAsked())
    }

    @Test fun anotherTerminalOrAgentInThePaneStartsOver() {
        start(pane("a"))
        listed(pane("a")); listed(pane("b", terminal = "t2"))
        assertEquals(listOf("b"), chainAsked())
        listed(pane("c", terminal = "t2", agent = "claude"))
        assertEquals(listOf("c"), chainAsked())
    }

    /** The phone keeps the newest 300 items; the rest of the same session could not be reached again. */
    @Test fun aKeptChatWithoutItsOldestItemsCanStillLoadEarlier() {
        val file = "/fixture/rollout-a.jsonl"
        val items = (1..400).map { TextItem("x${it * 10}", "message $it") }
        assertTrue(store.save("earlier", "p1", CachedChat(items, """{"file":"$file","off":5000}""", true, null, 10L, file, "codex",
            times = items.associate { it.key to 1L }, session = "a")))
        start(pane("a"))
        rule.runOnUiThread { vm.openPane("p1") }
        assertEquals(300, vm.transcriptItems.size)
        assertTrue("Load earlier is offered", vm.canLoadEarlier)
        computer.log = """{"ok":true,"cur":{"file":"$file","start":0,"earlier":true},"reset":false,"more":false,"items":[""" +
            (99..101).joinToString { """{"k":"x${it * 10}","t":"text","text":"message $it"}""" } + "]}"
        rule.runOnUiThread { vm.loadEarlier("p1") }
        rule.waitUntil(5_000) { !vm.loadingEarlier && vm.transcriptItems.size > 300 }
        val ask = computer.asked.last { it.has("earlier") }
        assertEquals("up to and with the oldest kept line", 1020L, ask.getLong("earlier"))
        assertEquals(listOf("message 99", "message 100", "message 101", "message 102"), vm.transcriptItems.take(4).map { (it as TextItem).text })
        assertEquals(302, vm.transcriptItems.size)
        assertFalse(vm.canLoadEarlier)
    }
}
