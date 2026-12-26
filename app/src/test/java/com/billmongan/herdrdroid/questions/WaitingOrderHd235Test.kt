package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.hermes.HermesNativePrompt
import com.billmongan.herdrdroid.hermes.HermesNativePromptKind
import com.billmongan.herdrdroid.hermes.HermesNativePromptTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd235: one Hermes question is one row, so the card and the gateway snapshot of it collapse. */
class WaitingOrderHd235Test {
    private fun session(id: String) =
        com.billmongan.herdrdroid.hermes.HermesSession(id, "conversation", "", 0.0, "telegram", true, null)

    /** A card the app can answer: the chat is attached to the conversation, so the native prompt is present. */
    private fun card(sessionId: String, promptId: String, since: Long = 1, native: Boolean = true) =
        Waiting.Hermes(
            HermesPromptCard(
                "srv", GatewayPromptKey(sessionId, promptId, 0L), session(sessionId), false, since,
                if (native) nativePrompt() else null,
            )
        )

    private fun gateway(sessionId: String, promptId: String, since: Long = 2) =
        Waiting.Gateway(com.billmongan.herdrdroid.hermes.GatewayPrompt(sessionId, "telegram", promptId, "clarify", 0, digest = "fixture"), since)

    /** The whole prompt on the card, which is what makes the card answerable. */
    private fun nativePrompt() = HermesNativePrompt(
        HermesNativePromptTarget("tg-one", "p1", 0L, 0, Any(), Any()),
        HermesNativePromptKind.CLARIFY, "clarify", null, null, listOf("yes", "no"), false,
    )

    @Test fun theSamePromptAsACardAndAGatewayRowIsOneRow() {
        // An answerable card wins, whichever order the rows arrived in.
        for (rows in listOf(
            listOf(gateway("tg-one", "p1"), card("tg-one", "p1")),
            listOf(card("tg-one", "p1"), gateway("tg-one", "p1")),
        )) {
            val out = waitingOrder(rows)
            assertEquals(1, out.size)
            assertTrue("the card answers it", out.single() is Waiting.Hermes)
        }
    }

    @Test fun aSummaryCardLosesToTheGatewayRow() {
        // A card with no native prompt is a summary: it cannot be answered, so the gateway row is the one to keep.
        for (rows in listOf(
            listOf(gateway("tg-one", "p1"), card("tg-one", "p1", native = false)),
            listOf(card("tg-one", "p1", native = false), gateway("tg-one", "p1")),
        )) {
            val out = waitingOrder(rows)
            assertEquals(1, out.size)
            assertTrue("the gateway row answers it", out.single() is Waiting.Gateway)
        }
    }

    @Test fun aSummaryCardWithNoGatewayRowKeepsItsOwnPlace() {
        val out = waitingOrder(listOf(card("tg-one", "p1", native = false)))
        assertEquals(1, out.size)
        assertTrue(out.single() is Waiting.Hermes)
    }

    @Test fun twoRealPromptsStayTwoRows() {
        val rows = waitingOrder(listOf(card("tg-one", "p1"), gateway("tg-two", "p2")))
        assertEquals(2, rows.size)
    }

    @Test fun twoPromptsInTheSameConversationStaySeparate() {
        assertEquals(2, waitingOrder(listOf(card("tg-one", "p1"), gateway("tg-one", "p2"))).size)
        assertEquals(2, waitingOrder(listOf(card("tg-one", "p1"), gateway("tg-one", "p1")), "other").size)
    }

    @Test fun matchingPaneTextAndGatewayPromptKeepTheAnswerableRow() {
        val pane = com.billmongan.herdrdroid.herdr.Pane("p", "t", "w", "hermes",
            com.billmongan.herdrdroid.herdr.Status.NEEDS_YOU, "", "")
        val source = QuestionSource("srv", "Server", true, pane)
        val prompt = com.billmongan.herdrdroid.herdr.Prompt("Which  branch?", emptyList())
        val entry = Waiting.Question(QuestionEntry(source, EntryState.READY, 1, prompt))
        val g = gateway("tg-one", "p1")
        val full = g.copy(prompt = g.prompt.copy(question = "Which branch?"))
        assertEquals(listOf(full), waitingOrder(listOf(entry, full), "srv"))
        assertEquals(2, waitingOrder(listOf(entry, full), "other").size)
    }

    @Test fun aRowWithoutAnIdKeepsItsOwnPlace() {
        // A gateway prompt with no prompt id is a summary; it must not swallow a named prompt, nor be swallowed.
        val blank = Waiting.Gateway(
            com.billmongan.herdrdroid.hermes.GatewayPrompt("tg-one", "telegram", "", "clarify", 0, digest = "fixture"), 1)
        val rows = waitingOrder(listOf(blank, card("tg-one", "p1")))
        assertEquals(2, rows.size)
    }

    @Test fun aConversationSummaryKeepsTheGatewayAnswerPath() {
        val summary = card("tg-one", "", native = false)
        val full = gateway("tg-one", "p1")
        assertEquals(listOf(full), waitingOrder(listOf(summary, full), "srv"))
        assertEquals(listOf(full), waitingOrder(listOf(full, summary), "srv"))
        assertEquals(2, waitingOrder(listOf(summary, full), "other").size)
        assertEquals(listOf(summary), waitingOrder(listOf(summary), "srv"))
    }
}
