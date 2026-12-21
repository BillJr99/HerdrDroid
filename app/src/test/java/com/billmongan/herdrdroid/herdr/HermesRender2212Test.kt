package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the user, 2026-11-28: "make sure the Hermes tabs all render properly in chat and terminal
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

    @Test fun aWrappedCaptureWithoutMetadataKeepsEveryPhysicalAnswerRow() {
        for (name in listOf("long-reply-134.txt", "long-reply-60.txt")) {
            val segs = chat(name)
            val body = paras(segs).filterNot { it.detail }.map { it.text }
            val expected = res(name).lineSequence().dropWhile { !it.startsWith("LAB render reply.") }
                .takeWhile { it.isNotBlank() }.map { it.trim() }.toList()
            assertEquals(name, expected, body.dropWhile { !it.startsWith("LAB render reply.") }.take(expected.size))
            val items = paras(segs).filter { it.mark == "-" }.map { it.text }
            assertEquals(name, 3, items.size)
            assertTrue(name, items.first() == "first item with a short line" && items.last() == "third")
            assertTrue(name, "A code block:" in body && "LAB REPLY END" in body)
        }
    }

    @Test fun wrappedUserRowsStayInOneBubbleWithoutSplicingTheRows() {
        for (name in listOf("user-wrap-134.txt", "user-wrap-60.txt")) {
            val segs = chat(name)
            val expected = res(name).lineSequence().dropWhile { !it.startsWith("❯ LABCASE render: line one") }
                .takeWhile { it != "─".repeat(40) }.joinToString("\n").removePrefix("❯ ")
            assertTrue(name, expected in you(segs))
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
        assertTrue(answer.text, answer.text.endsWith("from a reply,"))
        assertTrue(paras(model).any { !it.detail && it.text == "and I haven’t changed your global default." })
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

    @Test fun theRealNarrowUnwrappedCaptureContainsWholeParagraphsAndListItems() {
        val segs = chat("long-reply-60-unwrapped.txt")
        val paragraphs = paras(segs)
        val first = paragraphs.single { it.text.startsWith("LAB render reply.") }
        assertEquals("LAB render reply. This first paragraph is long on purpose so that the terminal has to wrap it at the pane's width " +
            "more than once, including in the middle of averyveryverylongwordthatkeepsgoing and again near the end of the line.", first.text)
        val items = paragraphs.filter { it.mark == "-" }.map { it.text }
        assertEquals(listOf("first item with a short line",
            "second item that is also long enough to wrap across the edge of a narrow pane when it is shown at sixty columns", "third"), items)
        assertTrue(paragraphs.any { it.text == "LAB REPLY END" && !it.detail })
    }

    @Test fun herdrLogicalRowsArePreservedAfterAnExactWidthHardBreak() {
        val line = "a".repeat(60)
        val pane = listOf(
            "─".repeat(40), "☤ Hermes", "One long logical line with no artificial row break: " + "z".repeat(100),
            line, "immediately after a hard break", "─".repeat(40), "",
            "─".repeat(60), "❯ What changed in this repo recently?", "─".repeat(60), " ☤ lab-model · 1m",
        )
        val texts = paras(Reflow.parse(pane.joinToString("\n"), agent = "hermes")).map { it.text }
        assertTrue(texts.toString(), "One long logical line with no artificial row break: " + "z".repeat(100) in texts)
        assertEquals(listOf(line, "immediately after a hard break"), texts.takeLast(2))
    }

    @Test fun theNarrowTitledComposerDoesNotTurnItsPlaceholderIntoAMessage() {
        val segs = chat("long-reply-60.txt")
        assertTrue(you(segs).none { "Find and fix a failing test" in it })
        assertTrue(paras(segs).none { "Find and fix a failing test" in it.text })
        assertTrue(segs.last() is Seg.Footer)
    }

    /** Built from the captured 60-column screen (long-reply-60.txt) by removing the placeholder text from its composer row. */
    @Test fun anEmptyIdleSixtyColumnComposerIsOnlyTheFooter() {
        val screen = res("long-reply-60.txt").lines().map { if (it == "❯ Find and fix a failing test") "❯" else it }
        assertEquals(1, screen.count { it == "❯" })
        val text = screen.joinToString("\n")
        val segs = Reflow.parse(text, agent = "hermes")
        assertEquals(you(chat("long-reply-60.txt")), you(segs))
        assertTrue(paras(segs).none { it.text.contains("❯") || it.text.contains("Find and fix") })
        val footer = segs.last() as Seg.Footer
        assertTrue(footer.lines.toString(), footer.lines.any { it.startsWith("☤ lab-model") })
        assertNull(detectPrompt(text, blocked = false, agent = "hermes"))
    }

    @Test fun aFortyColumnWorkingComposerRemainsOutsideMessages() {
        val rule = "─".repeat(40)
        val screen = listOf(rule, "☤ Hermes", "The whole answer.", rule, "", rule,
            "☤ ❯ type to redirect this turn", rule, " ☤ lab-model · 1m").joinToString("\n")
        val segs = Reflow.parse(screen, agent = "hermes")
        assertTrue(paras(segs).any { it.text == "The whole answer." && !it.detail })
        assertTrue(paras(segs).none { "redirect" in it.text })
        assertTrue(you(segs).none { "redirect" in it })
        assertTrue((segs.last() as Seg.Footer).lines.any { "redirect" in it })
        assertNull(detectPrompt(screen, blocked = false, agent = "hermes"))
    }
}
