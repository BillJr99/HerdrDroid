package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.7 (hd237-advice-approvals, step 1): every queue request kind through the app's own notice.
 * Each row is one kind; the test runs it and records asked or the reason it is left out.
 * Per-agent approval captures join this table once inventoried (plan-muse.md).
 */
class AdviceApprovalsTable237Test {
    private val target = Pane("p1", "t1", "w", "claude", Status.IDLE, "", "/work", tabLabel = "lead")
    private fun row(
        id: String, command: String = "ls /work", cut: Boolean = false, masked: Boolean = false,
        pane: String = "worker", tab: String = "t2", reason: String = "Show folder", summary: String = "List it",
    ) = AskRow(
        "server", "Server",
        AskItem(id, id.repeat(32), 1L, 0L, pane, tab, "other", "", "/work",
            command, cut, summary, reason, Undo.YES, masked), 0,
    )

    private fun asked(vararg rows: AskRow): Set<String> =
        requestNotice(target, rows.toList())?.keys.orEmpty()

    @Test fun `a normal request is asked`() {
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), asked(row("q1")))
    }

    @Test fun `a blank command is left out`() {
        assertTrue(asked(row("q1", command = "   ")).isEmpty())
        assertNull(requestNotice(target, listOf(row("q1", command = ""))))
    }

    @Test fun `a duplicate id is asked once`() {
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), asked(row("q1"), row("q1", command = "ls /tmp")))
    }

    @Test fun `a command over 8192 characters is sent cut`() {
        // Step 2 gap 3: send its start with cut true instead of dropping it silently.
        val long = "x".repeat(9000)
        val batch = checkNotNull(requestNotice(target, listOf(row("q1", command = long))))
        assertEquals(setOf("server|q1|" + "q1".repeat(32)), batch.keys)
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is set", "\"cut\":true" in line.replace(" ", ""))
        assertTrue("start is sent", long.take(100) in line)
        assertTrue("whole text is not sent", long !in line)
    }

    @Test fun `a masked command is replaced`() {
        // Step 2 gap 2: ask with "the command is masked", never the text.
        val batch = requestNotice(target, listOf(row("q1", command = "deploy --token s3cret", masked = true)))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("masked command replaced", "the command is masked" in line)
        assertTrue("secret never reaches the notice", "s3cret" !in line)
    }

    @Test fun `a secret word in the command is replaced`() {
        // Step 2 gap 2: same rule as masked, both sides.
        val batch = requestNotice(target, listOf(row("q1", command = "login --password hunter2")))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("secret command replaced", "the command is masked" in line)
        assertTrue("secret never reaches the notice", "hunter2" !in line)
    }

    @Test fun `a cut row keeps its flag`() {
        val batch = requestNotice(target, listOf(row("q1", cut = true)))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is sent", "\"cut\":true" in line.replace(" ", ""))
    }

    @Test fun `the coordinator's own request is marked`() {
        val batch = requestNotice(target, listOf(row("q1", pane = "p1")))
        val line = checkNotNull(batch).notice.lines().single { it.startsWith("{") }
        assertTrue("own request is marked", "This is your own request" in line)
    }

    private val agents = mapOf(
        "agy" to "screens/agy/sim/approval.ansi",
        "claude" to "screens/claude/sim/approval.ansi",
        "codex" to "screens/codex/sim/approval.ansi",
        "copilot" to "screens/copilot/sim/approval.ansi",
        "grok" to "screens/grok/sim/approval.ansi",
        "hermes" to "screens/hermes/sim/sim-approval.ansi",
        "junie" to "screens/junie/sim/approval.ansi",
        "kiro" to "screens/kiro/sim/approval.ansi",
        "omp" to "screens/omp/sim/approval.ansi",
        "opencode" to "screens/opencode/sim/permission.ansi",
        "pi" to "screens/pi/sim/approval.ansi",
        "vibe" to "screens/vibe/sim/approval.ansi",
    )

    private fun paneFor(agent: String) =
        Pane("p1", "t1", "w", agent, Status.NEEDS_YOU, "", "/work", tabLabel = "worker")

    @Test fun `every agent approval capture is asked or names its drop`() {
        val asked = mutableListOf<String>()
        val dropped = mutableListOf<String>()
        for ((agent, path) in agents) {
            val text = javaClass.getResource("/$path")?.readText() ?: error("missing $path")
            val prompt = detectPrompt(forPhone(text), true, agent)
            val got = prompt?.let { adviceForPrompt("server", paneFor(agent), it) }.orEmpty()
            if (prompt != null && got.isNotEmpty()) asked += agent
            else dropped += "$agent (prompt=${prompt != null}, asked=${got.size})"
        }
        assertTrue("asked: $asked; dropped (step 2 gaps): $dropped", dropped.isEmpty())
    }
}
