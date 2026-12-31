package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneScreen
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.*
import org.junit.Test

class AnswerReceiptTest {
    private val pane = Pane("p1", "tab", "w1", "claude", Status.NEEDS_YOU, "", "/fixture",
        terminalId = "t1", sessionId = "s1", scrollOffset = 0)
    private val lines = listOf("Next question")
    private val screen = PaneScreen("p1", "t1", "s1", "blocked", "changed", lines, lines, lines, 101, "claude")

    @Test fun freshViewportIsTheOnlyReceipt() {
        assertEquals("Next question", screen.answerViewport(pane, 100))
        assertNull(screen.answerViewport(pane, 101))
        assertNull(screen.copy(at = 99).answerViewport(pane, 100))
        assertNull(screen.copy(kept = true).answerViewport(pane, 100))
        assertNull(screen.copy(viewport = null).answerViewport(pane, 100))
        assertNull(screen.copy(viewport = listOf(" ")).answerViewport(pane, 100))
        assertNull(screen.answerViewport(pane.copy(scrollOffset = 2), 100))
    }

    @Test fun anotherPaneAgentTerminalOrSessionCannotAcknowledgeAWrite() {
        assertNull(screen.copy(pane = "p2").answerViewport(pane, 100))
        assertNull(screen.copy(agent = "pi").answerViewport(pane, 100))
        assertNull(screen.copy(terminal = "t2").answerViewport(pane, 100))
        assertNull(screen.copy(session = "s2").answerViewport(pane, 100))
        assertNull(screen.copy(status = "unknown").answerViewport(pane, 100))
    }
}
