package com.billmongan.herdrdroid.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd-async-questions-1231 part 7: the one ordered line, one card open at a time. */
class CardLineTest {
    private var now = 1_000L
    private fun line() = CardLine { now }

    private fun chat(identity: String, since: Long, blocks: Boolean = false, exact: Boolean = true, title: String = "chat") =
        CardItem(identity, CardSource.CHAT, blocks, since, exact, title = title)

    private fun dialog(identity: String, since: Long, blocks: Boolean = true, exact: Boolean = true, title: String = "dialog") =
        CardItem(identity, CardSource.DIALOG, blocks, since, exact, title = title)

    private fun approval(identity: String, since: Long, blocks: Boolean = false, title: String = "ask") =
        CardItem(identity, CardSource.APPROVAL, blocks, since, title = title)

    private fun identities(line: CardLine) = line.order().map { it.identity }

    @Test fun theFirstCardOpensAndTheNextArrivalDoesNotCoverIt() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        assertEquals("q1", line.openId())
        assertEquals(listOf("q1", "q2", "q3"), identities(line))
        assertEquals(1, line.place("q1"))
        assertEquals(3, line.openableCount())
    }

    @Test fun theCardShowsItsPlaceAsOneOfThree() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        assertEquals("1 of 3", "${line.place("q1")} of ${line.openableCount()}")
        line.next()
        assertEquals("q2", line.openId())
        assertEquals("2 of 3", "${line.place("q2")} of ${line.openableCount()}")
    }

    @Test fun nextWorksWithoutAnsweringAndWrapsAround() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        assertEquals("q2", line.next()?.identity)
        assertEquals("q3", line.next()?.identity)
        assertEquals("q1", line.next()?.identity)
        // Nothing was answered: every card is still openable.
        assertEquals(3, line.openableCount())
        assertTrue(line.pending().isEmpty())
    }

    @Test fun nextOnAnEmptyLineOpensNothing() {
        val line = line()
        assertNull(line.next())
        assertNull(line.open())
    }

    @Test fun skippedGoesToTheEndOfTheLineAndIsReachedAgain() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        assertEquals("q2", line.skip()?.identity)
        assertEquals(listOf("q2", "q3", "q1"), identities(line))
        // The skipped card is not away: Next comes back to it.
        assertEquals("q3", line.next()?.identity)
        assertEquals("q1", line.next()?.identity)
        assertEquals(3, line.openableCount())
    }

    @Test fun skippingEveryCardLeavesThemAllInLine() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        line.skip()
        line.skip()
        assertEquals(3, line.openableCount())
        assertEquals(listOf("q3", "q1", "q2"), identities(line))
    }

    @Test fun skippingTheOnlyCardOpensItAgain() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.skip()
        assertEquals(1, line.openableCount())
        assertEquals("q1", line.openId())
    }

    @Test fun blockingCardsComeFirstThenOldest() {
        val line = line()
        line.arrive(chat("old", 1))
        line.arrive(chat("new", 5))
        line.arrive(dialog("blocks", 9))
        // The first card opened and stays open; the blocker sorts ahead of the other waiting card.
        assertEquals(listOf("old", "blocks", "new"), identities(line))
        assertEquals("old", line.openId())
    }

    @Test fun theOpenCardKeepsItsPlaceWhenABlockingCardArrives() {
        val line = line()
        line.arrive(chat("old", 1))
        line.arrive(chat("new", 5))
        assertEquals("old", line.openId())
        line.arrive(dialog("blocks", 9))
        // The blocking card sorts ahead of the other waiting card, but the open card keeps its index.
        assertEquals(listOf("old", "blocks", "new"), identities(line))
        assertEquals("old", line.openId())
        assertEquals(1, line.place("old"))
    }

    @Test fun aRepeatOfTheOpenQuestionNeverClosesOrMovesIt() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q1", 1, title = "again"))
        assertEquals("q1", line.openId())
        assertEquals(listOf("q1", "q2"), identities(line))
        assertEquals(CardState.OPEN, line.item("q1")?.state)
    }

    @Test fun typedWordsAndPicksSurviveOtherArrivals() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.setDraft("q1", "half an answer")
        line.arrive(chat("q2", 2))
        line.arrive(dialog("q3", 3))
        assertEquals("half an answer", line.draft("q1"))
        line.setPick("q1", "yes")
        assertEquals("yes", line.pick("q1"))
        assertEquals("q1", line.openId())
    }

    @Test fun typedWordsSurviveTheAppGoingToTheBackground() {
        // The line outlives the screen: the same instance is read again after the background.
        val line = line()
        line.arrive(chat("q1", 1))
        line.setDraft("q1", "keep me")
        val reopened = line
        assertEquals("keep me", reopened.draft("q1"))
        assertEquals("q1", reopened.openId())
    }

    @Test fun theSameQuestionFromTwoSourcesIsOneItem() {
        val line = line()
        line.arrive(chat("q1", 1, title = "in chat"))
        line.arrive(dialog("q1", 1, title = "on the screen"))
        assertEquals(1, line.order().size)
        assertEquals("q1", line.openId())
    }

    @Test fun theSourceThatCanAnswerExactlyWins() {
        val line = line()
        line.arrive(chat("q1", 1, exact = false, title = "a mention"))
        line.arrive(dialog("q1", 1, exact = true, title = "the dialog"))
        assertEquals(1, line.order().size)
        assertEquals(CardSource.DIALOG, line.item("q1")?.source)
        assertEquals("the dialog", line.item("q1")?.title)
    }

    @Test fun anExactSourceIsNotInTurnTakenByAMention() {
        val line = line()
        line.arrive(dialog("q1", 1, exact = true, title = "the dialog"))
        line.arrive(chat("q1", 1, exact = false, title = "a mention"))
        assertEquals(CardSource.DIALOG, line.item("q1")?.source)
        assertEquals("the dialog", line.item("q1")?.title)
    }

    @Test fun aChangeBumpsTheGenerationSoATapDoesNotLandOnTheNewCard() {
        val line = line()
        line.arrive(chat("q1", 1, title = "first"))
        val drawn = line.item("q1")!!.generation
        assertTrue(line.isCurrent("q1", drawn))
        line.arrive(chat("q1", 1, title = "second"))
        assertFalse("the card changed under the tap", line.isCurrent("q1", drawn))
        assertEquals("second", line.item("q1")?.title)
        assertTrue(line.isCurrent("q1", line.item("q1")!!.generation))
    }

    @Test fun threeSourcesArriveWhileACardIsHalfFilled() {
        val line = line()
        line.arrive(dialog("live", 1, blocks = true))
        line.setDraft("live", "half filled")
        line.arrive(chat("chat", 2))
        line.arrive(approval("ask", 3))
        // Nothing covers the open card, and its words are still there.
        assertEquals("live", line.openId())
        assertEquals("half filled", line.draft("live"))
        assertEquals(listOf("live", "chat", "ask"), identities(line))
        assertEquals("1 of 3", "${line.place("live")} of ${line.openableCount()}")
        // All three follow in order.
        assertEquals("chat", line.next()?.identity)
        assertEquals("ask", line.next()?.identity)
        assertEquals("live", line.next()?.identity)
    }

    @Test fun answeringACardOpensTheNextAndLeavesItWaitingForOneSend() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.setPick("q1", "yes")
        assertEquals("q2", line.answer("q1", pick = "yes")?.identity)
        assertEquals(CardState.ANSWERED, line.item("q1")?.state)
        assertEquals(1, line.place("q2"))
        assertEquals(1, line.openableCount())
        assertEquals(listOf("q1"), line.pending().map { it.identity })
        assertEquals("yes", line.pending().single().pick)
    }

    @Test fun severalAnsweredCardsGoOutWithOneSend() {
        val line = line()
        line.arrive(approval("a1", 1))
        line.arrive(approval("a2", 2))
        line.arrive(approval("a3", 3))
        line.answer("a1", pick = "yes")
        line.answer("a2", pick = "no")
        assertEquals(listOf("a1", "a2"), line.pending().map { it.identity })
        val sent = line.sendAll()
        assertEquals(listOf("a1", "a2"), sent.map { it.identity })
        assertEquals(listOf("a3"), identities(line))
        assertTrue(line.pending().isEmpty())
        assertEquals("a3", line.openId())
    }

    @Test fun aCardAnsweredElsewhereLeavesTheLine() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.remove("q1")
        assertEquals(listOf("q2"), identities(line))
        assertEquals("q2", line.openId())
    }

    @Test fun aGoneOpenCardPassesToTheNextOne() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.remove("q1")
        assertNotNull(line.open())
        assertEquals("q2", line.openId())
    }

    @Test fun theShownCardIsTheOpenOneUntilItGoesAndThenTheNextWaitingOne() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        assertEquals("q1", line.shown()?.identity)
        // q1's source went away while it was open: it keeps its place in the line, but it is no longer the
        // card on screen, so the next question takes the display.
        line.markGone("q1")
        assertEquals("q1", line.openId())
        assertTrue(line.item("q1")!!.gone)
        assertEquals("q2", line.shown()?.identity)
    }

    @Test fun anAnsweredCardIsNotOpenedByNext() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        line.answer("q1", pick = "yes")
        assertEquals("q2", line.openId())
        assertEquals("q3", line.next()?.identity)
        // q1 waits for its Send, so it is not in the openable line.
        assertEquals(2, line.openableCount())
        assertEquals(0, line.place("q1"))
    }

    @Test fun openingACardKeepsItsPlaceUntilItIsAnsweredOrSkipped() {
        val line = line()
        line.arrive(chat("q1", 1))
        line.arrive(chat("q2", 2))
        line.arrive(chat("q3", 3))
        line.open("q2")
        line.arrive(dialog("q4", 4))
        // The blocking card sorts ahead of the rest; the open card keeps its index, so its place stays.
        assertEquals(listOf("q4", "q2", "q1", "q3"), identities(line))
        assertEquals("q2", line.openId())
        assertEquals(2, line.place("q2"))
    }
}
