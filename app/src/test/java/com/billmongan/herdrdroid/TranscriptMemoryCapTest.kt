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
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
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

    /**
     * One turn per read by default: user, assistant, 2 KB tool output. The pane id rides in the cursor.
     * Bulk mode answers every fresh read with a long line-keyed log; an "earlier" read gets the old
     * chunk; live mode appends. Every command is captured for offset assertions.
     */
    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        private val turns = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val paneIn = Pattern.compile(""""pane":"(p\d+)"""")
        val captured = mutableListOf<String>()
        /** When set, a fresh read answers with this bulk instead of a turn (a chat longer than the open limit). */
        var bulk: String? = null
        var bulkCursor = """{"from":"/l.jsonl","file":"/l.jsonl","start":50}"""
        /** When set, every read answers with the same items (an unchanged log). */
        var frozen: String? = null
        /** When set, reads append this chunk instead (a live session after earlier content loaded). */
        var live: String? = null
        val liveCursor = """{"from":"/l.jsonl","off":9999}"""
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            captured += command
            frozen?.let { return ExecResult(0, """{"ok":true,"cur":{"off":7},"reset":false,"items":[$it]}""", "") }
            live?.let { return ExecResult(0, """{"ok":true,"cur":$liveCursor,"reset":false,"items":[$it]}""", "") }
            if ("\"earlier\"" in command) {
                val old = (1..50).joinToString(",") { """{"k":"c$it","t":"text","text":"old $it","ts":$it}""" }
                return ExecResult(0, """{"ok":true,"cur":{"from":"/l.jsonl","start":-1},"reset":false,"more":true,"items":[$old]}""", "")
            }
            bulk?.let { return ExecResult(0, """{"ok":true,"cur":$bulkCursor,"reset":true,"more":false,"items":[$it]}""", "") }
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
                val kept = org.json.JSONObject(field("transcriptCursor").get(vm) as String)
                assertEquals("the live source is kept", "/l.jsonl", kept.getString("from"))
                assertEquals("the live cursor is kept", 50, kept.getInt("start"))
                assertNotNull("newest times are kept", vm.transcriptTimes["g${OPEN_CHAT_MAX_ITEMS + 300}"])
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun joinEarlier() {
        @Suppress("UNCHECKED_CAST")
        fun loading() = (field("loadingEarlier\$delegate").get(vm) as MutableState<Boolean>).value
        val deadline = System.nanoTime() + 30_000_000_000L
        while (loading() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun bigBulk(): String = (1..OPEN_CHAT_MAX_ITEMS + 100).joinToString(",") {
        """{"k":"c$it","t":"text","text":"line $it","ts":$it}"""
    }

    /** Review H1: after a trim, Load earlier asks for the offset of the first kept item, no gap. */
    @Test fun loadEarlierAfterATrimAsksForTheFirstKeptItem() {
        start()
        computer.bulk = bigBulk()
        try {
            runBlocking {
                vm.screen = Screen.Agent("p0")
                assertTrue("bulk read works", vm.readTranscript("p0"))
                assertEquals(OPEN_CHAT_MAX_ITEMS, vm.transcriptItems.size)
                vm.loadEarlier("p0")
                joinEarlier()
                val earlier = computer.captured.last { "\"earlier\"" in it }
                assertTrue("earlier reads from the first kept line: $earlier", "\"earlier\":102" in earlier)
                assertEquals("c1", vm.transcriptItems.first().key)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Review H2: a live read after Load earlier keeps the old items; the trim waits. */
    @Test fun liveReadAfterLoadEarlierKeepsTheOldItems() {
        start()
        computer.bulk = bigBulk()
        try {
            runBlocking {
                vm.screen = Screen.Agent("p0")
                assertTrue("bulk read works", vm.readTranscript("p0"))
                vm.loadEarlier("p0")
                joinEarlier()
                assertEquals("c1", vm.transcriptItems.first().key)
                computer.bulk = null
                computer.live = (OPEN_CHAT_MAX_ITEMS + 101..OPEN_CHAT_MAX_ITEMS + 110).joinToString(",") {
                    """{"k":"c$it","t":"text","text":"live $it","ts":$it}"""
                }
                assertTrue("live read works", vm.readTranscript("p0"))
                assertEquals("no trim while earlier content is up", OPEN_CHAT_MAX_ITEMS + 60, vm.transcriptItems.size)
                assertEquals("c1", vm.transcriptItems.first().key)
                assertEquals("c${OPEN_CHAT_MAX_ITEMS + 110}", vm.transcriptItems.last().key)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Review H3: reads of an unchanged cache recount nothing. */
    @Test fun unchangedReadsDoNotRecountSizes() {
        start()
        computer.frozen = (1..3).joinToString(",") { """{"k":"f$it","t":"text","text":"same $it","ts":$it}""" }
        try {
            runBlocking {
                repeat(3) {
                    vm.prefetchChats()
                    joinPrefetch()
                    vm.evictChatsIfNeeded()
                }
                assertEquals("one sizing per chat", 3, vm.chatSizeComputations.get())
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Review M3: a chat with a message still being sent is not evicted. */
    @Test fun aChatWithAnUnsentMessageIsNotEvicted() {
        start()
        try {
            runBlocking {
                vm.memoryBudgetForTest = 1L
                vm.keepCached("mem|p0", CachedChat(listOf(UserItem("s", "typing…", sending = true)),
                    "cur", false, null))
                vm.evictChatsIfNeeded()
                assertEquals("the unsent message stays", 1, cache().size)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Review M1: with no phone store, nothing leaves memory. */
    @Test fun aMissingPhoneStoreKeepsChatsInMemory() {
        start()
        try {
            vm.chatStoreForTest = null
            runBlocking {
                vm.memoryBudgetForTest = 1L
                vm.keepCached("mem|p0", CachedChat(listOf(TextItem("t", "kept")), "cur", false, null))
                vm.evictChatsIfNeeded()
                assertEquals("no phone copy, no eviction", 1, cache().size)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** A save lane that never answers, like a phone key store that stands still (tour row 92). */
    private fun stuckLane() = object : kotlinx.coroutines.CoroutineDispatcher() {
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { /* never runs */ }
    }

    /** Review 2 H1: a stuck save lane must not hold up a background agent's question. */
    @Test fun aStuckSaveLaneDoesNotHoldUpABackgroundQuestion() {
        start()
        vm.saveLaneForTest = stuckLane()
        try {
            runBlocking {
                state("current", server)
                state("panes", panes())
                val p = panes()[1]
                val c = CachedChat(emptyList(), "cur", false, null)
                @Suppress("UNCHECKED_CAST")
                (field("transcriptCache").get(vm) as MutableMap<String, CachedChat>)["mem|p1"] = c
                computer.live = """{"k":"u9","t":"user","text":"dig the beds","ts":9},""" +
                    """{"k":"t9","t":"text","text":"The beds are dug. Want me to plant the beans now?","ts":10,"ends":true}"""
                kotlinx.coroutines.withTimeout(15_000) { vm.catchUp("mem", p, c) }
                assertTrue("the background question still shows", vm.prose.open().isNotEmpty())
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 2.3.5 step 4: memory pressure drops kept chats past half the budget, never drafts. */
    @Test fun memoryPressureDropsKeptChatsButNeverDrafts() {
        start()
        try {
            runBlocking {
                vm.memoryBudgetForTest = 1_000L
                vm.shownAt["mem|p0"] = 1L
                vm.shownAt["mem|p1"] = 2L
                vm.keepCached("mem|p0", CachedChat(listOf(TextItem("t", "kept one")), "cur", false, null))
                vm.keepCached("mem|p1", CachedChat(listOf(TextItem("t", "kept two")), "cur", false, null))
                val draft = AppViewModel.PendingSend(1, "p0", "draft text", System.currentTimeMillis(), 0)
                vm.pendingSends = listOf(draft)
                vm.memoryPressure(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
                val deadline = System.nanoTime() + 30_000_000_000L
                while (cache().size > 1 && System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(5)
                }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("half the budget keeps one chat", 1, cache().size)
                assertTrue("the total fits half the budget", vm.cachedBytesTotal() <= 500L)
                assertEquals("the draft survives", listOf(draft), vm.pendingSends)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Review 2 M1: an evicted chat comes back from the phone copy when its agent finishes. */
    @Test fun anEvictedChatComesBackFromThePhoneCopy() {
        start()
        try {
            runBlocking {
                state("current", server)
                state("panes", panes())
                val saved = CachedChat(
                    listOf(
                        UserItem("u9", "dig the beds"),
                        TextItem("t9", "The beds are dug. Want me to plant the beans now?", ends = true)),
                    "cur", false, null, agent = "codex", session = "sess-p1", terminal = "term-p1")
                assertTrue("the phone copy is written", vm.chatStoreForTest!!.save("mem", "p1", saved))
                val loaded = kotlinx.coroutines.withTimeout(15_000) { vm.loadKeptFromDisk("mem", panes()[1]) }
                assertNotNull("the evicted chat comes back from the phone copy", loaded)
                assertTrue("it carries the background question",
                    loaded!!.items.any { it.key == "t9" })
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
