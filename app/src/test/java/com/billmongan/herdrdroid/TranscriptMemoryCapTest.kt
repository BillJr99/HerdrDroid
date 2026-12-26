package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.OPEN_CHAT_MAX_ITEMS
import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Step 2 (hd235-memory): the in-memory chats stay within a budget. Modeled on
 * TranscriptMemory16hTest's harness, small enough to run every time.
 */
@RunWith(RobolectricTestRunner::class)
class TranscriptMemoryCapTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val server = Server(id = "mem", name = "Mem", host = "192.0.2.9", port = 22, user = "u", herdrPath = "herdr")
    private fun panes() = listOf("p0", "p1", "p2").map {
        Pane(it, "tab", "w", "codex", Status.IDLE, "", "/sim",
            sessionId = "sess-$it", scrollOffset = 0, terminalId = "term-$it")
    }

    private val dir = java.nio.file.Files.createTempDirectory("hd-memcap").toFile()
    private lateinit var vm: AppViewModel
    private val computer = Computer()

    /** One turn per read: user, assistant, 2 KB tool output. The pane id rides in the cursor. */
    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        private val turns = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val paneIn = Pattern.compile(""""pane":"(p\d+)"""")
        /** When set, every read answers with this bulk instead of a turn (a chat longer than the open limit). */
        var bulk: String? = null
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            bulk?.let { return ExecResult(0, """{"ok":true,"cur":{"off":1500},"reset":true,"more":false,"items":[$it]}""", "") }
            val m = paneIn.matcher(command)
            if (!m.find()) return ExecResult(1, "", "no pane")
            val pane = m.group(1)
            val n = (turns[pane] ?: 0) + 1
            turns[pane] = n
            val big = "y".repeat(2_000)
            val items = """
                {"k":"u-$pane-$n","t":"text","text":"do $n","ts":$n},
                {"k":"a-$pane-$n","t":"text","text":"done $n","ts":$n},
                {"k":"o-$pane-$n","t":"text","text":"$big","ts":$n}
            """.trimIndent()
            return ExecResult(0, """{"ok":true,"cur":{"off":$n},"reset":false,"items":[$items]}""", "")
        }
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("${name}\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    private fun start() {
        vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        field("herdr").set(vm, Herdr(HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null }),
            server.herdrPath, Backend.TUI, null, computer))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", panes())
        vm.holdReconnectForTest()
        vm.chatStoreForTest = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
        vm.saveLaneForTest = Dispatchers.Unconfined
        vm.memoryBudgetForTest = 20_000L
    }

    private suspend fun joinPrefetch() {
        val job = field("prefetchJob").get(vm) as? kotlinx.coroutines.Job ?: return
        val deadline = System.nanoTime() + 30_000_000_000L
        while (!job.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(5)
        }
        job.join()
    }

    @Suppress("UNCHECKED_CAST")
    private fun cache(): MutableMap<String, CachedChat> =
        field("transcriptCache").get(vm) as MutableMap<String, CachedChat>

    /** Step 2: past the budget, the least recently shown chats leave memory; the newest shown stays. */
    @Test fun anOverBudgetCacheEvictsLeastRecentlyShownDiskFirst() {
        start()
        try {
            runBlocking {
                vm.shownAt["mem|p0"] = 1L
                vm.shownAt["mem|p1"] = 2L
                vm.shownAt["mem|p2"] = 3L
                repeat(2) {
                    vm.prefetchChats()
                    joinPrefetch()
                }
                vm.evictChatsIfNeeded(setOf("mem|p2"))
                val keys = cache().keys
                assertTrue("newest shown chat stays: $keys", keys.contains("mem|p2"))
                assertTrue("oldest shown chat goes first: $keys", !keys.contains("mem|p0"))
                assertTrue("evicted chat was written to the phone first",
                    vm.chatStoreForTest!!.load("mem", "p0") != null)
                assertTrue("eviction keeps the total within budget",
                    vm.cachedBytesTotal() <= (vm.memoryBudgetForTest ?: Long.MAX_VALUE))
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Step 2: when the phone copy cannot be written, the chat stays in memory. */
    @Test fun aFailedDiskWriteKeepsTheChatInMemory() {
        start()
        try {
            vm.chatStoreForTest = com.billmongan.herdrdroid.transcript.ChatStore(dir,
                { throw java.io.IOException("no disk") }, { it })
            runBlocking {
                vm.shownAt["mem|p0"] = 1L
                vm.shownAt["mem|p1"] = 2L
                vm.shownAt["mem|p2"] = 3L
                repeat(2) {
                    vm.prefetchChats()
                    joinPrefetch()
                }
                vm.evictChatsIfNeeded(setOf("mem|p2"))
                assertEquals("a chat with no phone copy stays", 3, cache().size)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Step 2: the open chat past its generous limit keeps its newest; earlier stays reachable. */
    @Test fun anOpenChatBeyondTheGenerousLimitKeepsItsNewest() {
        start()
        // The fake answers every log read with the same bulk: 300 items past the open limit.
        computer.bulk = (1..OPEN_CHAT_MAX_ITEMS + 300).joinToString(",") {
            """{"k":"g$it","t":"text","text":"line $it","ts":$it}"""
        }
        try {
            runBlocking {
                vm.screen = Screen.Agent("p0")
                val ok = vm.readTranscript("p0")
                assertTrue("bulk read works", ok)
                val shown = vm.transcriptItems
                assertEquals(OPEN_CHAT_MAX_ITEMS, shown.size)
                assertEquals("g${OPEN_CHAT_MAX_ITEMS + 300}", shown.last().key)
                assertEquals("g301", shown.first().key)
                assertTrue("the trimmed chat still says there is more", vm.transcriptMore)
                assertEquals("the live cursor is kept", """{"off":1500}""", field("transcriptCursor").get(vm))
                assertNotNull("newest times are kept", vm.transcriptTimes["g${OPEN_CHAT_MAX_ITEMS + 300}"])
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
