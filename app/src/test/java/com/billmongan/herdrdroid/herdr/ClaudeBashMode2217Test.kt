package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: a Claude composer in "!" (bash) mode, and a helper's view refusing a command send. */
class ClaudeBashMode2217Test {
    private val e = "\u001B"
    private fun box(row: String) = "  ╭──────────────────────────────────────────────╮\n  │ $row" + " ".repeat(40 - row.length) + "│\n  ╰──────────────────────────────────────────────╯"

    @Test fun aBangLeadIsBashMode() {
        assertTrue(claudeBashModeComposer(box("! ls")))
        assertTrue(claudeBashModeComposer(box("!")))
        assertTrue(claudeBashModeComposer("────────────────────────\n! ls\n────────────────────────"))
        assertTrue(claudeBashModeComposer("────────────────────────\n!\n────────────────────────"))
        val titled = "──────────────────────────── Sample Title ─\n! ls\n──────────────────────────────────────────"
        assertTrue("titled top rule bash mode must be detected", claudeBashModeComposer(titled))
        assertEquals("! ls", composerDraftOf(titled, "claude")?.text)
        val subagent = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        assertTrue("titled subagent-view bash mode must be detected", claudeBashModeComposer(subagent))
        assertEquals("bash-mode placeholder is not a typed draft", null, composerDraftOf(subagent, "claude"))
        assertEquals("plain-box bash placeholder is not a typed draft", null, composerDraftOf(box("! Message @helper…"), "claude"))
        assertFalse(claudeBashModeComposer(box("❯ ")))
        assertFalse(claudeBashModeComposer(box("❯ hello")))
    }

    @Test fun typedBangTextIsADraft() {
        val s = box("! ls")
        assertEquals("! ls", composerDraftOf(s, "claude")?.text)
        assertEquals("! ls", paneDraftOf(s, "claude")?.text)
        assertEquals(null, composerDraftOf(box("!"), "claude"))
    }

    /** 2.2.20: the box grows with the command, and a message typed behind it would run with it. */
    @Test fun aCommandOfManyRowsIsStillADraft() {
        val rule = "\u2500".repeat(24)
        for (n in listOf(2, 11, 12, 30)) {
            val s = "reply\n\n$rule\n! echo 1\n" + (2..n).joinToString("") { "  echo $it\n" } + "$rule\n  ! for shell mode"
            assertTrue("$n rows", claudeBashModeComposer(s))
            assertTrue("$n rows", composerDraftOf(s, "claude")?.text.orEmpty().startsWith("! echo 1"))
            assertFalse("$n rows", claudeEmptyBashMode("claude", s))
        }
        assertFalse("a long message is no command", claudeBashModeComposer("$rule\n\u276f one\n" + "  more\n".repeat(14) + "$rule\n"))
    }

    @Test fun theHelperViewRefusesACommand() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        assertNotNull(claudeSubagentView(screen))
        // submitBangCommand's helper-view refusal is a pure decision on the viewport.
        assertEquals(true, bangCommandRefusesHelperView(screen))
    }

    @Test fun theMainViewDoesNotRefuseACommand() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        assertEquals(false, bangCommandRefusesHelperView(screen))
    }

    @Test fun typedBangCommandMatchesSingleLineSupportedAgentOnly() {
        assertTrue(isTypedBangCommand("claude", "! ls"))
        assertTrue(isTypedBangCommand("claude", "  ! git status  "))
        assertFalse(isTypedBangCommand("claude", "hello"))
        assertFalse(isTypedBangCommand("claude", "!"))
        assertFalse(isTypedBangCommand("claude", "! "))
        assertFalse(isTypedBangCommand("claude", "! ls\npwd"))
        assertTrue(isTypedBangCommand("codex", "! ls"))
        assertTrue(isTypedBangCommand("codex", "!ls"))
        assertTrue(typedBangText("!ssh -t host") == "! ssh -t host")
        for (bad in listOf("!!ls", "!ls\npwd", "!\tls", "!ls\u200b", "!ls\n")) assertFalse(isTypedBangCommand("codex", bad))
        assertFalse(isTypedBangCommand("hermes", "! ls"))
    }

    private class Seam(viewport: String = "") : Herdr.Commands {
        private val sim = BangSim(viewport)
        override val connection: Any = Any()
        val writes = mutableListOf<String>()
        private val paneJson =
            """{"result":{"pane":{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"claude","agent_status":"idle","cwd":"/work","terminal_id":"term-1","agent_session":{"kind":"id","agent":"claude","value":"s1"},"scroll":{"offset_from_bottom":0}}}}"""

        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            command.contains("'pane' 'get' 'p1'") -> ExecResult(0, paneJson, "")
            command.contains("'pane' 'read' 'p1'") -> ExecResult(0, sim.screen, "")
            else -> {
                writes += command
                sim.write(command)
                ExecResult(0, "", "")
            }
        }
    }

    private val claudePane = Pane("p1", "t1", "w1", "claude", Status.IDLE, "", "/work", scrollOffset = 0, terminalId = "term-1", sessionId = "s1")

    private fun client(seam: Seam) = Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam)
        .also { it.bangReadPauseMs = 0 }

    @Test fun submitBangCommandRefusesHelperViewWithoutWriting() = runBlocking {
        val helperScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/subagent-view.txt")) { "fixture" }.readText()
        val helperSeam = Seam(helperScreen)
        val refused = client(helperSeam).submitBangCommand(claudePane, "! ls", helperSeam.connection, allowed = { true })
        assertEquals(Herdr.BangSend.HELPER_VIEW, refused)
        assertTrue("helper view must not send any write: ${helperSeam.writes}", helperSeam.writes.isEmpty())

        val mainScreen = checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/main-view.txt")) { "fixture" }.readText()
        val mainSeam = Seam(mainScreen)
        val sent = client(mainSeam).submitBangCommand(claudePane, "! ls", mainSeam.connection, allowed = { true })
        assertEquals(Herdr.BangSend.SENT, sent)
        // 2.2.19: "!" alone, then the command with Enter once the shell mode shows.
        assertEquals(2, mainSeam.writes.size)
        assertTrue(mainSeam.writes[0].contains("'pane' 'send-text' 'p1' '!'"))
        assertTrue(mainSeam.writes[1].contains("'pane' 'run' 'p1' 'ls'"))
    }

    @Test fun sendMessageClearsEmptyBashModeWithBackspaceFirst() = runBlocking {
        val seam = Seam()
        client(seam).sendMessage(claudePane, "hello", allowTerminalFallback = false, expectedConnection = seam.connection, clearBashMode = true)
        val cmd = seam.writes.single()
        assertTrue("expected backspace clear before prompt: $cmd", cmd.contains("'pane' 'send-keys' 'p1' 'backspace' && "))
        assertTrue(cmd.indexOf("backspace") < cmd.indexOf("'agent' 'prompt' 'p1' 'hello'"))

        val plainSeam = Seam()
        client(plainSeam).sendMessage(claudePane, "hello", allowTerminalFallback = false, expectedConnection = plainSeam.connection, clearBashMode = false)
        assertFalse("normal send must not prefix backspace", plainSeam.writes.single().contains("backspace"))
    }
}
