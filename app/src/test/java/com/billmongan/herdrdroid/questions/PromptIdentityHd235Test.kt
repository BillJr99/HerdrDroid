package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * hd235: one question is one count and one card. The three sources (the attached chat's whole prompt, the feed's
 * summary, the gateway snapshot) can all carry the same prompt; these tests pin the identity rules and the tie-break.
 */

class PromptIdentityHd235Test {
    private fun session(id: String) = HermesSession(id, "conversation", "", 0.0, "telegram", true, null)

    private fun card(server: String, sessionId: String, promptId: String, answerable: Boolean = false) =
        PromptWait(server, sessionId, promptId, kind = "clarify", words = "Hermes has a question.", answerable = answerable)

    private fun gateway(server: String, sessionId: String, promptId: String, kind: String = "clarify") =
        PromptWait(server, sessionId, promptId, kind = kind, answerable = true)

    @Test fun theSamePromptInTwoSourcesIsOne() {
        val a = card("srv", "tg-one", "p1")
        val b = gateway("srv", "tg-one", "p1")
        assertEquals(1, distinctWaits(listOf(a, b)).size)
    }

    @Test fun allThreeSourcesOfOnePromptAreOneAndTheAnswerableCopyWins() {
        // The summary names its conversation, so it is the same prompt as the card and the gateway snapshot.
        val copies = listOf(card("srv", "tg-one", "p1"), gateway("srv", "tg-one", "p1"),
            PromptWait("srv", sessionId = "tg-one", words = "Hermes has a question."))
        val out = distinctWaits(copies)
        assertEquals(1, out.size)
        assertTrue(out.single().answerable)
    }

    /** A summary that names no conversation stands on its own words, so it is not merged with another's ids. */
    @Test fun anUnnamedSummaryIsItsOwnEntry() {
        val out = distinctWaits(listOf(gateway("srv", "tg-one", "p1"), PromptWait("srv", words = "another conversation")))
        assertEquals(2, out.size)
    }

    @Test fun twoRealPromptsStayTwoEvenWithEqualWords() {
        val out = distinctWaits(listOf(gateway("srv", "tg-one", "p1"), gateway("srv", "tg-two", "p2")))
        assertEquals(2, out.size)
        assertEquals(setOf("p1", "p2"), out.map { it.promptId }.toSet())
    }

    @Test fun wordsOnlyCopiesFoldWhitespaceAndCaseOnOneServer() {
        val out = distinctWaits(listOf(PromptWait("srv", words = "  Is   this fine? "),
            PromptWait("srv", words = "is this fine?")))
        assertEquals(1, out.size)
    }

    @Test fun theSameWordsOnTwoServersAreTwoQuestions() {
        val out = distinctWaits(listOf(PromptWait("srv-a", words = "same words"),
            PromptWait("srv-b", words = "same words")))
        assertEquals(2, out.size)
    }

    @Test fun differentKindsWithTheSameWordsDoNotCollapse() {
        val out = distinctWaits(listOf(PromptWait("srv", kind = "approval", words = "proceed?"),
            PromptWait("srv", kind = "clarify", words = "proceed?")))
        assertEquals(2, out.size)
    }

    @Test fun twoPromptsWithDifferentIdsStayTwoEvenWhenOneIsAnsweredElsewhere() {
        // Answered state lives on the card, not here: two different ids are two questions whatever happened to them.
        val a = gateway("srv", "tg-one", "p1")
        val b = gateway("srv", "tg-two", "p2")
        assertEquals(setOf("p1", "p2"), distinctWaits(listOf(a, b)).map { it.promptId }.toSet())
    }

    /** A words-only summary of the same conversation as an id-bearing copy is that prompt, not a second question. */
    @Test fun aSummaryOfACoveredPromptIsNotASecondQuestion() {
        val out = distinctWaits(listOf(gateway("srv", "tg-one", "p1"), PromptWait("srv", sessionId = "tg-one", words = "anything")))
        assertEquals(1, out.size)
    }

    @Test fun aCardCoveredByTheGatewayListIsLeftOut() {
        val cards = listOf(HermesPromptCard("srv", GatewayPromptKey("tg-one", "p1", 0L), session("tg-one"), false, 1L))
        val prompts = listOf(
            com.billmongan.herdrdroid.hermes.GatewayPrompt("tg-one", "telegram", "p1", "clarify", 0, digest = "fixture"),
            com.billmongan.herdrdroid.hermes.GatewayPrompt("tg-one", "telegram", "p2", "clarify", 0, digest = "fixture"),
        )
        val left = gatewayPromptsNotInCards(prompts, cards)
        assertEquals(listOf("p2"), left.map { it.promptId })
    }
}
