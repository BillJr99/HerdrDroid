package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (the user, 2026-12-04: Vibe's sends and its model picker "couldn't verify"): herdr refuses `agent
 * prompt` for Vibe ("agent_not_ready", seen live on Vibe 3.2.1), so a menu command, a bound send or a
 * message to Vibe goes in one command that types it with `pane run` only after that refusal. Screens are
 * live captures from a throwaway pane.
 */
@RunWith(AndroidJUnit4::class)
class VibeSendModels2215VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-v", name = "FixtureV", host = "127.0.0.1", port = 1, user = "fixv", herdrPath = "/fixture/herdr")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private fun live(agent: String, name: String) = res("/screens/$agent/live-2026-12-04-2215/$name.ansi")
    private fun pane(agent: String) = Pane("w1:p1", "w1:t1", "w1", agent, Status.IDLE, "", "/fixture", terminalId = "t1")

    @Test fun vibesModelCommandIsTypedWhenHerdrDoesNotRunVibe() {
        val fake = Fake("vibe", live("vibe", "vibe-idle-empty"))
        open(fake, "vibe")
        vm.runCommand("w1:p1", "/model")
        settle(6)
        val w = fake.writes()
        assertEquals(w.toString(), 1, w.size)
        // One command: herdr's prompt first; only its "agent_not_ready" refusal types the same text.
        assertTrue(w.single(), "'agent' 'prompt' 'w1:p1' '/model'" in w.single())
        assertTrue(w.single(), "agent_not_ready" in w.single())
        assertTrue(w.single(), "'pane' 'run' 'w1:p1' '/model'" in w.single())
        assertTrue(w.single().indexOf("'agent' 'prompt'") < w.single().indexOf("'pane' 'run'"))
        assertNull(vm.error, vm.error)
    }

    @Test fun aDraftInVibesBoxStopsTheModelCommand() {
        val fake = Fake("vibe", live("vibe", "vibe-draft-short"))
        open(fake, "vibe")
        vm.runCommand("w1:p1", "/model")
        settle(6)
        // Nothing is typed over the draft. 2.2.15 no-refusals: the command is held (not turned away) and waits
        // for the box to clear, through every guard again.
        assertEquals(emptyList<String>(), fake.writes())
        assertTrue(vm.menuActionWaiting("w1:p1"))
        assertTrue(vm.menuWaitWhy("w1:p1").orEmpty(), vm.menuWaitWhy("w1:p1").orEmpty().startsWith("Waits because"))
    }

    @Test fun otherAgentsKeepHerdrsPromptAlone() {
        val fake = Fake("kiro", live("kiro", "kiro-idle"))
        open(fake, "kiro")
        vm.runCommand("w1:p1", "/model")
        settle(6)
        val w = fake.writes()
        assertEquals(w.toString(), 1, w.size)
        assertTrue(w.single(), "'agent' 'prompt' 'w1:p1' '/model'" in w.single())
        assertFalse(w.single(), "'pane' 'run'" in w.single())
    }

    @Test fun aBoundSendToVibeUsesTheSameTypedFallbackBehindTheOccupantCheck() = runBlocking {
        val fake = Fake("vibe", live("vibe", "vibe-idle-empty"))
        fake.client.sendMessage(pane("vibe"), "hello there", expectedConnection = fake.connection, occupant = "digest", clearBashMode = false)
        val w = fake.commands.filter { "'agent' 'prompt'" in it }
        assertEquals(w.toString(), 1, w.size)
        assertTrue(w.single(), "'pane' 'run' 'w1:p1' 'hello there'" in w.single())
        // The occupant check passes first, in the same command.
        assertTrue(w.single(), w.single().indexOf("'agent' 'prompt'") > 0)
    }

    @Test fun theTypedFallbackRunsOnlyAfterHerdrsAgentNotReady() {
        val dir = java.nio.file.Files.createTempDirectory("hd2215-fake-herdr").toFile()
        val log = java.io.File(dir, "ran.txt")
        val script = java.io.File(dir, "herdr")
        script.writeText("""#!/bin/bash
if [ "${'$'}1 ${'$'}2" = "agent prompt" ]; then
  case "${'$'}MODE" in
    ok) echo '{"result":"ok"}'; exit 0;;
    notready) echo '{"error":{"code":"agent_not_ready","message":"agent w1:p1 is not an active named agent"}}'; exit 1;;
    blocked) echo '{"error":{"code":"agent_blocked","message":"blocked"}}'; exit 1;;
  esac
fi
printf '%s\n' "${'$'}*" >> ${log.absolutePath}
""")
        script.setExecutable(true)
        val h = Herdr(HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null }), script.absolutePath, Backend.TUI, null, null)
        val cmd = h.agentPromptOrTyped("w1:p1", "it's /model")
        fun run(mode: String): Int {
            val p = ProcessBuilder("bash", "-c", "true && $cmd").also { it.environment()["MODE"] = mode }.redirectErrorStream(true).start()
            p.inputStream.readBytes(); return p.waitFor()
        }
        assertEquals(0, run("ok"))
        assertFalse(log.exists())
        assertEquals(0, run("notready"))
        assertEquals("pane run w1:p1 it's /model", log.readText().trim())
        assertEquals(1, run("blocked"))
        assertEquals(1, log.readLines().size)
        dir.deleteRecursively()
    }

    private fun open(fake: Fake, agent: String) {
        field(vm, "herdr").set(vm, fake.client)
        state(vm, "servers", listOf(server))
        state(vm, "current", server)
        state(vm, "link", Link.CONNECTED)
        state(vm, "panes", listOf(pane(agent)))
        idle()
    }

    private fun settle(n: Int) {
        repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300)); idle() }
    }

    private fun idle() {
        repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    private class Fake(agent: String, @Volatile var screen: String) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"$agent","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun writes() = commands.filter { "'agent' 'prompt'" in it || "'send-text'" in it || "'send-keys'" in it || "'pane' 'run'" in it }

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        private fun lines(command: String) = Regex("""'--lines' '(\d+)'""").find(command)?.groupValues?.get(1)?.toInt() ?: 200

        private fun answer(command: String): ExecResult {
            commands += command
            return when {
                "'agent' 'prompt'" in command || "'pane' 'run'" in command || "'send-text'" in command || "'send-keys'" in command -> ok("")
                "'pane' 'list'" in command -> ok("""{"result":{"panes":[$paneJson]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"agent"}]}}""")
                "'pane' 'get' 'w1:p1'" in command -> ok("""{"result":{"pane":$paneJson}}""")
                "'--source' 'recent'" in command -> ok(screen.lines().takeLast(lines(command)).joinToString("\n"))
                "'--source' 'visible'" in command -> ok(screen)
                else -> ExecResult(1, "", "not in the fake: $command")
            }
        }
        private fun ok(out: String) = ExecResult(0, out, "")
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
