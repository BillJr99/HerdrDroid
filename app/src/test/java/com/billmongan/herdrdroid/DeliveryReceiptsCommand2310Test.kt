package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.runTypedBangCommand
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * 2.3.10 (review M1): a queued `!` command that really runs must leave a **Delivered** receipt.
 * The stand-in herdr is the one ExecuteBusy2220Test uses; the screen starts mid-turn so the
 * command queues, then goes idle so the queue sends it.
 */
@RunWith(RobolectricTestRunner::class)
class DeliveryReceiptsCommand2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val dir: File = kotlin.io.path.createTempDirectory("receipts-command").toFile()
    private val vm by lazy { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }
    private val pane = Pane("p1", "tab", "w1", "claude", Status.WORKING, "", "/fixture",
        scrollOffset = 0, sessionId = "session-1", terminalId = "terminal-1")

    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/claude/background-agent-2.1.352/$name.ansi")) { name }.readText()
            .replace(Regex("""\d+s · ↓"""), "@@s · ↓")

    private fun String.midTurn() = split('\n').joinToString("\n") {
        if ("background agent to finish" in it) "✶ Crafting… (@@s · ↓ 166 tokens)" else it.replace(" · ↓ to manage", " · esc to interrupt · ↓ to manage")
    }

    private fun file(name: String) = File(dir, name)
    private fun phase(p: String, text: String) = file("$p.ansi").writeText(text)
    private fun writes() = file("log").takeIf { it.exists() }?.readLines().orEmpty()

    private inner class Shell : Herdr.Commands {
        override val connection = Any()
        private fun sh(command: String): ExecResult {
            val p = ProcessBuilder("sh", "-c", command).apply { environment()["FAKE"] = dir.path }.start()
            p.outputStream.close()
            val out = p.inputStream.readBytes().decodeToString()
            return ExecResult(p.waitFor(), out, "")
        }
        override suspend fun bulk(command: String) = sh(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = sh(command)
    }

    @Before fun open() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        file("herdr").apply { writeText(FAKE_HERDR); setExecutable(true) }
        phase("idle", res("idle")); phase("bang", res("bang")); phase("after", res("after"))
        file("status").writeText("working")
        file("title").writeText("✳ Fixture")
        val server = Server(id = "busy", name = "B", host = "127.0.0.1", port = 1, user = "u", herdrPath = file("herdr").path)
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, Shell())
        client.bangReadPauseMs = 0
        field("herdr").set(vm, client)
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(pane))
        vm.screen = Screen.Agent(pane.id)
    }

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
        dir.deleteRecursively()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any) { (field("$name\$delegate").get(vm) as MutableState<Any>).value = value }

    private fun execute(text: String): Boolean {
        var taken = false
        runTypedBangCommand(vm, pane, text) { taken = true }
        settle(1_500)
        return taken
    }

    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
    }

    private fun queuePass(passes: Int = 2) = repeat(passes) {
        state("link", Link.CONNECTED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_100))
        settle(1_500)
    }

    @Test fun aCommandThatRunsLeavesADeliveredReceipt() {
        phase("idle", res("idle").midTurn())
        file("title").writeText("◑ Fixture")
        assertTrue(execute("! echo bg-bang"))
        assertEquals(writes().toString(), 0, writes().size)
        val row = vm.queued.single()
        assertEquals("! echo bg-bang", row.text)
        assertTrue("a live command row is not repeated in history", vm.deliveryHistoryShown("busy", "p1").isEmpty())

        phase("idle", res("idle"))
        file("status").writeText("done")
        file("title").writeText("✳ Fixture")
        queuePass(6)
        assertTrue("queued=${vm.queued}", vm.queued.isEmpty())
        assertEquals(listOf("run|echo bg-bang"), writes())
        val shown = vm.deliveryHistoryShown("busy", "p1")
        assertEquals(listOf("Delivered"), shown.map { it.label })
        assertEquals(row.id, shown.single().id)
    }

    private companion object {
        /** `pane get`, `pane read`, `pane list` and the two writes; "@@" in a screen is a timer that moves on every read. */
        val FAKE_HERDR = """
            #!/usr/bin/python3
            import json, os, sys
            d = os.environ['FAKE']
            def get(n, default=''):
                try: return open(os.path.join(d, n), encoding='utf-8').read()
                except OSError: return default
            def put(n, v): open(os.path.join(d, n), 'w', encoding='utf-8').write(v)
            a = sys.argv[1:]
            pane = {"pane_id": "p1", "workspace_id": "w1", "tab_id": "tab", "agent": "claude", "agent_status": get('status'),
                    "agent_session": {"kind": "id", "agent": "claude", "value": "session-1"}, "cwd": "/fixture", "terminal_id": "terminal-1",
                    "terminal_title": get('title'), "scroll": {"offset_from_bottom": 0}}
            phase = get('phase', 'idle')
            if a[:2] == ['pane', 'get']: print(json.dumps({"result": {"pane": pane}}))
            elif a[:2] == ['pane', 'list']: print(json.dumps({"result": {"panes": [pane]}}))
            elif a[:2] == ['tab', 'list']: print(json.dumps({"result": {"tabs": []}}))
            elif a[:2] == ['pane', 'read']:
                n = int(get('tick', '10')) + 1
                put('tick', str(n))
                sys.stdout.write(get(phase + '.ansi').replace('@@', str(n)))
            elif a[:2] == ['agent', 'prompt']:
                open(os.path.join(d, 'log'), 'a', encoding='utf-8').write('prompt|' + a[3] + '\n')
                print('{}')
            elif a[:2] in (['pane', 'send-text'], ['pane', 'run']):
                open(os.path.join(d, 'log'), 'a', encoding='utf-8').write(a[1] + '|' + a[3] + '\n')
                put('phase', 'bang' if a[1] == 'send-text' else 'after')
                if a[1] == 'run' and get('repeat'): put('after.ansi', '! ' + a[3] + '\n' + get('idle.ansi').split('\n', 1)[1])
            else: sys.exit(9)
        """.trimIndent()
    }
}
