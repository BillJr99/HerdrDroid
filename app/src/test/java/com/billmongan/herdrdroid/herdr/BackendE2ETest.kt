package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.ssh.KeySource
import com.billmongan.herdrdroid.ssh.UnconfirmedHostKey
import com.billmongan.herdrdroid.transcript.TranscriptRead
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The app's real herdr code against a throwaway server running both the herdr TUI and herdr-core
 * (the Herdr App's server), with a stand-in `claude` that echoes what it is sent. Skipped unless
 * HD_HC_HOST (the server), HD_HC_KEY (a private key file it accepts) and HD_HC_USER are set; see
 * tools/hc-e2e for the server.
 */
class BackendE2ETest {
    private val host = System.getenv("HD_HC_HOST")
    private val user = System.getenv("HD_HC_USER") ?: "dev"
    private val port = System.getenv("HD_HC_PORT")?.toIntOrNull() ?: 22

    private fun connect(): HerdrSsh {
        val creds = Credentials(KeySource.Imported(File(System.getenv("HD_HC_KEY")).readText(), null), null)
        // First contact reports the host key; pin it the way the app does after you confirm it.
        val fp = try {
            runBlocking { HerdrSsh(host, port, user, creds, null, { null }).exec("true") }
            null
        } catch (e: UnconfirmedHostKey) {
            e.fingerprint
        }
        return HerdrSsh(host, port, user, creds, fp, { null })
    }

    @Test fun bothBackendsDoEverythingTheAppUses() = runBlocking {
        assumeTrue("no herdr test server", !host.isNullOrBlank())
        val ssh = connect()
        try {
            val d = detectBackend(ssh, "herdr")
            assertTrue("herdr TUI running", d.tuiRunning)
            assertTrue("herdr-core running", d.coreRunning)
            assertNotNull("hc found", d.hcPath)
            for (backend in listOf(Backend.TUI, Backend.CORE)) runFlow(ssh, backend, d.hcPath)
        } finally {
            ssh.close()
        }
    }

    @Test fun questionReadDoesNotWaitForBulkSshCommand() = runBlocking {
        assumeTrue("no herdr test server", !host.isNullOrBlank())
        val ssh = connect()
        val control = connect()
        val dir = control.exec("mktemp -d").out.trim()
        require(dir.matches(Regex("/tmp/tmp\\.[A-Za-z0-9]+")))
        val question = checkNotNull(javaClass.getResource("/screens/claude/captured-2026-11-13/multi-question.txt")).readText()
        try {
            assertEquals(0, control.execInput("cat > '$dir/screen'", question.toByteArray()).exit)
            assertEquals(0, control.execInput("cat > '$dir/herdr' && chmod +x '$dir/herdr'",
                "#!/bin/sh\ncat '$dir/screen'\n".toByteArray()).exit)
            val bulk = async { ssh.exec(": > '$dir/started'; while [ ! -f '$dir/release' ]; do sleep 0.05; done", 12) }
            try {
                withTimeout(5_000) {
                    while (control.exec("test -f '$dir/started'").exit != 0) delay(25)
                }
                val read = async { Herdr(ssh, "$dir/herdr").read("test-pane", 80) }
                try {
                    val start = System.nanoTime()
                    val screen = withTimeout(3_000) { read.await() }
                    val prompt = detectPrompt(screen, blocked = true, agent = "claude")
                    assertEquals(3, prompt?.choices?.size)
                    assertFalse("bulk command still running when choices become usable", bulk.isCompleted)
                    println("Question read and parsed in ${(System.nanoTime() - start) / 1_000_000} ms while bulk SSH was held")
                } finally {
                    read.cancel()
                }
            } finally {
                control.exec(": > '$dir/release'")
                assertEquals(0, bulk.await().exit)
            }
        } finally {
            control.exec("rm -f '$dir/screen' '$dir/herdr' '$dir/started' '$dir/release' && rmdir '$dir'")
            control.close()
            ssh.close()
        }
    }

    /**
     * 2.2.20: a real OpenSSH server (MaxSessions 10, as shipped) frees a place only when the program behind it ends. Chats
     * opened and left, and commands that hang, must leave room for the list, the chat, an answer and a message.
     */
    @Test fun quickChatVisitsAndHungCommandsLeaveRoomForEverythingElse() = runBlocking {
        assumeTrue("no herdr test server", !host.isNullOrBlank())
        val ssh = connect()
        val control = connect()
        val script = File("src/main/assets/transcript.py").readBytes()
        val cwd = "/home/dev/visits"
        val log = "/home/dev/.claude/projects/-home-dev-visits"
        suspend fun left(what: String) = control.exec("pgrep -fc '$what' || true").out.trim().toInt()
        try {
            assertEquals(0, control.execInput("mkdir -p $cwd $log && cat > $log/visit.jsonl",
                """{"type":"user","uuid":"u1","sessionId":"visit","cwd":"$cwd","timestamp":"2026-01-01T00:00:00Z","message":{"role":"user","content":"the first message"}}
""".toByteArray()).exit)
            assertEquals("the limit as shipped", "0", control.exec("grep -c '^MaxSessions' /etc/ssh/sshd_config || true").out.trim())
            val h = Herdr(ssh, "herdr")
            val id = h.startAgent("claude", cwd, "visits", "visits", null)
            delay(1_500)
            val pane = checkNotNull(h.panes().firstOrNull { it.id == id })
            val link = ssh.connectionIdentity
            // Standing channels, as the app has while a chat is open.
            val standing = List(3) { launch { ssh.execNow("exec sleep 25", 30) } }
            repeat(20) { visit ->
                val first = CompletableDeferred<TranscriptRead>()
                val follow = launch { h.followTranscript(pane, "", script, 120) { first.complete(it) } }
                withTimeout(15_000) { first.await() }
                follow.cancelAndJoin()
                assertTrue("visit $visit: the same connection", ssh.connectionIdentity === link)
            }
            delay(2_000)
            assertEquals("follow commands left on the computer", 0, left("[_]_follow__"))
            // Hung commands, each given up by the phone after a second.
            List(5) { async { ssh.execNow("exec sleep 987", 1) } }.forEach { assertEquals(-2, it.await().exit) }
            delay(1_000)
            assertEquals("hung commands left on the computer", 0, left("[s]leep 987"))

            assertTrue("the list", h.panes().any { it.id == id })
            assertTrue("the chat", checkNotNull(h.transcript(pane, "", script)).ok)
            h.sendKeys(id, "o", "k", "enter")
            h.sendMessage(pane, "after the visits", clearBashMode = false)
            delay(1_200)
            val screen = h.read(id, 40)
            assertTrue("the answer: $screen", screen.contains("you said: ok"))
            assertEquals("the message, once", 1, Regex("you said: after the visits").findAll(screen).count())
            assertTrue("nothing was reconnected", ssh.connectionIdentity === link)
            standing.forEach { it.cancelAndJoin() }
            h.closeTab(pane.tabId)
        } finally {
            control.close()
            ssh.close()
        }
    }

    /** Six background jobs leave two places for a message and the open chat, even on the same socket. */
    @Test fun backgroundJobsLeaveRoomForAnOpenChatAndAnInFlightSend() = runBlocking {
        assumeTrue("no herdr test server", !host.isNullOrBlank())
        val ssh = connect()
        val control = connect()
        val mark = "/tmp/held-${System.nanoTime()}"
        try {
            ssh.exec("true")
            val link = checkNotNull(ssh.connectionIdentity)
            val socket = checkNotNull(ssh.socketIdentity)
            // Out of the session's process group, as a program that a signal to it does not reach.
            val held = List(6) { launch { runCatching { ssh.execNow("exec setsid -w sleep 40", 45) } } }
            val send = async { ssh.execNow("sleep 8; echo sent >> $mark", 30, link, WritePermit()) }
            delay(1_500)
            val start = System.nanoTime()
            assertEquals("a read", "here", kotlinx.coroutines.withContext(com.billmongan.herdrdroid.ssh.OpenPane) { ssh.exec("echo here").out.trim() })
            println("Six background jobs: a read answered after ${(System.nanoTime() - start) / 1_000_000} ms")
            assertTrue("without another sign-in", ssh.socketIdentity === socket)
            assertTrue("of the same link, so what was bound to it goes on", ssh.connectionIdentity === link)
            assertTrue("with the send still running", send.isActive)
            assertEquals(0, send.await().exit)
            assertEquals("sent", control.exec("cat $mark").out.trim())
            control.exec("pkill -f '[s]leep 40'")
            held.forEach { it.join() }
        } finally {
            control.exec("rm -f $mark; pkill -f '[s]leep 40'")
            control.close()
            ssh.close()
        }
    }

    private suspend fun runFlow(ssh: HerdrSsh, backend: Backend, hcPath: String?) {
        val h = Herdr(ssh, "herdr", backend, hcPath)
        val tag = backend.name.lowercase()
        h.check()
        assertTrue("$tag: the stand-in agent is found", "claude" in h.installedAgents())

        // New session: on a fresh herdr this also makes the first workspace.
        val label = "e2e-$tag"
        val pane = h.startAgent("claude", "~/e2e", label, "e2e$tag", null)
        delay(1_500)
        val listed = h.panes().firstOrNull { it.id == pane }
        assertNotNull("$tag: the new session is listed", listed)
        assertEquals("$tag: it runs claude", "claude", listed!!.agent)
        assertTrue("$tag: in the folder asked for (${listed.cwd})", listed.cwd.endsWith("/e2e"))

        // Talking to it: a message with Enter, typed keys, and the screen read back.
        h.typeAndEnter(pane, "hello $tag")
        delay(1_200)
        assertTrue("$tag: the message arrived", h.read(pane, 40).contains("you said: hello $tag"))
        h.sendText(pane, "ok")
        h.sendKeys(pane, "enter")
        delay(1_200)
        assertTrue("$tag: typed keys arrived", h.read(pane, 40).contains("you said: ok"))
        assertTrue("$tag: previews read the screen", h.previews(listOf(pane))[pane]?.tail?.contains("you said") == true)
        // The mode chip's key, accepted by both.
        h.sendKeys(pane, "shift+tab")

        // Rename where the backend can; herdr-core says it can't instead of pretending.
        if (h.canRename) {
            h.renameTab(listed.tabId, "$label-renamed")
            delay(800)
            assertEquals("$tag: renamed", "$label-renamed", h.panes().first { it.id == pane }.tabLabel)
        } else {
            assertFalse(h.canRename)
            assertTrue("$tag: rename refused", runCatching { h.renameTab(listed.tabId, "x") }.isFailure)
        }

        // Close session: gone from the list, folder untouched.
        h.closeTab(listed.tabId)
        delay(1_000)
        assertTrue("$tag: closed", h.panes().none { it.id == pane })
        assertEquals("$tag: folder kept", 0, ssh.exec("test -d \"\$HOME/e2e\"").exit)
    }
}
