package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.33: a Claude question that parses is also confirmed, so that Chat shows its card and not "Answer from the
 * terminal". Every Claude capture the inventory pins as a card, as it was captured.
 */
class ClaudeCardsConfirm2233Test {
    private fun why(raw: String, card: Prompt): String? {
        val text = sanitizeStyledLivePaneText(raw)
        val read = questionRead(text, card, "claude", null, true)
        val confirm = QuestionConfirm()
        var up = false
        repeat(6) { up = confirm.decide("m", read).shows == CardShows.CARD }
        return if (up && answersItself(card)) null else "shown=$up answers=${answersItself(card)} topped=${read.topped} complete=${read.complete} " +
            "refused=${read.refused} top off=${card.topOffScreen} write-in=${card.claudeWriteIn} action=${card.claudeCheckboxAction?.label} ${card.choices.map { it.label.take(24) }}\n" +
            "  CARD $card\n  AGAIN ${detectPrompt(text, true, "claude", null)?.forCard()}\n  VISIBLE ${claudeGutteredVisibleAsk(stripAnsi(text), text)}"
    }

    @Test fun everyClaudeCardIsConfirmed() = runBlocking {
        val pinned = checkNotNull(javaClass.getResource("/inventory-2215/expected.tsv")).readText().lines()
            .filter { it.split('\t').getOrNull(1) == "CARD" }.map { it.substringBefore('\t') }.toSet()
        val bad = mutableListOf<String>()
        var n = 0
        for (c in QuestionCaptures.all()) {
            // A chat reply that only looks like a list ("neg-") is no question.
            if (c.agent != "claude" || c.id !in pinned || "neg-" in c.id) continue
            val card = QuestionCaptures.card(c) ?: continue
            n++
            why(c.screen.readText(), card)?.let { bad += "${c.id}: $it" }
        }
        assertTrue("$n", n > 60)
        assertTrue("${bad.size} of $n Claude cards never come up:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** The screens whose own expectation is a card with options, among them the plan mode and API key dialogs. */
    @Test fun everyClaudeScreenWithOptionsIsConfirmed() = runBlocking {
        val root = File(checkNotNull(javaClass.getResource("/screens/claude")).toURI())
        val bad = mutableListOf<String>()
        var n = 0
        root.walkTopDown().filter { it.extension == "expect" && "card: options" in it.readText() }.sortedBy { it.path }.forEach { e ->
            for (ext in listOf("ansi", "txt")) {
                val f = File(e.path.removeSuffix("expect") + ext).takeIf { it.exists() } ?: continue
                val raw = f.readText().replace("\r", "").trimEnd('\n')
                val card = QuestionCaptures.pipelineCard(raw, "claude", true, null, null) { null }?.takeIf(ChatFallback::confident) ?: continue
                n++
                why(raw, card)?.let { bad += "${f.relativeTo(root).path}: $it" }
            }
        }
        assertTrue("$n", n > 20)
        assertTrue("${bad.size} of $n Claude screens never come up:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    /** A typed answer still being edited, whose words stand where "Type something" was. */
    @Test fun aTypedAnswerBeingEditedIsConfirmed() = runBlocking {
        for (name in listOf("enter", "typed", "focused")) {
            val raw = checkNotNull(javaClass.getResource("/screens/claude/captured-2214-robust/sections-$name.ansi")).readText().trimEnd('\n')
            val card = checkNotNull(QuestionCaptures.pipelineCard(raw, "claude", true, null, null) { null })
            assertNull("$name: ${why(raw, card)}", why(raw, card))
        }
    }

    /** A phone-width pane puts the last tabs on the next rows, in the old layout and the new one. */
    @Test fun aTabBarOverSeveralRowsIsOneBar() {
        val rule = "─".repeat(40)
        val new = listOf(rule, "Ask  Harbor sweep ✔   Map area", "   Release notes   Meadow", "   Submit", "Which area?").joinToString("\n")
        assertEquals("Ask  Harbor sweep ✔   Map area   Release notes   Meadow   Submit", unwrapClaudeAskBar(new).lines()[1])
        val old = listOf(rule, "←  ☒ Parked lanes  ☐ Lane", "pick  ☐ Meadow  ✔ Submit  →", "", "Which lane?").joinToString("\n")
        val rows = unwrapClaudeAskBar(old).lines()
        assertEquals(listOf("Parked lanes", "Lane pick", "Meadow", "Submit"), parseTabBar(rows[1])!!.first.map { it.title })
        assertEquals("", rows[2])
        val chat = "The list so far:\n←  ☒ Parked lanes  ☐ Lane\npick  ☐ Meadow  ✔ Submit  →"
        assertEquals(chat, unwrapClaudeAskBar(chat))
    }

    /** Two ticks and no row to type in, in a pane 40 columns wide: the bar, the footer and the descriptions all wrap. */
    @Test fun aMultiSelectWithNoTypedRowIsConfirmedAtFortyColumns() = runBlocking {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2218/claude-ask/multi-ask-q1-multiselect-134.txt")).readText().trimEnd('\n')
        for (w in listOf(40, 60, 94)) {
            val s = ScreenVariants.atWidth(raw, w)
            val card = QuestionCaptures.pipelineCard(s, "claude", true, null, null) { null }
            assertTrue("$w: ${card?.choices}", ChatFallback.confident(card))
            assertNull("$w: ${why(s, card!!)}", why(s, card))
        }
    }
}
