package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.ScreenTimes
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.QPart
import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionItem
import com.billmongan.herdrdroid.transcript.TextItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Step 1 (hd235-memory): measure the base. Simulates 16 h of reads with made-up data like
 * Bill's: 3 servers, 45 panes, long turns with 50 KB tool outputs, server and pane switches,
 * background and back. Prints used heap after GC per simulated hour and the 10 largest holders.
 *
 * Report-only on the base: step 6 adds the flat-heap assertion (last hour within 5 % of the
 * third, under half of max), which fails on this base and passes after the fix.
 */
@RunWith(RobolectricTestRunner::class)
class TranscriptMemory16hTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val servers = List(3) { i ->
        Server(id = "mem-$i", name = "Mem $i", host = "192.0.2.${i + 1}", port = 22, user = "u", herdrPath = "herdr")
    }
    private val statuses = listOf(Status.IDLE, Status.WORKING, Status.DONE, Status.IDLE, Status.WORKING)
    private fun panesOf(server: Int) = List(15) { j ->
        Pane("m$server-$j", "tab", "w$server", "codex", statuses[(server + j) % statuses.size], "",
            "/sim", sessionId = "sess-$server-$j", scrollOffset = 0, terminalId = "term-$server-$j")
    }

    private val dir = java.nio.file.Files.createTempDirectory("hd-mem16h").toFile()
    private val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { it }, { it })
    private lateinit var vm: AppViewModel
    private val computer = Computer()

    /** Each pane's fake log: one turn (user, assistant, 50 KB tool output) appended per read. */
    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        private val turns = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val paneIn = Regex(""""pane":"(m\d+-\d+)"""")
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            val pane = paneIn.find(command)?.groupValues?.get(1) ?: return ExecResult(1, "", "no pane")
            val n = (turns[pane] ?: 0) + 1
            turns[pane] = n
            val big = "x".repeat(50_000)
            val items = """
                {"k":"u-$pane-$n","t":"text","text":"do the thing $n for $pane","ts":$n},
                {"k":"a-$pane-$n","t":"text","text":"done $n, see output","ts":$n},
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
        val s0 = servers[0]
        field("herdr").set(vm, Herdr(HerdrSsh(s0.host, s0.port, s0.user, Credentials(null, null), null, { null }),
            s0.herdrPath, Backend.TUI, null, computer))
        state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        vm.chatStoreForTest = store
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

    private fun heapUsed(): Long {
        System.gc()
        Thread.sleep(50)
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun strBytes(s: String) = s.length * 2L + 48

    /** Rough retained bytes of one kept chat: item texts plus the four per-item time maps. */
    private fun chatBytes(c: CachedChat): Long {
        var n = 256L + strBytes(c.cursor) + strBytes(c.title.orEmpty())
        for (i in c.items) n += 128 + strBytes((i as? TextItem)?.text.orEmpty()) + strBytes(i.key)
        for (m in listOf(c.times, c.seen, c.logTimes, c.shown)) n += m.size * 160L
        return n
    }

    private fun holderBytes(): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        var chat = 0L
        var chatN = 0
        val cache = field("transcriptCache").get(vm) as Map<String, CachedChat>
        for ((k, c) in cache) {
            chat += strBytes(k) + chatBytes(c)
            chatN++
        }
        out += "transcriptCache($chatN chats)" to chat
        var q = 0L
        var qN = 0
        for ((k, qs) in vm.questionLogs) {
            q += strBytes(k)
            qN += qs.size
            for (item in qs) q += 160 + strBytes(item.key) + item.parts.sumOf { strBytes(it.question) }
        }
        out += "questionLogs($qN questions)" to q
        @Suppress("UNCHECKED_CAST")
        val seen = field("screenSeen").get(vm) as Map<String, Map<String, Long>>
        var s = 0L
        var sN = 0
        for ((k, m) in seen) {
            s += strBytes(k) + m.size * 160L
            sN += m.size
        }
        out += "screenSeen($sN stamps)" to s
        return out.sortedByDescending { it.second }.take(10)
    }

    @Test fun sixteenHoursOfReads() {
        start()
        try {
            runBlocking {
                val hours = mutableListOf<Long>()
                repeat(16) { h ->
                    // A server switch every ~5 h, a pane switch every round: the open chat is
                    // never the prefetched one, background panes accumulate like on the phone.
                    val s = h / 6
                    state("current", servers[s])
                    state("panes", panesOf(s))
                    field("transcriptPane").set(vm, "m$s-${h % 15}")
                    vm.prefetchChats()
                    joinPrefetch()
                    // Questions and first-seen stamps land beside the chats.
                    val sid = servers[s].id
                    for (j in 0 until 3) {
                        val pid = "m$s-${(h + j) % 15}"
                        val before = vm.questionLogs["$sid|$pid"].orEmpty()
                        vm.putQuestions(sid, pid, before + QuestionItem("q-$pid-$h",
                            listOf(QPart(question = "run it? $h")), QState.OPEN, "codex", after = "a-$pid-$h",
                            at = h.toLong()))
                        vm.noteScreenSeen(pid, listOf(
                            ScreenTimes.Msg(0, 1, "a-$pid-$h", null),
                            ScreenTimes.Msg(2, 3, "o-$pid-$h", null)))
                    }
                    val used = heapUsed()
                    hours += used
                    val holders = holderBytes().joinToString(" ") { (n, b) -> "$n=${b / 1024}K" }
                    println("MEM16H hour=$h heap=${used / 1024}K $holders")
                }
                val holders = holderBytes().joinToString("\n  ") { (n, b) -> "$n: ${b / 1024}K" }
                println("MEM16H top holders after 16 h:\n  $holders")
                println("MEM16H heap by hour (K): ${hours.map { it / 1024 }}")
                val report = "heap by hour (K): ${hours.map { it / 1024 }}\n" +
                    "top holders after 16 h (K):\n  $holders\n"
                System.getenv("HD_MEM16H_OUT")?.let {
                    java.io.File(it).apply { parentFile?.mkdirs(); writeText(report) }
                }
                // Step 1 only measures; step 6 asserts flat heap here (fails on the base).
                assertTrue("16 simulated hours read", hours.size == 16)
            }
        } finally {
            vm.clearForTest()
            dir.deleteRecursively()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
