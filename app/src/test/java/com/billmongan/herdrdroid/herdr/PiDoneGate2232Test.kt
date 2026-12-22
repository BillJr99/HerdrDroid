package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.32: pi's permission prompt sat for hours while herdr called the pane done, with no card and no
 * alert. The pane list must show such a pane as needing you, from the screen it already reads.
 */
class PiDoneGate2232Test {
    private val screen = checkNotNull(javaClass.getResource("/screens/pi/hd2232/done-gate-94.txt")).readText()
    private fun pane(status: Status) = Pane(id = "p1", tabId = "t1", agent = "pi", status = status, title = "pi", cwd = "/work")
    private fun marked(text: String, status: Status) = markScreenNeedsYou(listOf(pane(status)), mapOf("p1" to text)).single().status

    @Test fun aLivePromptNeedsYouWhileHerdrSaysDoneOrIdle() {
        for (s in listOf(Status.DONE, Status.IDLE, Status.WORKING)) assertEquals("$s", Status.NEEDS_YOU, marked(screen, s))
        assertNotNull(activePiQuestion(screen, "1.10.0"))
    }

    @Test fun rowsUnderTheFooterFromAnExtensionDoNotHideIt() {
        val extra = screen.trimEnd() + "\nMCP: 1/1 servers\n"
        assertEquals(Status.NEEDS_YOU, marked(extra, Status.DONE))
        assertNotNull(activePiQuestion(extra, "1.10.0"))
    }

    @Test fun aQuotedOrScrolledPromptIsNoCard() {
        val quoted = screen.trimEnd() + "\n\n Done. That was the prompt.\n\n${"─".repeat(94)}\n\n${"─".repeat(94)}\n~/agents/pi (branch)\n↑1k ↓1k 1.0%/1.0M (auto)\n"
        assertNotEquals(Status.NEEDS_YOU, marked(quoted, Status.DONE))
        assertNull(activePiQuestion(quoted, "1.10.0"))
    }
}
