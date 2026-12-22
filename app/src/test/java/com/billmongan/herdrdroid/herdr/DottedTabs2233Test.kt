package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.ChatFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.33 (reported on 2.2.31: "a question card not render and fall back to terminal mode"): Claude Code 2.1.354's menu
 * with a full stop in two tab titles. The row shapes and styles are those of the reported screen; every word is invented.
 */
class DottedTabs2233Test {
    private val drawn = checkNotNull(javaClass.getResource("/captures/hd2233-ask/dotted-tabs-94.ansi")).readText()

    private fun state(raw: String): Pair<Prompt?, QuestionState> {
        val text = sanitizeStyledLivePaneText(raw)
        val card = detectPrompt(text, true, "claude", "2.1.354")
        val read = card?.let { questionRead(text, it, "claude", "2.1.354", true) }
        val confirm = QuestionConfirm()
        val reads = QuestionReads()
        var state = QuestionState.READING
        var n = 0
        while (state == QuestionState.READING && n++ < 48)
            state = reads.onRead("m", text, "claude", card, confirm.decide("m", read).shows == CardShows.CARD, waits = true)
        return card to state
    }

    @Test fun theReportedMenuIsACard() {
        val (card, state) = state(drawn)
        println("DOTTED titles with a full stop: ${card?.choices?.map { it.label }} review=${card?.terminalReview} unread=${card?.unreadQuestion} $state bar=${plainAskBar(stripAnsi(drawn).lines().first { "✔" in it })}")
        val (other, otherState) = state(drawn.replace("1.4 sound", "One sound").replace("1.5 path", "Two path"))
        println("DOTTED titles without one: ${other?.choices?.map { it.label }} review=${other?.terminalReview} $otherState")
        assertEquals(QuestionState.READ, state)
        assertTrue(ChatFallback.confident(card))
        assertEquals(listOf("Page on can trip sheet (Recommended)", "Table wide it collection", "Keep test each", "Type something else"), card!!.choices.map { it.label })
        assertEquals(listOf("1.4 sound", "1.5 path", "Plan keep", "Map small", "Submit"), card.parts!!.tabs.map { it.title })
        assertEquals("Map small", card.parts!!.tabs.single { it.current }.title)
        assertTrue(card.question, card.question.replace(Regex("\\s+"), " ").let { it.startsWith("Test each green one") && it.endsWith("harbor 9.9 weather?") })
    }
}
