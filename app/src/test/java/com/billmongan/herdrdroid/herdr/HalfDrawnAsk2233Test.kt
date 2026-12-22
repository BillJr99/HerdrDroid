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
        for (f in listOf("screens/claude/captured-2214-robust/single-typed.ansi", "screens/claude/captured-2214-robust/revisit.ansi",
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
    }
}
