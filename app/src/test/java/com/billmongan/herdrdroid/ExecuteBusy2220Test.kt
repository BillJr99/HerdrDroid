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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * 2.2.20 ("The blue execute button still doesn't work it thinks the pane is busy"). herdr reports Claude Code as
 * working while its background agents run, though the turn is over and the input box is free, and the list of those
 * agents ticks every second. The screens are from Claude Code 2.1.352 with one background agent, and the app's own
 * checks run for real against a stand-in herdr whose timer moves on every read.
 */
@RunWith(RobolectricTestRunner::class)
class ExecuteBusy2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val dir: File = kotlin.io.path.createTempDirectory("execute-busy").toFile()
    private val vm by lazy { AppViewModel(ApplicationProvider.getApplicationContext<Application>()) }

    private fun res(name: String) = checkNotNull(javaClass.getResource("/screens/claude/background-agent-2.1.352/$name.ansi")) { name }.readText()
        .replace(Regex("""\d+s · ↓"""), "@@s · ↓")
    /** The same screen while a turn runs: Claude's spinner above the box and the interrupt hint under it. */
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

    private val pane = Pane("p1", "tab", "w1", "claude", Status.WORKING, "", "/fixture", scrollOffset = 0, sessionId = "session-1", terminalId = "terminal-1")

    @Before fun open() {
        assumeTrue("needs python3", File("/usr/bin/python3").canExecute())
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
    /** Real time for the stand-in's processes, virtual time below the queue's own 3 s check. */
    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
    }
    private fun queuePass(passes: Int = 2) = repeat(passes) {
        state("link", Link.CONNECTED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3_100))
        settle(1_500)
    }

    @Test fun executeRunsWhileOnlyBackgroundAgentsRun() {
        assertTrue(execute("! echo bg-bang; date +%T"))
        assertEquals("notice=${vm.notice} queued=${vm.queued}", listOf("send-text|!", "run|echo bg-bang; date +%T"), writes())
        assertTrue(vm.queued.isEmpty())
        assertNull("no toast", vm.notice)
    }

    @Test fun aRunningTurnQueuesSilentlyAndRunsOnceWhenItEnds() {
        phase("idle", res("idle").midTurn())
        file("title").writeText("◑ Fixture")
        assertTrue("the message box is freed", execute("! echo bg-bang; date +%T"))
        assertEquals(writes().toString(), 0, writes().size)
        assertNull("no toast", vm.notice)
        val row = vm.queued.single()
        assertEquals("! echo bg-bang; date +%T", row.text)
        assertNull("no warning on the row", row.note)
        queuePass(1)
        assertEquals("still working", 0, writes().size)
        phase("idle", res("idle"))
        file("status").writeText("done")
        file("title").writeText("✳ Fixture")
        queuePass(5)
        assertEquals(listOf("send-text|!", "run|echo bg-bang; date +%T"), writes())
        assertTrue(vm.queued.isEmpty())
        assertNull(vm.notice)
    }

    @Test fun sendImmediatelyTypesItIntoAWorkingClaude() {
        phase("idle", res("idle").midTurn())
        phase("bang", res("bang").midTurn())
        phase("after", res("after").midTurn())
        file("title").writeText("◑ Fixture")
        execute("! echo bg-bang; date +%T")
        assertEquals(0, writes().size)
        vm.sendQueuedNow(vm.queued.single())
        settle(1_500)
        assertEquals("queued=${vm.queued}", listOf("send-text|!", "run|echo bg-bang; date +%T"), writes())
        assertTrue(vm.queued.isEmpty())
    }

    @Test fun anOpenDialogStillStopsTheTyping() {
        val dialog = "● Bash(make clean)\n\n" + "─".repeat(100) + "\n Bash command\n\n   make clean\n   Clean the build\n\n Do you want to proceed?\n ❯ 1. Yes\n   2. No\n\n Esc to cancel · Tab to amend"
        for (status in listOf("working", "blocked")) {
            phase("idle", dialog)
            file("status").writeText(status)
            execute("! ls")
            queuePass(1)
            assertEquals("$status: ${writes()}", 0, writes().size)
            vm.queued.toList().forEach { vm.cancelQueued(it) }
        }
    }

    @Test fun textInTheBoxStopsTheTypingAndStaysUntouched() {
        val box = res("idle").split('\n').toMutableList()
        val i = box.indexOfLast { it.contains("❯") }
        box[i] = "❯ half a message"
        phase("idle", box.joinToString("\n"))
        execute("! ls")
        assertEquals(writes().toString(), 0, writes().size)
        assertNull(vm.notice)
        assertEquals("! ls", vm.queued.single().text)
    }

    @Test fun twoCommandsGoInOrderAndEachOnce() {
        phase("idle", res("idle").midTurn())
        file("title").writeText("◑ Fixture")
        execute("! echo bg-bang one")
        execute("! echo bg-bang two")
        assertEquals(listOf("! echo bg-bang one", "! echo bg-bang two"), vm.queued.map { it.text })
        phase("idle", res("idle"))
        file("title").writeText("✳ Fixture")
        file("repeat").writeText("1")
        queuePass(10)
        assertEquals(listOf("run|echo bg-bang one", "run|echo bg-bang two"), writes().filter { it.startsWith("run") })
    }

    private fun prompts() = writes().filter { it.startsWith("prompt|") }

    /** The list says "working", and the title's idle mark that the turn is over: a message goes like a command. */
    @Test fun aMessageGoesWhileOnlyBackgroundAgentsRun() {
        assertTrue(vm.enqueue("p1", "please go on"))
        queuePass(3)
        assertEquals("queued=${vm.queued}", listOf("prompt|please go on"), prompts())
        assertTrue(vm.queued.isEmpty())
    }

    /** A menu action too: by the title's idle mark, and without one by the screen. */
    @Test fun aMenuActionGoesWhileOnlyBackgroundAgentsRun() {
        state("panes", listOf(pane.copy(backgroundBusy = true)))
        vm.runCommand("p1", "/model sonnet")
        settle(1_500)
        assertEquals("waits=${vm.menuWaitWhy("p1")}", listOf("prompt|/model sonnet"), prompts())
        // The first change is checked on the screen for a moment before the next one goes.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); settle(500)
        file("title").writeText("Fixture")
        state("panes", listOf(pane)); state("paneTextPane", "p1"); state("paneText", res("idle").replace("@@", "11"))
        vm.runCommand("p1", "/model opus")
        settle(1_500)
        assertEquals("waits=${vm.menuWaitWhy("p1")}", listOf("prompt|/model sonnet", "prompt|/model opus"), prompts())
    }

    /** The title can be late: a turn on the fresh screen holds the menu action. */
    @Test fun aMenuActionWaitsForARunningTurn() {
        phase("idle", res("idle").midTurn())
        state("panes", listOf(pane.copy(backgroundBusy = true)))
        vm.newSession("p1")
        settle(1_500)
        assertEquals(0, writes().size)
        assertTrue(vm.menuActionWaiting("p1"))
    }

    /** With its chat closed, a waiting command still goes, and so does the message behind it. */
    @Test fun aQueuedCommandGoesWithoutItsChatOpen() {
        phase("idle", res("idle").midTurn())
        file("title").writeText("◑ Fixture")
        execute("! echo bg-bang; date +%T")
        assertTrue(vm.enqueue("p1", "last"))
        vm.screen = Screen.Home
        queuePass(1)
        assertEquals(0, writes().size)
        phase("idle", res("idle"))
        file("title").writeText("✳ Fixture")
        queuePass(10)
        assertEquals(listOf("send-text|!", "run|echo bg-bang; date +%T", "prompt|last"), writes())
    }

    /** Only a menu action is judged by the screen: a relayed, spoken or captured message keeps herdr's own status. */
    @Test fun onlyAMenuActionIsJudgedByTheScreen() = kotlinx.coroutines.runBlocking {
        val h = field("herdr").get(vm) as Herdr
        val target = com.billmongan.herdrdroid.herdr.Occupant.of(pane)
        var screen = res("idle")
        val sent = mutableListOf<String>()
        val port = object : com.billmongan.herdrdroid.herdr.LocalPromptSend.Port {
            override suspend fun pane(id: String) = h.panes().single { it.id == id }
            override suspend fun viewport(id: String) = screen
            override fun blocked(fresh: Pane, viewport: String) = false
            override suspend fun send(fresh: Pane, text: String, permit: com.billmongan.herdrdroid.herdr.WritePermit) {
                h.sendPermitted(fresh, text, checkNotNull(h.connectionIdentity), permit); sent += text
            }
        }
        for (title in listOf("✳ Fixture", "Fixture")) {
            file("title").writeText(title)
            assertEquals(title, com.billmongan.herdrdroid.herdr.LocalPromptSend.Outcome.SENT, vm.localPromptSend.send("busy", target, "note $title", { true }, port, byScreen = true).outcome)
        }
        assertEquals(com.billmongan.herdrdroid.herdr.LocalPromptSend.Outcome.REFUSED, vm.localPromptSend.send("busy", target, "no", { true }, port).outcome)
        assertEquals(listOf("note ✳ Fixture", "note Fixture"), sent)
        screen = res("idle").midTurn()
        assertEquals(com.billmongan.herdrdroid.herdr.LocalPromptSend.Outcome.REFUSED, vm.localPromptSend.send("busy", target, "no", { true }, port, byScreen = true).outcome)
    }

    /** Behind an empty "!" the shell would run it. */
    @Test fun aMenuActionIsNeverTypedIntoTheShellMode() {
        phase("idle", res("bang"))
        for (status in listOf("idle", "working")) {
            file("status").writeText(status)
            state("panes", listOf(pane.copy(status = if (status == "idle") Status.IDLE else Status.WORKING, backgroundBusy = status == "working")))
            vm.runCommand("p1", "/model sonnet")
            settle(1_500)
            assertEquals(status, emptyList<String>(), writes())
        }
    }

    /** No idle mark in the title: the screen on the phone shows the free box, for a message and a command alike. */
    @Test fun theScreenDecidesForMessagesAndCommandsAlike() {
        file("title").writeText("Fixture")
        fun shown(text: String) { state("paneTextPane", "p1"); state("paneText", text.replace("@@", "11")) }
        shown(res("idle").midTurn())
        assertTrue("a turn runs", vm.sendWaits(pane))
        shown(res("idle"))
        assertTrue("free", !vm.sendWaits(pane))
        assertTrue(execute("! echo bg-bang; date +%T"))
        assertEquals(listOf("send-text|!", "run|echo bg-bang; date +%T"), writes())
        file("phase").writeText("idle")
        queuePass(1)
        shown(res("idle"))
        assertTrue(vm.enqueue("p1", "and the next"))
        repeat(3) { shown(res("idle")); queuePass(1) }
        assertEquals("queued=${vm.queued}", listOf("prompt|and the next"), prompts())
    }

    /** One queue: a command that waits holds the message written after it, and goes behind the one before it. */
    @Test fun messagesAndCommandsKeepTheirOrder() {
        phase("idle", res("idle").midTurn())
        file("title").writeText("◑ Fixture")
        assertTrue(vm.enqueue("p1", "first"))
        execute("! echo bg-bang; date +%T")
        assertTrue(vm.enqueue("p1", "last"))
        queuePass(1)
        assertEquals(0, writes().size)
        phase("idle", res("idle"))
        file("title").writeText("✳ Fixture")
        queuePass(12)
        assertEquals(listOf("prompt|first", "send-text|!", "run|echo bg-bang; date +%T", "prompt|last"), writes())
        assertTrue(vm.queued.isEmpty())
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
