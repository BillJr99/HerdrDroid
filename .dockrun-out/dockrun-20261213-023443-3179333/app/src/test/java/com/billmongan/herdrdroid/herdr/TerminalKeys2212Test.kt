package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 2.2.12: the terminal view's arrow and Enter buttons reach the pane as real keys, never as typed text. */
class TerminalKeys2212Test {
    private val pane = Pane("w1:p2", "w1:t2", "w1", "omp", Status.NEEDS_YOU, "", "/fixture",
        sessionId = "session-a", terminalId = "terminal-a")
    private fun json(p: Pane) = """{"pane_id":"${p.id}","tab_id":"${p.tabId}","workspace_id":"${p.workspaceId}","agent":"${p.agent ?: "omp"}","cwd":"/fixture","terminal_id":"${p.terminalId}","agent_session":{"agent":"${p.agent ?: "omp"}","kind":"id","value":"${p.sessionId}"}}"""

    private inner class Remote(private val remotePane: Pane = pane) : Herdr.Commands {
        override var connection: Any = Any()
        val writes = mutableListOf<String>()
        val client = Herdr(HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null }),
            "/fixture/herdr", Backend.TUI, null, this)
        override suspend fun bulk(command: String): ExecResult = error(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.endsWith("'pane' 'list'")) return ExecResult(0, """{"result":{"panes":[${json(remotePane)}]}}""", "")
            if (command.contains("'pane' 'get'")) return ExecResult(0, """{"result":{"pane":${json(remotePane)}}}""", "")
            writes += command
            return ExecResult(0, OCCUPANT_PASSED_MARK, "")
        }
    }

    private fun sent(vararg keys: String): String {
        val remote = Remote()
        runBlocking { remote.client.sendTerminalKeys(pane, keys.toList(), remote.connection) { true } }
        return remote.writes.single()
    }

    @Test fun upAndDownAreSendKeysNotText() {
        assertTrue(sent("up").endsWith("'pane' 'send-keys' 'w1:p2' 'up'"))
        assertTrue(sent("down").endsWith("'pane' 'send-keys' 'w1:p2' 'down'"))
        assertFalse(sent("down").contains("send-text"))
    }

    @Test fun enterIsAKeyNotTypedText() {
        val c = sent("enter")
        assertTrue(c, c.endsWith("'pane' 'send-keys' 'w1:p2' 'enter'"))
        assertFalse(c.contains("send-text"))
    }

    @Test fun claudeTallAskArrowAndEnterButtonsUseSendKeysNotSendText() {
        val claudePane = pane.copy(agent = "claude")
        val remote = Remote(claudePane)
        for (key in listOf("down", "up", "enter")) {
            remote.writes.clear()
            runBlocking { remote.client.sendTerminalKeys(claudePane, listOf(key), remote.connection) { true } }
            val cmd = remote.writes.single()
            assertTrue(cmd, cmd.endsWith("'pane' 'send-keys' 'w1:p2' '$key'"))
            assertFalse(cmd.contains("send-text"))
        }
    }
}
