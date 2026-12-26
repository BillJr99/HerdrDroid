package com.billmongan.herdrdroid.herdr

import android.os.Looper
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Step 3 (hd235-memory): the pane-list read's heavy screen parsing runs off the main thread,
 * while small screens stay inline so a caller draining only the main thread still sees them.
 * A Claude pane whose tail shows a question dialog is promoted, proving the detection ran;
 * the recording dispatcher proves where it ran.
 */
@RunWith(RobolectricTestRunner::class)
class PaneListThreadsTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    /** Records the threads a block actually ran on, then runs it on Default. */
    private class Recording : CoroutineDispatcher() {
        val threads = ConcurrentHashMap.newKeySet<Thread>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            Dispatchers.Default.dispatch(context, Runnable {
                threads += Thread.currentThread()
                block.run()
            })
        }
    }

    private class Computer(val big: Boolean) : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) =
            ExecResult(0, if ("@@herdrdroid@@w:" in command) tails() else panes(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) =
            ExecResult(1, "", "unused")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) =
            ExecResult(1, "", "unused")

        private fun panes() = """{"result":{"panes":[
            {"pane_id":"w:p0","tab_id":"w:t0","workspace_id":"w","terminal_id":"t0","agent":"codex","agent_status":"idle","terminal_title_stripped":"u@h: ~/w","foreground_cwd":"/w"},
            {"pane_id":"w:p1","tab_id":"w:t0","workspace_id":"w","terminal_id":"t1","agent":"claude","agent_status":"idle","terminal_title_stripped":"u@h: ~/w","foreground_cwd":"/w"}
            ]}}""" + "\n@@herdrdroid-tabs@@ 0\n" + """{"result":{"tabs":[{"tab_id":"w:t0","label":"w"}]}}"""

        private fun dialog() = """
            working on the plan
            ❯ 1. yes
              2. no
            Enter to select · ↑/↓ to navigate · Esc to cancel
        """.trimIndent()

        private fun tails(): String {
            // The reader only sends the last 80 lines, so a heavy tail is long lines, not many.
            val screen = if (big) ("x".repeat(900) + "\n").repeat(40) + dialog() else dialog()
            return "@@herdrdroid@@w:p0\nidle screen\n@@herdrdroid@@w:p1\n$screen\n"
        }
    }

    private fun herdr(big: Boolean) = Herdr(
        HerdrSsh("192.0.2.20", 22, "u", Credentials(null, null), null, { null }),
        "herdr", Backend.TUI, null, Computer(big))

    /** Review 2 A: a heavy screen parses off the main thread. */
    @Test fun aHeavyScreenParsesOffTheMainThread() {
        val h = herdr(big = true)
        assertEquals("production parses on Default", Dispatchers.Default, h.parseDispatcher)
        val rec = Recording()
        h.parseDispatcher = rec
        val snapshot = runBlocking { h.paneSnapshot() }
        assertTrue("the list read completes", snapshot.complete)
        assertEquals(listOf("w:p1", "w:p0"), snapshot.panes.map { it.id })
        assertEquals(Status.NEEDS_YOU, snapshot.panes[0].status)
        assertEquals(Status.IDLE, snapshot.panes[1].status)
        assertTrue("the detection ran somewhere", rec.threads.isNotEmpty())
        val main = Looper.getMainLooper().thread
        assertTrue("no list parsing on ${main.name}: ${rec.threads.map { it.name }}",
            rec.threads.none { it === main })
    }

    /** Review 2 A: a small screen stays inline, with the same promotion. */
    @Test fun aSmallScreenStaysInline() {
        val h = herdr(big = false)
        val rec = Recording()
        h.parseDispatcher = rec
        val snapshot = runBlocking { h.paneSnapshot() }
        assertTrue("the list read completes", snapshot.complete)
        assertEquals(listOf("w:p1", "w:p0"), snapshot.panes.map { it.id })
        assertEquals(Status.NEEDS_YOU, snapshot.panes[0].status)
        assertEquals("small screens never leave the caller", 0, rec.threads.size)
    }
}
