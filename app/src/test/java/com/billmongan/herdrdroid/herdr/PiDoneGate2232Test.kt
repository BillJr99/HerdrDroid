package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.32: pi's permission prompt sat for hours while herdr called the pane done, with no card and no
 * alert. The pane list must show such a pane as needing you, from the screen it already reads.
 */
class PiDoneGate2232Test {
    private fun read(name: String) = checkNotNull(javaClass.getResource("/screens/pi/hd2232/$name.txt")).readText()
    private val screen = read("done-gate-94")
    private fun pane(status: Status) = Pane(id = "p1", tabId = "t1", workspaceId = "w1", agent = "pi", status = status, title = "pi", cwd = "/work")
    private fun marked(text: String, status: Status) = markScreenNeedsYou(listOf(pane(status)), mapOf("p1" to text)).single().status

    @Test fun aLivePromptNeedsYouWhileHerdrSaysDoneOrIdle() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) assertEquals("$s", Status.NEEDS_YOU, marked(screen, s))
        assertNotNull(activePiQuestion(screen, "1.10.0"))
    }

    /** As seen live: "No" directly over pi's folder row, with no hint, closing rule or token row. */
    @Test fun thePromptWithoutItsHintStillNeedsYou() {
        val bare = read("done-gate-nohint-94")
        for (text in listOf(bare, bare.trimEnd() + "\n↑1k ↓1k 1.0%/1.0M (auto)\n")) {
            for (s in listOf(Status.DONE, Status.IDLE)) assertEquals("$s", Status.NEEDS_YOU, marked(text, s))
            val p = checkNotNull(activePiQuestion(text, "1.10.0"))
            assertEquals(listOf("Yes", "No"), p.choices.map { it.label })
            assertEquals("1", p.selected)
            assertTrue(p.question, p.question.startsWith("Run this shell command?") && "docker run" in p.question)
        }
    }

    @Test fun aQuotedOrScrolledPromptIsNoCard() {
        val quoted = screen.trimEnd() + "\n\n Done. That was the prompt.\n\n${"─".repeat(94)}\n\n${"─".repeat(94)}\n~/agents/pi (branch)\n↑1k ↓1k 1.0%/1.0M (auto)\n"
        assertNotEquals(Status.NEEDS_YOU, marked(quoted, Status.DONE))
        assertNull(activePiQuestion(quoted, "1.10.0"))
        val rule = "─".repeat(94)
        for (text in listOf(
            " Run this shell command?\n ls\n\n → Yes\n   No\n\n$rule\n\n$rule\n~/agents/pi (branch)\n",
            " Run this shell command?\n ls\n\n → Yes\n   No\n~/agents/pi (branch)\n",
            read("done-gate-nohint-94").trimEnd() + "\n Done.\n",
        )) {
            assertNotEquals(text, Status.NEEDS_YOU, marked(text, Status.DONE))
            assertNull(text, activePiQuestion(text, "1.10.0"))
        }
    }
}
