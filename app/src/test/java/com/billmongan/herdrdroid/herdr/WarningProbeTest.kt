package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WarningProbeTest {
    private class Wire(val state: String = "starting") : Herdr.Commands {
        override var connection = Any()
        var card = ""
        var owner = "warning-probe"
        var screen = "›\n  GPT default · /project\n  ← for agents · ? for shortcuts  ⚠ 1 warning · f2 to view"
        val keys = mutableListOf<String>()
        private val initial = screen
        var split = false
        var closes = 0
        var afterOpen: () -> Unit = {}
        private val ids = """"label":"codex-tmp1","tab":"w2:t2","pane":"w2:p2""""
        private fun ok(text: String) = ExecResult(0, text, "")
        override suspend fun bulk(command: String): ExecResult = error("Unexpected bulk read")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            assertTrue(connection === expectedConnection)
            if ("'read' 'w2:p2'" in command) return ok(screen)
            fun pane(id: Int, tab: Int) = """{"pane_id":"w2:p$id","tab_id":"w2:t$tab","workspace_id":"w2",
                "agent":"codex","agent_status":"idle","terminal_id":"term$id","scroll":{"offset_from_bottom":0},
                "label":"codex-tmp1"}"""
            if ("'pane' 'get' 'w2:p2'" in command) return ok("""{"result":{"pane":${pane(2, 2)}}}""")
            if ("'send-keys' 'w2:p2'" in command) {
                val key = command.substringAfterLast(" ").trim('\'')
                keys.add(key)
                screen = when (key) {
                    "f2" -> "Warnings · 1 of 1 · Warning\n\n  Startup warning\n\n  k keep & next · esc dismiss & close"
                    "k" -> initial
                    else -> error("Unexpected key")
                }
                return ok("")
            }
            assertTrue("'pane' 'list'" in command)
            val rows = mutableListOf(pane(1, 1).replace("codex-tmp1", "codex"))
            if (card.isNotEmpty()) rows.add(pane(2, 2))
            if (split) rows.add(pane(3, 2))
            return ok("""{"result":{"panes":[${rows.joinToString()}]}}""")
        }

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            assertTrue(connection === expectedConnection)
            return when {
                "open --agent 'codex'" in command -> {
                    assertTrue("--workspace 'w2'" in command)
                    assertTrue("--owner 'warning-probe'" in command)
                    card = command.substringAfter("--card '").substringBefore("'")
                    afterOpen()
                    if (state == "failed") ExecResult(5, """{"ok":false,"state":"failed","phase":"ready",$ids}""", "")
                    else ok("""{"ok":true,"state":"$state",$ids}""")
                }
                " - status" in command -> ok("""{"ok":true,"tmp":[{$ids,"owner":"$owner","card":"$card","live":true}]}""")
                "close --tab 'w2:t2' --label 'codex-tmp1'" in command -> {
                    closes++
                    ok("""{"ok":true,"state":"closed",$ids}""")
                }
                else -> error("Unexpected write")
            }
        }

        suspend fun read(current: () -> Boolean = { true }): PaneWarningResult {
            val ssh = HerdrSsh("fixture", 1, "fake", Credentials(null, null), null, { null })
            val original = Pane("w2:p1", "w2:t1", "w2", "codex", Status.WORKING, "", "", terminalId = "term1")
            return Herdr(ssh, "herdr", Backend.TUI, null, this).readWarningProbe(original, connection, byteArrayOf(), current)
        }
    }

    @Test fun readsAndKeepsOnlyInTheNewPane() = runBlocking {
        val wire = Wire("ready")
        assertEquals(PaneWarningResult.Ready(listOf("Startup warning")), wire.read())
        assertEquals(listOf("f2", "k"), wire.keys)
        assertEquals(1, wire.closes)
    }

    @Test fun noStartupWarningNeedsNoKeysAndStillCloses() = runBlocking {
        val wire = Wire("ready")
        wire.screen = wire.screen.substringBefore("⚠").trimEnd()
        assertEquals(PaneWarningResult.Ready(emptyList()), wire.read())
        assertTrue(wire.keys.isEmpty())
        assertEquals(1, wire.closes)
    }

    @Test fun lostLaunchReplyClosesOnlyTheNewRegisteredEmptyTab() = runBlocking {
        val wire = Wire("unknown")
        assertTrue(wire.read() is PaneWarningResult.Unavailable)
        assertEquals(1, wire.closes)
        assertTrue(wire.keys.isEmpty())
        val other = Wire("unknown").apply { owner = "other" }
        assertTrue(other.read() is PaneWarningResult.Unavailable)
        assertEquals(0, other.closes)
    }

    @Test fun cleansUpStartingAndFailedLaunches() = runBlocking {
        for (state in listOf("starting", "failed")) {
            val wire = Wire(state)
            if (state == "failed") wire.screen = "user@host:~$ "
            assertTrue(wire.read() is PaneWarningResult.Unavailable)
            assertEquals(1, wire.closes)
        }
    }

    @Test fun leavesDraftSplitAndForeignRegistryRowsAlone() = runBlocking {
        for (wire in listOf(Wire().apply { screen = "› my draft\n  GPT default · /project" },
            Wire().apply { split = true }, Wire().apply { owner = "other" })) {
            assertTrue(wire.read() is PaneWarningResult.Unavailable)
            assertEquals(0, wire.closes)
        }
    }

    @Test fun cancellationStillClosesOwnedPane() = runBlocking {
        val wire = Wire("ready")
        val failure = runCatching { wire.read { if (wire.card.isNotEmpty()) throw CancellationException() else true } }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, wire.closes)
    }

    @Test fun neverClosesAcrossReconnectOrOpensForStaleSelection() = runBlocking {
        val wire = Wire()
        assertTrue(wire.read { false } is PaneWarningResult.Unavailable)
        assertEquals("", wire.card)
        wire.afterOpen = { wire.connection = Any() }
        assertTrue(wire.read() is PaneWarningResult.Unavailable)
        assertEquals(0, wire.closes)
    }
}
