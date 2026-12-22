package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.13 (the user, 2026-12-01: "That last question didn't render in chat"): a real Claude 2.1.333
 * AskUserQuestion whose question is several paragraphs, with blank lines (bare "│" rows), a markdown
 * heading and a numbered list. Capture: claudecorpus/q5-heading-numbered (133 x 47).
 */
class QuestionRender2213Test {
    private val root: File = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())
    private fun cap(ext: String) = File(root, "q5-heading-numbered/t1-wide.$ext").readText()

    private val labels = listOf("Operations Notes.md (Recommended)", "Program Essentials.docx", "Partnership Expectations.docx", "Type something.", "Chat about this")

    private fun assertWholeQuestion(p: Prompt) {
        assertFalse("must be an answerable card, not a terminal review", p.terminalReview)
        assertEquals(labels, p.choices.map { it.label })
        assertEquals("1", p.selected)
        val text = p.parts!!.blocks.joinToString("\n") { it.text }
        assertTrue(text, text.startsWith("Yes, there's a plain-text notes file on X"))
        assertTrue(text, text.contains("I'd append this section at the end, leaving the rest unchanged"))
        assertTrue(text, text.contains("## Matching partnerships"))
        assertTrue(text, text.contains("4. Email the faculty member"))
        assertTrue(text, text.endsWith("Which file should I modify?"))
    }

    @Test fun blankLinesHeadingAndNumberedListInTheQuestionRenderWhole() {
        val p = detectPrompt(cap("visible.ansi"), true, "claude", "2.1.333")!!
        assertWholeQuestion(p)
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))
        assertEquals("OPS notes", p.parts!!.tabs.single().title)
        assertTrue(questionRead(cap("visible.ansi"), p, "claude", "2.1.333", true).complete)
    }

    @Test fun plainTextCaptureParsesTheSame() {
        assertWholeQuestion(detectPrompt(cap("visible.txt"), true, "claude", "2.1.333")!!)
    }

    /** The same dialog on a terminal shorter than it: the top scrolled off, so history completes it. */
    @Test fun questionTallerThanTheTerminalIsRecoveredFromHistory() = runBlocking {
        val full = cap("visible.txt").lines().dropLastWhile { it.isBlank() }
        val footer = full.indexOfLast { it.contains("Enter to select") }
        val keep = 21
        val tail = full.subList(footer + 1 - keep, footer + 1).toMutableList()
        tail[tail.size - 2] = "↑ ${footer + 1 - keep - 6} more lines"
        val clipped = tail.joinToString("\n")
        val live = detectPrompt(clipped, true, "claude", "2.1.333")!!
        assertTrue(live.terminalReview)
        // The history needs the tab's highlight, as the live ANSI read gives it (plain history stays display-only).
        // History is the rows that scrolled off followed by the screen itself, as herdr reads it.
        val above = full.subList(0, footer + 1 - keep).joinToString("\n")
        val history = "$above\n$clipped".replaceFirst(" ☐ OPS notes ", "\u001B[0m\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m ☐ OPS notes \u001B[0m")
        val rebuilt = completeTallDialog(clipped, true, "2.1.333") { history }
        val p = detectPrompt(rebuilt, true, "claude", "2.1.333")!!
        assertWholeQuestion(p)
        assertTrue(p.recoveredClaudeAsk)
    }
}
