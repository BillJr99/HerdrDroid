package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (Bill, 2026-11-28: "make sure the Hermes tabs all render properly in chat and terminal
 * view"). The Hermes agent pane's chat view, built from its screen as the app reads it (a recent
 * read, styles stripped). Screens: screens/hermes/captured-2.2.12-render, a throwaway Hermes CLI in
 * a herdr pane on the lab's fake model (lab text only), and two rows derived from them.
 */
class HermesRender2212Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/screens/hermes/captured-2.2.12-render/$name")).readText()
        .replace("\r", "").trimEnd('\n')
    private fun chat(name: String) = Reflow.parse(res(name), agent = "hermes")
    private fun paras(segs: List<Seg>) = segs.filterIsInstance<Seg.Para>()
    private fun you(segs: List<Seg>) = segs.filterIsInstance<Seg.You>().map { it.text }

    @Test fun aLongAnswerKeepsTheWordsTheTerminalBrokeAtTheEdge() {
        for (name in listOf("long-reply-134.txt", "long-reply-60.txt")) {
            val segs = chat(name)
            val first = paras(segs).single { it.text.startsWith("LAB render reply.") }
            assertEquals(name, "LAB render reply. This first paragraph is long on purpose so that the terminal has to wrap it at the pane's width " +
                "more than once, including in the middle of averyveryverylongwordthatkeepsgoing and again near the end of the line.", first.text)
            assertFalse(first.detail)
            // Each line Hermes printed stays its own: the list items, and the line after them.
            val items = paras(segs).filter { it.mark == "-" }.map { it.text }
            assertEquals(name, listOf("first item with a short line",
                "second item that is also long enough to wrap across the edge of a narrow pane when it is shown at sixty columns", "third"), items)
            assertTrue(name, paras(segs).any { it.text == "A code block:" })
            assertTrue(name, paras(segs).any { it.text == "LAB REPLY END" && !it.detail })
        }
    }

    @Test fun aMessageThatWrapsIsOneBubbleAndNothingOfItIsTheReply() {
        for (name in listOf("user-wrap-134.txt", "user-wrap-60.txt")) {
            val segs = chat(name)
            assertTrue(name, "LABCASE render: line one of a long message that the user typed, long enough to wrap at the edge of the pane at " +
                "least once at sixty columns" in you(segs))
            assertTrue(name, paras(segs).none { it.text == "columns" || it.text.startsWith("columns") || it.text.startsWith("least once") || it.text.startsWith("typed, long") })
        }
    }

    @Test fun twoQueuedMessagesInOneBoxStayInTheBubbleOnTheirOwnLines() {
        val segs = chat("queued-134.txt")
        assertTrue(you(segs).toString(), "LABCASE render 1: say the long reply\nLABCASE render 2: run echo" in you(segs))
        assertTrue(paras(segs).none { it.text.startsWith("LABCASE render 2") })
    }

    @Test fun toolRowsTheTurnTimeAndReasoningAreQuietAndTheAnswerIsNot() {
        val tool = chat("tool-row-134.txt")
        assertTrue(paras(tool).single { it.text.startsWith("💻 \$ echo lab-render-ok") }.detail)
        assertTrue(paras(tool).single { it.text.startsWith("─ 14.7s · ran 1 command") }.detail)
        assertFalse(paras(tool).single { it.text == "Ran it. LAB TOOL DONE" }.detail)
        // From the live 2026-11-28 model-switch turn (neutral text, same rows): reasoning and its title.
        val model = chat("model-switch-134.txt")
        assertTrue(paras(model).single { it.text == "Confirming model switch" }.detail)
        assertEquals(listOf(true, true), paras(model).filter { it.text == "∴ Thought for 0s" }.map { it.detail })
        assertTrue(paras(model).single { it.text.startsWith("📚 Skill hermes-agent") }.detail)
        val answer = paras(model).single { it.text.startsWith("To explicitly reselect") }
        assertFalse(answer.detail)
        assertTrue(answer.text, answer.text.endsWith("from a reply, and I haven’t changed your global default."))
        assertEquals(listOf("Switch anyway", "Switch anyway", "Switch anyway"), you(model))
    }

    @Test fun answeredApprovalAndClarifyRowsAreQuiet() {
        val segs = chat("after-clarify-134.txt")
        assertTrue(paras(segs).single { it.text.startsWith("⚠ Approval: touch lab-r.txt") }.detail)
        assertTrue(paras(segs).single { it.text.startsWith("? Clarify: Which color") }.detail)
        assertTrue(paras(segs).single { it.text.startsWith("✗ \$ touch lab-r.txt") }.detail)
        assertFalse(paras(segs).single { it.text == "LAB CLARIFY DONE" }.detail)
    }

    @Test fun theIdleComposerAndItsExampleAreTheFooterNeverAMessage() {
        val segs = chat("idle-134.txt")
        assertTrue(you(segs).none { "What changed in this repo" in it })
        assertTrue(paras(segs).none { "What changed in this repo" in it.text })
        val footer = segs.last() as Seg.Footer
        assertTrue(footer.lines.toString(), footer.lines.any { it.startsWith("☤ lab-model") })
        assertNull(detectPrompt(res("idle-134.txt"), blocked = false, agent = "hermes"))
    }

    @Test fun aRowBrokenAtASpaceJoinsWithThatSpace() {
        // Derived: a 60-column pane, one row ending on the edge with the next word on the row under it
        // (the space went to the next row), one ending a column short (the edge fell on the space).
        val a = "This answer has a row that ends right at the pane edge here."
        val b = "The next one stops one column short of the edges at a space"
        check(a.length == 60 && b.length == 59)
        val screen = listOf(
            "", "─".repeat(40), "☤ Hermes", a, " And it goes on.", b, "and goes on too.", "─".repeat(40), "", "─ 2.0s · 3:44 AM",
            "─".repeat(55) + " ok ─", "❯ What changed in this repo recently?", "─".repeat(60), " ☤ lab-model · 1m",
        ).joinToString("\n")
        val texts = paras(Reflow.parse(screen, agent = "hermes")).map { it.text }
        assertTrue(texts.toString(), "$a And it goes on." in texts)
        assertTrue(texts.toString(), "$b and goes on too." in texts)
    }
}
