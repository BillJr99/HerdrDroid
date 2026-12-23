package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: no card is better than one whose options are not the agent's. */
class HalfDrawnAsk2233Test {
    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { path }.readText().replace("\r", "").trimEnd('\n')

    private fun read(raw: String): Pair<Prompt?, Boolean> {
        val card = runBlocking { QuestionCaptures.pipelineCard(raw, "claude", true, null, null) { null } }
        val r = card?.let { questionRead(sanitizeStyledLivePaneText(raw), it, "claude", null, true) }
        val confirm = QuestionConfirm()
        return card to (1..8).any { confirm.decide("m", r).shows == CardShows.CARD }
    }

    /** With its footer off the screen, a typed answer or a preview's border read as the label of an option. */
    @Test fun aTypedAnswerOrAPreviewWithNoFooterIsNoCard() {
        for (f in listOf("claudecorpus/q2-preview/t1-60.visible.ansi", "screens/claude/derived-2.2.11/background-ask-third.txt",
            "screens/claude/captured-2214-robust/single-typed.ansi", "screens/claude/captured-2214-robust/revisit.ansi",
            "screens/claude/captured-2.1.335-typed-edit/typed.ansi")) {
            assertTrue("$f as captured", read(res(f)).second)
            val rows = res(f).lines()
            for (k in 1..3) {
                val (card, shown) = read(rows.dropLast(k).joinToString("\n"))
                assertTrue("$f without $k rows: ${card?.choices?.map { it.label }}", !shown)
            }
        }
    }

    /** What an approval allows is never cut off its label. */
    @Test fun aWrappedApprovalKeepsItsWholeLabel() {
        for ((f, end) in listOf("captured-2.1.332-mcp-approval/screen.txt" to "/fixture/project",
            "captured-2.1.332-edit-approval/screen.txt" to "for this session (shift+tab)", "derived-1.4.9/0106-use-skill-approval.txt" to "Skill(demo-release-notes)"))
            for (w in listOf(40, 60, 80)) {
                val (card, shown) = read(ScreenVariants.atWidth(res("screens/claude/$f"), w))
                assertNotNull("$f at $w", card)
                assertTrue("$f at $w", shown)
                assertEquals("$f at $w", 3, card!!.choices.size)
                assertTrue("$f at $w: ${card.choices[1].label}", card.choices[1].label.endsWith(end))
            }
    }

    /** At 40 columns the footer of an open typed answer wraps before its second dot. */
    @Test fun theFooterOfATypedAnswerIsReadAtFortyColumns() {
        val rows = listOf("  enter to submit · ctrl+g to edit in", "  Vim · esc to cancel")
        assertEquals(2, claudeAskFooterSpan(rows, 0))
        assertEquals(3, claudeAskFooterSpan(listOf("  enter to submit · ctrl+g to edit in", "  Vim · esc to", "  cancel"), 0))
        assertEquals(0, claudeAskFooterSpan(listOf("  enter to submit · ctrl+g to edit in", "  a menu"), 0))
        // One column more and it wraps behind the dot.
        assertEquals(2, claudeAskFooterSpan(listOf("  enter to submit · ctrl+g to edit in Vim ·", "  esc to cancel"), 0))
        assertEquals(2, claudeAskFooterSpan(listOf("  enter to select ·", "  esc to cancel"), 0))
        assertEquals(0, claudeAskFooterSpan(listOf("  enter to submit · ctrl+g to edit in Vim ·", "  a menu"), 0))
    }

    /** On a slow link the log may still have the question before, which ends in the same words. */
    @Test fun theTextOfAnEarlierQuestionIsNeverTaken() {
        val end = "which of the two should I take for the garden path?"
        fun screen(second: String) = listOf("  │ $end", "  ❯ 1. Gravel", "       Loose stones.", "    2. $second", "       Laid in sand.", "    3. Type something else", "",
            " ↑ 6 more lines", "  ↑/↓ to navigate · enter to select · esc to cancel").joinToString("\n")
        fun ask(vararg labels: String) = LoggedAsk(listOf(LoggedQuestion("Path", "The first part, " + "with many words ".repeat(20) + end, false, labels.toList(), labels.map { "" })))
        fun text(ask: LoggedAsk, second: String = "Brick"): String = withLoggedAskReview(detectPrompt(screen(second), true, "claude", null)?.forCard(), screen(second), ask)
            ?.forCard()?.shownParts()?.blocks.orEmpty().joinToString(" ") { it.text }
        assertTrue(text(ask("Gravel", "Brick")), "The first part" in text(ask("Gravel", "Brick")))
        assertTrue(text(ask("Oak", "Pine")), "The first part" !in text(ask("Oak", "Pine")))
        // An option may begin with the name of the button, or be it.
        for ((now, before) in listOf("Submit to the trial bed" to "Submit to the main bed", "Submit" to "Submit later")) {
            assertTrue("$now, the same", "The first part" in text(ask("Gravel", now), now))
            assertTrue("$now, was $before", "The first part" !in text(ask("Gravel", before), now))
        }
    }
}
