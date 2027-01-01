package com.billmongan.herdrdroid.questions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd-async-questions-1231 part 7: the feed that files the three sources into one line per pane. */
class CardLineFeedTest {
    private var now = 1_000L
    private fun feed() = CardLineFeed { now }

    private fun identities(feed: CardLineFeed, key: String) = feed.line(key).order().map { it.identity }
    private const val PANE = "p1"
    private const val KEY = "srv|$PANE"

    @Test fun aChatQuestionArrivesBehindTheOpenDialogAndNextOpensIt() {
        val feed = feed()
        assertTrue(feed.fileDialog(KEY, PANE, "May I delete the build?", since = 1))
        assertTrue(feed.fileChat(KEY, PANE, "Should I write the README too?", since = 2))
        assertEquals(listOf("$PANE|mayideletethebuild", "$PANE|shouldiwrotethereadmetoo"), identities(feed, KEY))
        assertEquals("$PANE|mayideletethebuild", feed.line(KEY).openId())
        assertEquals("1 of 2", "${feed.line(KEY).place(feed.line(KEY).openId()!!)} of ${feed.line(KEY).openableCount()}")
        assertTrue(feed.nextCard(KEY))
        assertEquals("$PANE|shouldiwrotethereadmetoo", feed.line(KEY).openId())
    }

    @Test fun aDialogThatLeavesTheScreenKeepsItsWordsAndIsNotAnsweredAgain() {
        val feed = feed()
        feed.fileDialog(KEY, PANE, "Ship it?", since = 1)
        feed.line(KEY).setDraft("$PANE|shipit", "almost")
        // The dialog went away while it was the open card.
        assertTrue(feed.fileDialog(KEY, PANE, null, since = 2))
        val open = feed.line(KEY).open()
        assertNotNull(open)
        assertTrue(open!!.gone)
        assertEquals("almost", open.draft)
        // Still shown, but not counted and not answerable.
        assertEquals(0, feed.line(KEY).openableCount())
        assertNull(feed.line(KEY).confirm(open.identity, open.generation))
        assertNull(feed.line(KEY).answer(open.identity, pick = "yes"))
        // A card that follows can be opened by Next.
        feed.fileChat(KEY, PANE, "While I wait, should I commit?", since = 3)
        assertTrue(feed.nextCard(KEY))
        assertEquals("$PANE|whileiwaitshouldicommit", feed.line(KEY).openId())
    }

    @Test fun aNewerQuestionOfTheSamePaneGoesBehindTheOpenOne() {
        val feed = feed()
        feed.fileDialog(KEY, PANE, "First?", since = 1)
        assertEquals("$PANE|first", feed.line(KEY).openId())
        feed.fileDialog(KEY, PANE, "Second?", since = 2)
        // The first keeps its place and is marked gone; the second waits.
        assertEquals(listOf("$PANE|first", "$PANE|second"), identities(feed, KEY))
        assertEquals("$PANE|first", feed.line(KEY).openId())
        assertTrue(feed.line(KEY).item("$PANE|first")!!.gone)
        assertEquals("$PANE|second", feed.line(KEY).openable().single().identity)
    }

    @Test fun aChatQuestionStaysUntilItIsWithdrawn() {
        val feed = feed()
        feed.fileChat(KEY, PANE, "Choose one", since = 1)
        assertEquals("$PANE|chooseone", feed.line(KEY).openId())
        // Nothing newer in that chat, nothing settled: it waits.
        assertFalse(feed.fileChat(KEY, PANE, "Choose one", since = 1))
        assertEquals("$PANE|chooseone", feed.line(KEY).openId())
        // You wrote something newer, so the question left.
        assertTrue(feed.fileChat(KEY, PANE, null, since = 2))
        assertNull(feed.line(KEY).open())
    }

    @Test fun anApprovalJoinsTheSameLineAndSortsBehindABlockingDialog() {
        val feed = feed()
        feed.fileApprovals(KEY, listOf(CardApproval("ask|a1|d1", since = 1), CardApproval("ask|a2|d2", since = 2)))
        feed.fileDialog(KEY, PANE, "Delete everything?", since = 3)
        assertEquals(listOf("$PANE|deleteeverything", "ask|a1|d1", "ask|a2|d2"), identities(feed, KEY))
        assertEquals("$PANE|deleteeverything", feed.line(KEY).openId())
    }

    @Test fun anAnsweredApprovalWaitsForOneSendAndLeavesWithIt() {
        val feed = feed()
        feed.fileApprovals(KEY, listOf(CardApproval("ask|a1|d1", since = 1)))
        val item = feed.line(KEY).open()!!
        assertTrue(feed.answer(KEY, item.identity, item.generation, pick = "yes"))
        assertEquals(listOf("ask|a1|d1"), feed.pending(KEY).map { it.identity })
        // The server's list no longer carries it, but the answer has not gone out yet.
        assertTrue(feed.fileApprovals(KEY, emptyList()))
        assertEquals(listOf("ask|a1|d1"), feed.pending(KEY).map { it.identity })
        assertEquals(listOf("ask|a1|d1"), feed.sendAll(KEY).map { it.identity })
        assertTrue(feed.pending(KEY).isEmpty())
    }

    @Test fun aTapCarriesTheIdentityOfTheCardItWasDrawnFor() {
        val feed = feed()
        feed.fileChat(KEY, PANE, "Pick one", since = 1)
        val drawn = feed.line(KEY).open()!!
        // The question was replaced between finger down and up: the card the tap aimed at is gone.
        feed.fileChat(KEY, PANE, "Pick one, again", since = 2)
        val moved = feed.line(KEY).item(drawn.identity)
        assertNotNull(moved)
        assertTrue(moved!!.gone)
        assertNull(feed.line(KEY).confirm(drawn.identity, drawn.generation))
        assertFalse(feed.answer(KEY, drawn.identity, drawn.generation, pick = "yes"))
        assertEquals("pickoneagain", feed.line(KEY).openable().single().identity.substringAfter("|"))
    }

    @Test fun skippingTheOnlyGoneCardDoesNotLoseItBeforeItIsDismissed() {
        val feed = feed()
        feed.fileDialog(KEY, PANE, "Old?", since = 1)
        feed.fileDialog(KEY, PANE, null, since = 2)
        val open = feed.line(KEY).open()!!
        assertTrue(open.gone)
        assertTrue(feed.dismiss(KEY, open.identity))
        assertNull(feed.line(KEY).open())
    }

    @Test fun everyChangeBumpsTheTickSoTheTwoViewsStayOnOneOpenCard() {
        val feed = feed()
        val start = feed.tick
        feed.fileDialog(KEY, PANE, "One?", since = 1)
        assertTrue(feed.tick > start)
        val afterOne = feed.tick
        feed.fileChat(KEY, PANE, "Two?", since = 2)
        assertTrue(feed.tick > afterOne)
    }
}
