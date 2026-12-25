package com.billmongan.herdrdroid.questions

import org.junit.Assert.assertEquals
import org.junit.Test

/** hd235: one Hermes question is one row, so the card and the gateway snapshot of it collapse. */
class WaitingOrderHd235Test {
    private fun session(id: String) =
        com.billmongan.herdrdroid.hermes.HermesSession(id, "conversation", "", 0.0, "telegram", true, null)

    private fun card(sessionId: String, promptId: String, since: Long = 1) =
        Waiting.Hermes(HermesPromptCard("srv", GatewayPromptKey(sessionId, promptId, 0L), session(sessionId), false, since))

    private fun gateway(sessionId: String, promptId: String, since: Long = 2) =
        Waiting.Gateway(com.billmongan.herdrdroid.hermes.GatewayPrompt(sessionId, "telegram", promptId, "clarify", 0, digest = "fixture"), since)

    @Test fun theSamePromptAsACardAndAGatewayRowIsOneRow() {
        val rows = waitingOrder(listOf(gateway("tg-one", "p1"), card("tg-one", "p1")))
        assertEquals(1, rows.size)
        // The card wins: it carries the answer path.
        assertEquals(true, rows.single() is Waiting.Hermes)
    }

    @Test fun twoRealPromptsStayTwoRows() {
        val rows = waitingOrder(listOf(card("tg-one", "p1"), gateway("tg-two", "p2")))
        assertEquals(2, rows.size)
    }

    @Test fun aRowWithoutAnIdKeepsItsOwnPlace() {
        // A gateway prompt with no prompt id is a summary; it must not swallow a named prompt, nor be swallowed.
        val blank = Waiting.Gateway(
            com.billmongan.herdrdroid.hermes.GatewayPrompt("tg-one", "telegram", "", "clarify", 0, digest = "fixture"), 1)
        val rows = waitingOrder(listOf(blank, card("tg-one", "p1")))
        assertEquals(2, rows.size)
    }
}
