package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem

/** hd232-ask-two step 1: the two pickers offer idle panes of the connected servers, never a private one. */
class AskTwoTest {
    private fun pane(id: String, agent: String? = "codex", status: Status = Status.IDLE) = Pane(
        id = id, tabId = "tab", workspaceId = "w", agent = agent, status = status, title = "", cwd = "/work")

    private fun state(id: String, agent: String? = "codex", status: Status = Status.IDLE, private: Boolean? = false,
        server: String = "s1") = AskTwoPaneState(server, "Main", pane(id, agent, status), status, private)

    @Test fun privateAndUnknownPanesAreNotOffered() {
        assertTrue(askTwoPicks(listOf(state("a", private = true))).isEmpty())
        assertTrue(askTwoPicks(listOf(state("a", private = null))).isEmpty())
    }

    @Test fun aPaneWithNoAgentOrAProbeIsNotOffered() {
        assertTrue(askTwoPicks(listOf(state("a", agent = null))).isEmpty())
        val probe = AskTwoPaneState("s1", "Main", pane("p").copy(tabLabel = "probe-x"), Status.IDLE, false)
        assertTrue(askTwoPicks(listOf(probe)).isEmpty())
    }

    @Test fun idleTakesTheQuestionAndBusyIsGreyed() {
        val picks = askTwoPicks(listOf(state("a"), state("b", status = Status.WORKING), state("c", status = Status.NEEDS_YOU)))
        assertEquals(listOf("a", "b", "c"), picks.map { it.pane.id })
        assertNull(picks[0].note)
        assertEquals("busy", picks[1].note)
        assertEquals("waiting on you", picks[2].note)
    }

    @Test fun twoDifferentReadyPanes() {
        val picks = askTwoPicks(listOf(state("a"), state("b")))
        assertTrue(askTwoValid(picks[0], picks[1]))
        assertFalse("the same pane twice", askTwoValid(picks[0], picks[0]))
        assertFalse(askTwoValid(picks[0], null))
        assertFalse(askTwoValid(null, picks[1]))
    }

    @Test fun aGreyedPaneCannotBePicked() {
        val picks = askTwoPicks(listOf(state("a"), state("b", status = Status.WORKING)))
        assertFalse(askTwoValid(picks[0], picks[1]))
    }

    @Test fun theSamePaneIdOnTwoServersIsTwoPanes() {
        val picks = askTwoPicks(listOf(state("a", server = "s1"), state("a", server = "s2")))
        assertTrue(askTwoValid(picks[0], picks[1]))
    }

    @Test fun replyIsWhatWasSaidAfterTheMarker() {
        val m = askTwoMarker("abc")
        val items = listOf(
            TextItem("k0", "an older answer"),
            UserItem("k1", "Which is better?\n\n$m"),
            TextItem("k2", "Codex is better."),
            TextItem("k3", "It reasons more."),
        )
        assertEquals("Codex is better.\nIt reasons more.", askTwoReply(items, m, over = true))
    }

    @Test fun nothingCountsWhileTheAgentWorks() {
        val m = askTwoMarker("abc")
        val items = listOf(
            UserItem("k1", "Which?\n\n$m"),
            TextItem("k2", "Let me look at the files."),
        )
        assertNull("first words are not the answer", askTwoReply(items, m, over = false))
        assertNull(askTwoReply(listOf(TextItem("k0", "old")), m, over = true))
        assertNull(askTwoReply(listOf(UserItem("k1", "Which?\n\n$m")), m, over = true))
    }

    @Test fun blankAnswerCountsWhenDone() {
        val m = askTwoMarker("abc")
        val blank = listOf(UserItem("k1", "Which?\n\n$m"), TextItem("k2", "  "))
        assertNull("still typing", askTwoReply(blank, m, over = false))
        assertEquals("answered with nothing", "", askTwoReply(blank, m, over = true))
    }

    @Test fun compareMessageCarriesBothAnswersAndAsksWhatDiffers() {
        val m = askTwoCompareMessage("s1", "Which?", "Claude", "Use X.", "Codex", "Use Y.")
        assertTrue(m, "Which?" in m)
        assertTrue(m, "Use X." in m)
        assertTrue(m, "Use Y." in m)
        assertTrue(m, "differ" in m)
    }

    @Test fun compareMessageShortensLongAnswersAndSaysSo() {
        val long = "x".repeat(ASK_TWO_COMPARE_MAX + 10)
        val m = askTwoCompareMessage("s1", "Which?", "Claude", long, "Codex", "Use Y.")
        assertTrue(m, "shortened" in m)
        assertTrue(m, "Use Y." in m)
        assertFalse("cut answer is not all there", long in m)
    }

    @Test fun keptSessionsRoundTrip() {
        val s = AskTwoSession("id1", "Which?", 123L, listOf(
            AskTwoSide("s1", "Main", "p1", "Claude", AskTwoSideState.ANSWERED, true, null, "Use X."),
            AskTwoSide("s1", "Main", "p2", "Codex", AskTwoSideState.FAILED, true, "gone", null),
        ), AskTwoCompare("s1", "Main", "p3", "Grok", AskTwoSideState.ANSWERED, true, null, "X wins."))
        assertEquals(s, askTwoFromJson(askTwoToJson(s)))
        assertNull(askTwoFromJson("junk"))
    }

    @Test fun sideStates() {
        assertEquals(AskTwoSideState.ANSWERED to null, askTwoSideState(answered = true, error = null, sent = true, status = Status.WORKING))
        assertEquals(AskTwoSideState.FAILED to "gone", askTwoSideState(answered = false, error = "gone", sent = false, status = Status.IDLE))
        assertEquals(AskTwoSideState.ANSWERING to null, askTwoSideState(answered = false, error = null, sent = true, status = Status.WORKING))
        assertEquals(AskTwoSideState.STOPPED to null, askTwoSideState(answered = false, error = null, sent = true, status = Status.NEEDS_YOU))
        assertEquals(AskTwoSideState.SENT to null, askTwoSideState(answered = false, error = null, sent = true, status = Status.IDLE))
        assertEquals(AskTwoSideState.WAITING to null, askTwoSideState(answered = false, error = null, sent = false, status = Status.IDLE))
        assertEquals(AskTwoSideState.WAITING to null, askTwoSideState(answered = false, error = null, sent = false, status = null))
    }

    @Test fun doneWhenEveryLineIsOver() {
        fun side(state: AskTwoSideState) = AskTwoSide("s", "Main", "p", "A", state)
        val open = AskTwoSession("id", "Which?", 1L, listOf(side(AskTwoSideState.WAITING), side(AskTwoSideState.ANSWERED)))
        assertFalse(askTwoDone(open))
        val done = AskTwoSession("id", "Which?", 1L, listOf(side(AskTwoSideState.ANSWERED), side(AskTwoSideState.FAILED)))
        assertTrue(askTwoDone(done))
        val comparing = AskTwoSession("id", "Which?", 1L, listOf(side(AskTwoSideState.ANSWERED), side(AskTwoSideState.ANSWERED)),
            AskTwoCompare("s", "Main", "p", "A", AskTwoSideState.WAITING))
        assertFalse("the compare is still out", askTwoDone(comparing))
    }
}
