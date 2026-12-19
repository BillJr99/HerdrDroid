package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.20: a command never goes behind text that someone types at the computer, in every agent's shell mode. */
class BangOwn2220Test {
    private val rule = "─".repeat(60)
    private fun claude(box: String) = "earlier output\n\n$rule\n$box\n$rule\n  ? for shortcuts"
    private fun res(agent: String, name: String) =
        checkNotNull(javaClass.getResource("/screens/$agent/run-as-command-2219/$name.ansi")) { "$agent $name" }.readText()

    /** Each read shows the next of [screens] (the last one stays); each write answers with the next of [exits], else 0. */
    private class Seam(private val agent: String, screens: List<String>, exits: List<Int> = emptyList()) : Herdr.Commands {
        private val left = ArrayDeque(screens)
        private val codes = ArrayDeque(exits)
        override val connection: Any = Any()
        val writes = mutableListOf<String>()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = when {
            "'pane' 'get'" in command -> ExecResult(0, """{"result":{"pane":{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"$agent","agent_status":"idle","cwd":"/work",
                "terminal_id":"term-1","agent_session":{"kind":"id","agent":"$agent","value":"s1"},"scroll":{"offset_from_bottom":0}}}}""", "")
            "'pane' 'read'" in command -> ExecResult(0, if (left.size > 1) left.removeFirst() else left.first(), "")
            else -> { writes += command; ExecResult(codes.removeFirstOrNull() ?: 0, "", "") }
        }
        fun typed() = writes.filter { "'pane' 'run'" in it }
    }

    private fun send(seam: Seam, agent: String) = runBlocking {
        Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, seam).also { it.bangReadPauseMs = 0 }
            .submitBangCommand(Pane("p1", "t1", "w1", agent, Status.IDLE, "", "/work", scrollOffset = 0, terminalId = "term-1", sessionId = "s1"),
                "! make test", seam.connection) { true }
    }

    /** [screen] in its shell mode, with [text] typed there. */
    private fun withText(agent: String, screen: String, text: String): String {
        val rows = screen.split('\n').toMutableList()
        fun plain(i: Int) = stripAnsi(rows[i]).trim().trim('│', '┃').trim()
        if (agent == "opencode") {
            val mode = rows.indices.last { plain(it) == "Shell" }
            rows[mode - 2] = "  ┃  $text"
        } else rows[rows.indices.last { plain(it) == "!" }] = if (agent == "grok") "  │ ! $text   │" else "! $text"
        return rows.joinToString("\n")
    }

    @Test fun aBangTypedAtTheComputerIsNotTakenOver() {
        // The "!" was there before the command. The computer's check refuses (3), because more was typed meanwhile.
        val seam = Seam("claude", listOf(claude("! "), claude("! rm -rf bu")), listOf(3))
        assertEquals(Herdr.BangSend.DRAFT, send(seam, "claude"))
        assertEquals(emptyList<String>(), seam.writes)
    }

    @Test fun textTypedBehindTheAppsBangStopsTheCommandInEveryAgent() {
        val wrong = listOf("claude", "codex", "grok", "agy", "muse", "opencode").mapNotNull { agent ->
            val seam = Seam(agent, listOf(res(agent, "idle"), withText(agent, res(agent, "bang"), "rm -rf bu")))
            val result = send(seam, agent)
            "$agent: $result ${seam.typed().size}".takeIf { seam.typed().isNotEmpty() || result != Herdr.BangSend.DRAFT }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The first check at the computer refuses, and the next read shows what was typed since. */
    @Test fun textTypedBetweenTheReadAndTheCheckStopsTheCommand() {
        for (agent in listOf("claude", "codex", "grok", "agy", "muse", "opencode")) {
            val seam = Seam(agent, listOf(res(agent, "idle"), res(agent, "bang"), withText(agent, res(agent, "bang"), "rm -rf bu")), listOf(0, 3))
            val result = send(seam, agent)
            assertTrue("$agent: $result ${seam.typed()}", seam.typed().size == 1 && result == Herdr.BangSend.DRAFT)
        }
    }

    @Test fun everyFormOfClaudesSpinnerIsATurn() {
        fun screen(vararg above: String) = above.joinToString("\n") + "\n\n$rule\n❯ \n$rule\n  ? for shortcuts"
        for (row in listOf("✶ Crafting… (11s · ↓ 166 tokens)", "✻ Crafting… (thinking)", "✽ Crafting…", "· Crafting… (esc to interrupt)"))
            assertTrue(row, claudeBusy(screen("● Working on it.", "", row)))
        val tasks = (1..14).map { "  ◻ task $it" }.toTypedArray()
        assertTrue("a task list under it", claudeBusy(screen("● Working on it.", "", "✻ Crafting… (thinking)", *tasks)))
        assertTrue("a message queued under it", claudeBusy(screen("● Working on it.", "", "✻ Crafting… (thinking)", "", "❯ and then run the tests")))
        assertTrue("a turn that ended", !claudeBusy(screen("● Done.", "  * Loading… (see the log)", "", "✻ Crafted for 11s")))
        assertTrue("an older turn's row", !claudeBusy(screen("✻ Crafting… (thinking)", "● Done.", "")))
    }
}
