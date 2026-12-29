package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.QuestionConfirm
import com.billmongan.herdrdroid.herdr.CardShows
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.questionRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user, 2026-12-17: "That question printed in chat view but not in a question card"): Claude Code
 * 2.1.352's single-select Ask with a question that wraps onto two or three rows, a "(Recommended)" label and
 * option descriptions of three lines each, captured live from the lane's claude tmp tab ("Flash fix" and
 * "CS101 grade", the shapes the user saw). Each must parse to a card whose top and footer are proven, so two reads
 * confirm it; whatever happens, Chat shows the card or the raw-key panel.
 */
class ClaudeLongAsk2219Test {
    private fun res(name: String) = checkNotNull(javaClass.getResource("/chat-robust-2219/$name")).readText().replace("\r", "")

    private fun check(file: String, first: String) {
        val screen = res(file)
        val card = detectPrompt(screen, blocked = true, agent = "claude")?.forCard()
        val shown = card?.let { "question=${it.question.take(80)} choices=${it.choices.map { c -> c.label }} review=${it.terminalReview} clipped=${it.clipped}" }
        assertTrue("$file parses to a confident card: $shown", ChatFallback.confident(card))
        assertEquals("$file: $shown", first, card!!.choices.first().label)
        assertTrue("$file: $shown", card.choices.any { it.label.startsWith("Type something") })
        val read = questionRead(screen, card, "claude", null, blocked = true)
        assertTrue("$file: top and footer proven: $read", read.topped && read.complete && !read.refused)
        val confirm = QuestionConfirm()
        confirm.decide("k", read)
        assertEquals("$file: two equal reads confirm it", CardShows.CARD, confirm.decide("k", read).shows)
    }

    @Test fun flashFixWithAThreeRowQuestionIsACard() = check("claude-single-flash-fix.ansi", "Rebuild calibration (Recommended)")

    @Test fun lateLabWithATwoRowQuestionIsACard() = check("claude-single-late-lab.ansi", "Accept with penalty (Recommended)")
}
