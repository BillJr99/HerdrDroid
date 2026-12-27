package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.7 (hd237-advice-approvals, step 2): one red test per gap. Each test pins
 * the fixed behavior; all fail on the current code.
 */
class AdviceApprovalsGaps237Test {
    private fun pane(agent: String = "claude", id: String = "p1", tab: String = "t1") =
        Pane(id, tab, "w", agent, Status.NEEDS_YOU, "", "/work", tabLabel = tab)

    private fun permission(
        command: String = "ls /work",
        topOffScreen: Boolean = false,
        hermesClarify: Boolean = false,
    ) = Prompt(
        question = "Allow this?",
        choices = listOf(Choice("Allow", "1", true), Choice("Deny", "2", true)),
        approvalIdentity = command,
        topOffScreen = topOffScreen,
        hermesClarify = hermesClarify,
    )

    private fun row(id: String, command: String, cut: Boolean = false, masked: Boolean = false) = AskRow(
        "server", "Server",
        AskItem(id, id.repeat(32), 1L, 0L, "worker", "t2", "other", "", "/work",
            command, cut, "List it", "Show folder", Undo.YES, masked), 0,
    )

    // Gap 1: a dialog the app reads only partly is asked, saying the command is not complete.
    @Test fun `a partly read permission is asked as not complete`() {
        val got = adviceForPrompt("server", pane(), permission(topOffScreen = true))
        assertEquals("partly-read dialog is asked", 1, got.size)
        assertTrue("says the command is not complete", "not complete" in got.single().question)
    }

    // Gap 2: a command with a secret word is asked masked, never the text.
    @Test fun `a secret command is asked masked`() {
        val got = adviceForPrompt("server", pane(), permission(command = "login --password hunter2"))
        assertEquals("secret command is asked masked, not dropped", 1, got.size)
        assertTrue("says the command is masked", "masked" in got.single().question)
        assertTrue("secret never reaches the notice", "hunter2" !in got.single().question)
    }

    // Gap 2, queue side: masked and secret commands arrive as "the command is masked".
    @Test fun `masked queue text is replaced`() {
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", "deploy --token s3cret", masked = true))))
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("masked command replaced", "the command is masked" in line)
        assertTrue("secret never reaches the notice", "s3cret" !in line)
    }

    @Test fun `secret queue text is replaced`() {
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", "login --password hunter2"))))
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("secret command replaced", "the command is masked" in line)
        assertTrue("secret never reaches the notice", "hunter2" !in line)
    }

    // Gap 3: a command over 8192 characters is sent with its start and cut true.
    @Test fun `an overlong command is sent cut`() {
        val long = "x".repeat(9000)
        val batch = checkNotNull(requestNotice(pane(), listOf(row("q1", long))))
        assertEquals("overlong command is asked", setOf("server|q1|" + "q1".repeat(32)), batch.keys)
        val line = batch.notice.lines().single { it.startsWith("{") }
        assertTrue("cut flag is set", "\"cut\":true" in line.replace(" ", ""))
        assertTrue("start is sent", long.take(100) in line)
        assertTrue("secret-length text is not sent whole", long !in line)
    }

    // Gap 4: hermes clarify questions are asked like other questions.
    @Test fun `a hermes clarify question is asked`() {
        val prompt = permission().copy(hermesClarify = true)
        val got = adviceForPrompt("server", pane("hermes"), prompt)
        assertTrue("hermes clarify is asked", got.isNotEmpty())
    }

    // Gap 4: a hermes pane that is not private shares advice.
    @Test fun `a non-private hermes pane shares`() {
        val hermes = pane("hermes", "h1", "ht")
        assertTrue("non-private hermes shares", hermes.canShareAdvice(pane("claude", "p1", "lead"), false))
        assertTrue("private hermes stays out", !hermes.canShareAdvice(pane("claude", "p1", "lead"), true))
    }

    // Gap 5: the card names the true reason advice is left out.
    @Test fun `a private pane says private`() {
        assertEquals("Not sent to the coordinator: the pane is private.", leftOutLine(true, false))
    }

    @Test fun `no readable question says not readable`() {
        assertEquals(
            "Not sent to the coordinator: no readable question is in view.",
            leftOutLine(false, false),
        )
    }
}
