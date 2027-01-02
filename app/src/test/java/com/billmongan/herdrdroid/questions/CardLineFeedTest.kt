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

    private fun identities(feed: CardLineFeed, lineKey: String) = feed.line(lineKey).order().map { it.identity }
    private val pane = "p1"
    private val key = "srv|$pane"

    @Test fun aChatQuestionArrivesBehindTheOpenDialogAndWaitsItsTurn() {
        val feed = feed()
        assertTrue(feed.fileDialog(key, pane, "May I delete the build?", since = 1))
        assertTrue(feed.fileChat(key, pane, "Should I write the README too?", since = 2))
        assertEquals(listOf("$pane|MayIdeletethebuild", "$pane|ShouldIwritetheREADMEtoo"), identities(feed, key))
        assertEquals("$pane|MayIdeletethebuild", feed.line(key).openId())
        assertEquals("1 of 2", "${feed.line(key).place(feed.line(key).openId()!!)} of ${feed.line(key).openableCount()}")
        // The open one is not answered, so the second waits: nothing opens it in its place.
        assertEquals("$pane|MayIdeletethebuild", feed.line(key).shown()?.identity)
    }

    @Test fun twoQuestionsThatDifferOnlyInCaseAreNotOneCard() {
        val feed = feed()
        feed.fileDialog(key, pane, "Use /tmp/Foo?", since = 1)
        feed.fileChat(key, pane, "Use /tmp/foo?", since = 2)
        // The path's case is the whole difference, so the two asks are two cards.
        assertEquals(listOf("$pane|UsetmpFoo", "$pane|Usetmpfoo"), identities(feed, key))
        assertEquals(2, feed.line(key).openableCount())
    }

    @Test fun theSameQuestionFromTwoSourcesIsOneCard() {
        val feed = feed()
        feed.fileDialog(key, pane, "Ship it?", since = 1)
        assertFalse(feed.fileChat(key, pane, "Ship it?", since = 2))
        assertEquals(listOf("$pane|Shipit"), identities(feed, key))
    }

    @Test fun aDialogThatLeavesTheScreenKeepsItsWordsAndIsNotAnsweredAgain() {
        val feed = feed()
        feed.fileDialog(key, pane, "Ship it?", since = 1)
        feed.line(key).setDraft("$pane|Shipit", "almost")
        // The dialog went away while it was the open card.
        assertTrue(feed.fileDialog(key, pane, null, since = 2))
        val open = feed.line(key).open()
        assertNotNull(open)
        assertTrue(open!!.gone)
        assertEquals("almost", open.draft)
        // Still shown, but not counted and not answerable.
        assertEquals(0, feed.line(key).openableCount())
        assertNull(feed.line(key).confirm(open.identity, open.generation))
        assertNull(feed.line(key).answer(open.identity, pick = "yes"))
        // A card that follows can still be shown once the gone one leaves the screen.
        feed.fileChat(key, pane, "While I wait, should I commit?", since = 3)
        assertEquals("$pane|WhileIwaitshouldIcommit", feed.line(key).shown()?.identity)
        assertEquals(1, feed.line(key).openableCount())
    }

    @Test fun aNewerQuestionOfTheSamePaneGoesBehindTheOpenOne() {
        val feed = feed()
        feed.fileDialog(key, pane, "First?", since = 1)
        assertEquals("$pane|First", feed.line(key).openId())
        feed.fileDialog(key, pane, "Second?", since = 2)
        // The first keeps its place and is marked gone; the second waits.
        assertEquals(listOf("$pane|First", "$pane|Second"), identities(feed, key))
        assertEquals("$pane|First", feed.line(key).openId())
        assertTrue(feed.line(key).item("$pane|First")!!.gone)
        assertEquals("$pane|Second", feed.line(key).openable().single().identity)
    }

    @Test fun aChatQuestionStaysUntilItIsWithdrawn() {
        val feed = feed()
        feed.fileChat(key, pane, "Choose one", since = 1)
        assertEquals("$pane|Chooseone", feed.line(key).openId())
        // Nothing newer in that chat, nothing settled: it waits.
        assertFalse(feed.fileChat(key, pane, "Choose one", since = 1))
        assertEquals("$pane|Chooseone", feed.line(key).openId())
        // You wrote something newer, so the question left.
        assertTrue(feed.fileChat(key, pane, null, since = 2))
        assertNull(feed.line(key).open())
    }

    @Test fun aBlockingDialogNeverCoversTheOpenCardAndWaitsAheadOfTheOthers() {
        val feed = feed()
        feed.fileApprovals(key, listOf(CardApproval("ask|a1|d1", since = 1), CardApproval("ask|a2|d2", since = 2)))
        assertTrue(feed.fileDialog(key, pane, "Delete everything?", since = 3))
        // The first approval stays open where it is; the blocking dialog waits ahead of the other one.
        assertEquals(listOf("ask|a1|d1", "$pane|Deleteeverything", "ask|a2|d2"), identities(feed, key))
        assertEquals("ask|a1|d1", feed.line(key).openId())
    }

    @Test fun anAnsweredApprovalWaitsForOneSendAndLeavesWithIt() {
        val feed = feed()
        feed.fileApprovals(key, listOf(CardApproval("ask|a1|d1", since = 1)))
        val item = feed.line(key).open()!!
        assertTrue(feed.answer(key, item.identity, item.generation, pick = "yes"))
        assertEquals(listOf("ask|a1|d1"), feed.pending(key).map { it.identity })
        // The server's list no longer carries it, but the answer has not gone out yet.
        assertTrue(feed.fileApprovals(key, emptyList()))
        assertEquals(listOf("ask|a1|d1"), feed.pending(key).map { it.identity })
        assertEquals(listOf("ask|a1|d1"), feed.sendAll(key).map { it.identity })
        assertTrue(feed.pending(key).isEmpty())
    }

    @Test fun aTapCarriesTheIdentityOfTheCardItWasDrawnFor() {
        val feed = feed()
        feed.fileChat(key, pane, "Pick one", since = 1)
        val drawn = feed.line(key).open()!!
        // The question was replaced between finger down and up: the card the tap aimed at is gone.
        feed.fileChat(key, pane, "Pick one, again", since = 2)
        val moved = feed.line(key).item(drawn.identity)
        assertNotNull(moved)
        assertTrue(moved!!.gone)
        assertNull(feed.line(key).confirm(drawn.identity, drawn.generation))
        assertFalse(feed.answer(key, drawn.identity, drawn.generation, pick = "yes"))
        assertEquals("Pickoneagain", feed.line(key).openable().single().identity.substringAfter("|"))
    }

    @Test fun skippingTheOnlyGoneCardDoesNotLoseItBeforeItIsDismissed() {
        val feed = feed()
        feed.fileDialog(key, pane, "Old?", since = 1)
        feed.fileDialog(key, pane, null, since = 2)
        val open = feed.line(key).open()!!
        assertTrue(open.gone)
        assertTrue(feed.dismiss(key, open.identity))
        assertNull(feed.line(key).open())
    }

    @Test fun everyChangeBumpsTheTickSoTheTwoViewsStayOnOneOpenCard() {
        val feed = feed()
        val start = feed.tick
        feed.fileDialog(key, pane, "One?", since = 1)
        assertTrue(feed.tick > start)
        val afterOne = feed.tick
        feed.fileChat(key, pane, "Two?", since = 2)
        assertTrue(feed.tick > afterOne)
    }

    @Test fun aQueueRowHidesTheChatCardWithTheSameWords() {
        val feed = feed()
        assertTrue(feed.fileChat(key, pane, "Ship it?", since = 1))
        val row = CardQueue("qn|srv|QN-00000001|abc", since = 2, blocks = false, title = "Ship it?")
        assertTrue(feed.fileQueue(key, listOf(row)))
        // One card, and it is the queue's own: the agent waits on that request, so the answer goes to it.
        assertEquals(listOf(row.identity), identities(feed, key))
        assertEquals(CardSource.QUEUE, feed.line(key).open()!!.source)

        // Answer once, then refresh twice: the still-open queue row never becomes a second question.
        val item = feed.line(key).open()!!
        assertTrue(feed.answer(key, item.identity, item.generation, pick = "yes"))
        repeat(2) {
            assertFalse(feed.fileChat(key, pane, null, since = 3L + it))
            assertFalse(feed.fileQueue(key, listOf(row)))
        }
        assertEquals(listOf(row.identity), identities(feed, key))
        assertEquals(CardState.ANSWERED, feed.line(key).item(row.identity)!!.state)
    }

    @Test fun aQueueRowThatArrivesFirstStillHidesTheChatCopy() {
        val feed = feed()
        val row = CardQueue("qn|srv|QN-00000002|def", since = 1, blocks = false, title = "Go now?")
        assertTrue(feed.fileQueue(key, listOf(row)))
        assertFalse(feed.fileChat(key, pane, "Go now?", since = 2))
        assertEquals(listOf(row.identity), identities(feed, key))
        assertEquals(1, feed.line(key).openableCount())
        assertEquals(CardSource.QUEUE, feed.line(key).open()!!.source)

        val item = feed.line(key).open()!!
        assertTrue(feed.answer(key, item.identity, item.generation, pick = "yes"))
        repeat(2) {
            assertFalse(feed.fileChat(key, pane, "Go now?", since = 3L + it))
            assertFalse(feed.fileQueue(key, listOf(row)))
        }
        assertEquals(listOf(row.identity), identities(feed, key))
        assertEquals(CardState.ANSWERED, feed.line(key).item(row.identity)!!.state)
    }

    @Test fun aQueueRowJoinsTheLiveDialogAndReturnsUnderItsOwnIdentityAfterTheAnswer() {
        val feed = feed()
        assertTrue(feed.fileDialog(key, pane, "Ship it?", since = 1))
        val row = CardQueue("qn|srv|QN-00000003|ghi", since = 2, blocks = false, title = "Ship it?")
        assertFalse(feed.fileQueue(key, listOf(row)))
        assertEquals(listOf("$pane|Shipit"), identities(feed, key))
        // The real menu on the screen keeps the card while the dialog is open.
        assertEquals(CardSource.DIALOG, feed.line(key).open()!!.source)

        val item = feed.line(key).open()!!
        assertTrue(feed.answer(key, item.identity, item.generation, pick = "yes"))
        // The dialog leaves the screen; the server still lists the row, so the queue card may show again.
        feed.fileDialog(key, pane, null, since = 3)
        assertTrue(feed.fileQueue(key, listOf(row)))
        repeat(2) {
            feed.fileDialog(key, pane, null, since = 4L + it)
            assertFalse(feed.fileQueue(key, listOf(row)))
        }
        assertEquals(setOf("$pane|Shipit", row.identity), identities(feed, key).toSet())
        assertEquals(1, feed.line(key).openableCount())
        assertEquals(row.identity, feed.line(key).shown()?.identity)
        assertEquals(CardSource.QUEUE, feed.line(key).shown()?.source)
    }

    @Test fun twoQuestionsWithDifferentWordsStayTwoCards() {
        val feed = feed()
        feed.fileChat(key, pane, "Ship it?", since = 1)
        feed.fileQueue(key, listOf(CardQueue("qn|srv|QN-00000004|jkl", since = 2, blocks = false, title = "Go now?")))
        assertEquals(2, feed.line(key).openableCount())
        assertEquals(setOf("$pane|Shipit", "qn|srv|QN-00000004|jkl"), identities(feed, key).toSet())
    }

    @Test fun aPrivateQueueRowNeverMergesWithTheChatQuestion() {
        val feed = feed()
        feed.fileChat(key, pane, "Ship it?", since = 1)
        val row = CardQueue("qn|srv|QN-00000005|mno", since = 2, blocks = false, title = "Ship it?", private = true)
        feed.fileQueue(key, listOf(row))
        assertEquals(listOf("$pane|Shipit", row.identity), identities(feed, key))
        assertEquals(2, feed.line(key).openableCount())
    }

    @Test fun aSecondQueueRowWithTheSameWordsIsItsOwnOpenCard() {
        val feed = feed()
        val a = CardQueue("qn|srv|QN-00000006|pqr", since = 1, blocks = false, title = "Ship it?")
        val b = CardQueue("qn|srv|QN-00000007|stu", since = 2, blocks = false, title = "Ship it?")
        assertTrue(feed.fileQueue(key, listOf(a)))
        val first = feed.line(key).open()!!
        assertTrue(feed.answer(key, first.identity, first.generation, pick = "yes"))
        // A different request under the same words is a second question, never a join on the first one.
        assertTrue(feed.fileQueue(key, listOf(b)))
        assertEquals(1, feed.line(key).openableCount())
        assertEquals(b.identity, feed.line(key).shown()?.identity)
        assertEquals(CardSource.QUEUE, feed.line(key).shown()?.source)
    }

    @Test fun twoOpenQueueRowsWithTheSameWordsAreTwoCards() {
        val feed = feed()
        val a = CardQueue("qn|srv|QN-00000008|vwx", since = 1, blocks = false, title = "Ship it?")
        val b = CardQueue("qn|srv|QN-00000009|yza", since = 2, blocks = false, title = "Ship it?")
        assertTrue(feed.fileQueue(key, listOf(a, b)))
        assertEquals(2, feed.line(key).openableCount())
        assertEquals(setOf(a.identity, b.identity), identities(feed, key).toSet())
    }

    @Test fun aHoldsWorkQueueCardSortsFirstAndAPrivateOneHasNoWordsInItsIdentity() {
        val feed = feed()
        feed.fileQueue(key, listOf(
            CardQueue("$pane|Later", since = 2, blocks = false, title = "Later?"),
            CardQueue("qn|QN-00000001", since = 3, blocks = true, title = "")))
        // The first arrival stays open where it is; the blocking card waits behind it, ahead of nothing older.
        assertEquals(listOf("$pane|Later", "qn|QN-00000001"), identities(feed, key))
    }

    @Test fun aQueueCardLeavesWhenTheQueueDropsItUnlessItWaitsForItsSend() {
        val feed = feed()
        feed.fileQueue(key, listOf(CardQueue("$pane|Shipit", since = 1, blocks = false, title = "Ship it?")))
        val item = feed.line(key).open()!!
        assertTrue(feed.answer(key, item.identity, item.generation, pick = "yes"))
        // Answered: the queue dropping it changes nothing until its one Send goes out.
        assertFalse(feed.fileQueue(key, emptyList()))
        assertEquals(listOf("$pane|Shipit"), feed.pending(key).map { it.identity })
        assertEquals(listOf("$pane|Shipit"), feed.sendAll(key).map { it.identity })
        assertTrue(identities(feed, key).isEmpty())
    }

    @Test fun withdrawalLeavesNoCardOrNavigation() {
        val f = feed()
        val line = f.line(key)
        f.fileDialog(key, pane, "First?", 1)
        assertEquals(1, line.openableCount())
        f.fileDialog(key, pane, null, 2)
        assertNull(line.shown())
        assertNull(f.retire(key, line.open()!!, false))
        assertNull(line.open())
        assertEquals(0, line.openableCount())
    }

    @Test fun keepLatestWordsAndPickUntilThereIsRoom() {
        val f = feed()
        val card = CardLineFeed.CardChat("one", "First?", 1, "old")
        f.fileChatList(key, listOf(card))
        f.fileChatList(key, listOf(card.copy(draft = "new", pick = "blue")))
        f.fileChatList(key, emptyList())
        val gone = f.line(key).open()!!
        assertNull(f.retire(key, gone, false))
        assertEquals("new\nblue", f.unsent(f.line(key).open()!!))
        assertEquals("new\nblue", f.retire(key, gone, true))
        assertNull(f.line(key).open())
    }

    @Test fun aDelayedWithdrawalCannotTakeTheReturningCard() {
        val f = feed()
        f.fileDialog(key, pane, "First?", 1)
        f.line(key).setDraft(f.line(key).openId()!!, "mine")
        f.fileDialog(key, pane, null, 2)
        val gone = f.line(key).open()!!
        f.fileDialog(key, pane, "First?", 3)
        assertNull(f.retire(key, gone, true))
        assertEquals(gone.identity, f.line(key).shown()!!.identity)
        assertEquals("mine", f.line(key).shown()!!.draft)
    }

    @Test fun theSecondQuestionTakesTheFirstOnesPlace() {
        val f = feed()
        f.fileDialog(key, pane, "First?", 1)
        f.fileChat(key, pane, "Second?", 2)
        assertEquals(2, f.line(key).openableCount())
        f.fileDialog(key, pane, null, 3)
        f.retire(key, f.line(key).open()!!, true)
        assertEquals("Second?", f.line(key).shown()!!.title)
        assertEquals(1, f.line(key).openableCount())
    }

    @Test fun confirmedDialogMustLeaveBeforeTheSameWordsCanBeAnsweredAgain() {
        val feed = feed()
        feed.fileDialog(key, pane, "Which color?", since = 1)
        val old = feed.line(key).shown()!!
        assertTrue(feed.answer(key, old.identity, old.generation, pick = "blue"))
        feed.fileDialog(key, pane, null, since = 2)
        feed.fileDialog(key, pane, old.title, since = 3)
        assertNull(feed.line(key).shown())
        assertFalse(feed.answer(key, old.identity, old.generation, pick = "red"))
        feed.dialogSent(key, old.identity) {}
        feed.fileDialog(key, pane, old.title, since = 4)
        assertNull(feed.line(key).shown())
        feed.fileDialog(key, pane, null, since = 5)
        feed.fileDialog(key, pane, old.title, since = 6)
        val fresh = checkNotNull(feed.line(key).shown())
        assertEquals(6L, fresh.since)
        assertNull(fresh.pick)
        assertFalse(feed.answer(key, old.identity, old.generation, pick = "red"))
        assertTrue(feed.answer(key, fresh.identity, fresh.generation, pick = "green"))
    }

    @Test fun retireNeverReusesTheGenerationOfAnOldTap() {
        val feed = feed()
        feed.fileDialog(key, pane, "Which color?", since = 1)
        val old = feed.line(key).shown()!!
        feed.fileDialog(key, pane, null, since = 2)
        feed.retire(key, feed.line(key).item(old.identity)!!, true)
        feed.fileDialog(key, pane, old.title, since = 3)
        assertNull(feed.line(key).confirm(old.identity, old.generation))
    }
}
