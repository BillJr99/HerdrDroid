package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.8: the Questions view's list: grouping, order, and staying still while it updates live. */
class QuestionsAggregatorTest {
    private var now = 1_000_000L
    private val agg = QuestionsAggregator { now }

    private fun pane(id: String, agent: String = "claude", terminal: String = "t-$id", session: String? = null) =
        Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = terminal, sessionId = session)
    private fun src(server: String, id: String, current: Boolean = server == "open", label: String = server.replaceFirstChar { it.uppercase() },
        p: Pane = pane(id)) = QuestionSource(server, label, current, p)
    private fun prompt(q: String, vararg options: String) = Prompt(q, options.mapIndexed { i, o -> Choice(o, "${i + 1}", false) })

    @Test fun aBriefMuseBlockDoesNotFlashOrLeaveAnAnsweredCard() {
        val muse = src("open", "m", p = pane("m", "muse"))
        agg.update(listOf(muse))
        assertEquals(listOf(muse), agg.due(5_000))
        assertEquals(0, agg.openCount())
        agg.applyRead(muse, QuestionRead(null, null))
        now += QuestionsAggregator.SETTLE_MS - 1
        assertTrue(agg.entries().isEmpty())
        agg.update(emptyList())
        assertTrue(agg.entries().isEmpty())
        agg.update(listOf(muse))
        agg.applyRead(muse, null)
        assertEquals(0, agg.openCount())
        now += QuestionsAggregator.SETTLE_MS
        assertEquals(EntryState.UNREAD, agg.entries().single().state)
        agg.update(emptyList())
        agg.update(listOf(muse))
        val real = prompt("Choose a file?", "First", "Second")
        agg.applyRead(muse, QuestionRead(real, Any()))
        assertEquals(real, agg.entries().single().prompt)
        assertEquals(1, agg.openCount())
    }

    @Test fun aChangedStreamDropsOldButtonsButCannotAuthorizeAnAnswerOrDisplaceAHold() {
        val s = src("open", "p1")
        val first = prompt("First?", "Yes", "No")
        val second = prompt("Second?", "Yes", "No")
        val old = QuestionRead(first, Any())
        agg.update(listOf(s))
        agg.applyRead(s, old)
        val late = agg.beginRead(s.key)
        assertFalse(agg.changedOnScreen(s.key, s.pane, first))
        assertFalse(agg.changedOnScreen(s.key, pane("p1", terminal = "replacement"), second))
        agg.hold(s.key)
        assertFalse(agg.changedOnScreen(s.key, s.pane, second))
        agg.release(s.key)
        assertTrue(agg.changedOnScreen(s.key, s.pane, second))
        agg.applyRead(s, old, late)
        assertEquals(EntryState.READING, agg.entry(s.key)?.state)
        assertEquals(null, agg.entry(s.key)?.target)
        assertEquals(listOf(s), agg.due(5_000))
        agg.applyRead(s, QuestionRead(second, Any()))
        assertEquals(second, agg.entry(s.key)?.prompt)
    }

    @Test fun aNewWaitingPanePrecedesRechecksAndSpeculativeReadsWithoutReorderingCards() {
        val known = src("open", "known")
        val candidate = src("open", "working").copy(candidate = true)
        val waiting = src("other", "fresh")
        agg.update(listOf(known))
        agg.applyRead(known, QuestionRead(prompt("Ready?", "Yes", "No"), null))
        now += 6_000
        agg.update(listOf(known, candidate, waiting))
        assertEquals(listOf(waiting, known, candidate), agg.due(5_000))
    }

    @Test fun rereadDuringRevealSupersedesTheCollapsedIndicator() {
        val source = src("open", "p1")
        agg.update(listOf(source))
        val old = agg.beginRead(source.key)
        agg.reread(source.key)
        agg.applyRead(source, QuestionRead(prompt("Queued"), null), old)
        assertEquals(listOf(source), agg.due(5_000))
        agg.applyRead(source, QuestionRead(prompt("Proceed?", "Yes"), Any()))
        assertEquals("Proceed?", agg.entries().single().prompt?.question)
    }

    @Test fun anUnreadCandidatePromotedToBlockedIsReadImmediately() {
        val candidate = src("open", "p1").copy(candidate = true)
        agg.update(listOf(candidate))
        agg.applyRead(candidate, QuestionRead(null, null))
        assertTrue(agg.entries().isEmpty())
        val blocked = candidate.copy(candidate = false)
        agg.update(listOf(blocked))
        assertEquals(EntryState.READING, agg.entries().single().state)
        assertEquals(listOf(blocked), agg.due(5_000))
    }

    @Test fun replacementConnectionInvalidatesTargetsAndInFlightReads() {
        val connected = src("open", "p1").copy(connection = Any())
        val ready = QuestionRead(prompt("Continue?", "Yes"), Any())
        agg.update(listOf(connected))
        agg.applyRead(connected, ready)
        val late = agg.beginRead(connected.key)
        val replacement = connected.copy(connection = Any())
        agg.update(listOf(replacement))
        agg.applyRead(connected, ready, late)
        assertNull(agg.entries().single().target)
        assertEquals(EntryState.READING, agg.entries().single().state)
        assertEquals(listOf(replacement), agg.due(5_000))
    }

    @Test fun anUnavailableReadDoesNotDelayRetryOfAnExistingQuestion() {
        val connected = src("open", "p1")
        agg.update(listOf(connected))
        agg.applyRead(connected, QuestionRead(prompt("Continue?", "Yes"), Any()))
        now += 5_000
        agg.applyRead(connected, null)
        assertEquals(EntryState.READY, agg.entries().single().state)
        assertEquals(listOf(connected), agg.due(5_000))
    }

    @Test fun noPanesNeedingYouIsAnEmptyList() {
        agg.update(emptyList())
        assertTrue(agg.entries().isEmpty())
        assertEquals(0, agg.openCount())
    }

    @Test fun groupsByServerOpenFirstThenOldestWaitingFirst() {
        agg.update(listOf(src("open", "b")))
        now += 10_000
        agg.update(listOf(src("open", "b"), src("zeta", "z1"), src("alpha", "a1"), src("open", "a")))
        now += 10_000
        agg.update(listOf(src("open", "b"), src("zeta", "z1"), src("alpha", "a1"), src("open", "a"), src("alpha", "a0")))
        assertEquals(listOf("open|b", "open|a", "alpha|a1", "alpha|a0", "zeta|z1"), agg.entries().map { it.key })
        assertEquals(5, agg.openCount())
        assertTrue(agg.entries().all { it.state == EntryState.READING })
    }

    @Test fun anEntryAppearsOnANewBlockedStateAndShowsItsConfirmedQuestion() {
        agg.update(emptyList())
        val s = src("open", "p1")
        agg.update(listOf(s))
        assertEquals(EntryState.READING, agg.entry(s.key)?.state)
        assertEquals(listOf(s), agg.due(5_000))
        val target = Any()
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), target))
        val e = agg.entry(s.key)!!
        assertEquals(EntryState.READY, e.state)
        assertEquals("Run it?", e.prompt?.question)
        assertEquals(target, e.target)
        assertTrue("just read", agg.due(5_000).isEmpty())
        now += 5_000
        assertEquals(listOf(s), agg.due(5_000))
    }

    @Test fun anEntryDisappearsWhenItsPaneStopsNeedingYouAfterShowingAnswered() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        now += 1_000
        agg.update(emptyList())
        val e = agg.entry(s.key)!!
        assertEquals(EntryState.ANSWERED, e.state)
        assertNull("no answers on an answered entry", e.target)
        assertEquals(0, agg.openCount())
        now += QuestionsAggregator.ANSWERED_SHOW_MS - 1
        agg.update(emptyList())
        assertEquals(EntryState.ANSWERED, agg.entry(s.key)?.state)
        now += 1
        agg.update(emptyList())
        assertNull(agg.entry(s.key))
    }

    @Test fun aDialogThatClosesBetweenTheListAndTheReadIsAnsweredNotRefilled() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        // herdr still says blocked, but the screen shows no question now: its dialog closed.
        now += 5_000
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(null, null))
        assertEquals(EntryState.ANSWERED, agg.entry(s.key)?.state)
        assertNull(agg.entry(s.key)?.target)
        // A read that started before still can't bring its buttons back.
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        assertEquals(EntryState.ANSWERED, agg.entry(s.key)?.state)
    }

    @Test fun aPaneThatNeverShowedAQuestionSaysItCouldntBeRead() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(null, null))
        now += QuestionsAggregator.SETTLE_MS
        agg.applyRead(s, QuestionRead(null, null))
        assertEquals(EntryState.UNREAD, agg.entry(s.key)?.state)
        // Never a question: when the pane stops needing you it simply goes.
        agg.update(emptyList())
        assertNull(agg.entry(s.key))
    }

    /** 2.2.33: an agent can say it waits for a few seconds and then work on, with nothing on its screen that asks. */
    @Test fun aPaneThatWaitsOnlyForAMomentIsNeverCalledUnreadable() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(null, null))
        assertEquals(EntryState.READING, agg.entry(s.key)?.state)
        assertTrue("not read again at once", agg.due(QuestionsFeed.REREAD_MS).isEmpty())
        now += 3_000
        agg.update(emptyList())
        assertNull("working again: the row goes, with no \"Answered\"", agg.entry(s.key))
        // It stays blocked: the next read, one wait later, says so.
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(null, null))
        now += QuestionsFeed.REREAD_MS
        assertEquals(listOf(s), agg.due(QuestionsFeed.REREAD_MS))
        agg.applyRead(s, QuestionRead(null, null))
        assertEquals(EntryState.UNREAD, agg.entry(s.key)?.state)
    }

    @Test fun aFailedReadKeepsWhatIsShown() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        agg.applyRead(s, null)
        assertEquals(EntryState.READY, agg.entry(s.key)?.state)
    }

    @Test fun anOccupantChangeStartsAgainAndAStaleReadIsIgnored() {
        val old = src("open", "p1")
        agg.update(listOf(old))
        agg.applyRead(old, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        now += 30_000
        // Another agent session in the same pane.
        val replaced = src("open", "p1", p = pane("p1", terminal = "t-other"))
        agg.update(listOf(replaced))
        val e = agg.entry(replaced.key)!!
        assertEquals(EntryState.READING, e.state)
        assertNull(e.prompt)
        assertNull(e.target)
        assertEquals(now, e.since)
        assertEquals("the entry says the pane changed hands", QuestionsAggregator.OCCUPANT_NOTE, e.note)
        // The read made for the old occupant lands late: ignored.
        agg.applyRead(old, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        assertEquals(EntryState.READING, agg.entry(replaced.key)?.state)
        agg.applyRead(replaced, QuestionRead(prompt("Delete it?", "Yes", "No"), Any()))
        assertEquals("Delete it?", agg.entry(replaced.key)?.prompt?.question)
    }

    @Test fun aNewQuestionInTheSamePaneStartsItsOwnWait() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("First?", "Yes", "No"), Any()))
        val first = agg.entry(s.key)!!.since
        now += 20_000
        agg.applyRead(s, QuestionRead(prompt("First?", "Yes", "No").copy(selected = "2"), Any()))
        assertEquals("the highlight moved, same question", first, agg.entry(s.key)!!.since)
        now += 20_000
        agg.applyRead(s, QuestionRead(prompt("Second?", "Allow", "Deny"), Any()))
        assertEquals(now, agg.entry(s.key)!!.since)
        assertEquals("Second?", agg.entry(s.key)!!.prompt?.question)
    }

    @Test fun aHeldEntryIsNotRereadReorderedOrRemoved() {
        val a = src("open", "a")
        agg.update(listOf(a))
        val target = Any()
        agg.applyRead(a, QuestionRead(prompt("Run it?", "Yes", "No"), target))
        agg.hold(a.key)
        now += 60_000
        // While the tap is in flight the pane stops needing you and another question appears.
        agg.update(emptyList())
        agg.applyRead(a, QuestionRead(prompt("Something else?", "A", "B"), Any()))
        val held = agg.entry(a.key)!!
        assertEquals(EntryState.READY, held.state)
        assertEquals("Run it?", held.prompt?.question)
        assertEquals(target, held.target)
        assertTrue("never due while held", agg.due(0).isEmpty())
        agg.release(a.key)
        agg.update(emptyList())
        assertEquals(EntryState.ANSWERED, agg.entry(a.key)?.state)
    }

    @Test fun aNoteShowsOnItsEntryUntilANewQuestion() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        agg.note(s.key, "Not sent. Another agent or session is in this pane now.")
        assertEquals("Not sent. Another agent or session is in this pane now.", agg.entry(s.key)?.note)
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        assertEquals("the same question keeps it", "Not sent. Another agent or session is in this pane now.", agg.entry(s.key)?.note)
        agg.applyRead(s, QuestionRead(prompt("Other?", "A"), Any()))
        assertNull(agg.entry(s.key)?.note)
    }

    @Test fun anOlderReadFinishingAfterANewerOneDoesNotOverwriteIt() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        val older = agg.beginRead(s.key)
        val newer = agg.beginRead(s.key)
        agg.applyRead(s, QuestionRead(prompt("Second?", "Allow", "Deny"), "new"), newer)
        agg.applyRead(s, QuestionRead(prompt("First?", "Yes", "No"), "old"), older)
        assertEquals("Second?", agg.entry(s.key)?.prompt?.question)
        assertEquals("new", agg.entry(s.key)?.target)
        // Nor an older "no question" read: the newer question stays.
        val stale = agg.beginRead(s.key)
        agg.applyRead(s, QuestionRead(prompt("Third?", "A"), "third"), agg.beginRead(s.key))
        agg.applyRead(s, QuestionRead(null, null), stale)
        assertEquals(EntryState.READY, agg.entry(s.key)?.state)
        assertEquals("Third?", agg.entry(s.key)?.prompt?.question)
    }

    @Test fun unreadableQueueKeepsTextWithoutAReplyTargetUntilResolved() {
        val s = src("open", "p1", p = pane("p1", "codex"))
        val q = prompt("Where should I save it?", "Here", "Elsewhere").copy(codexQuestion = true, codexQueued = true)
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(q, "first"))
        repeat(2) {
            agg.applyRead(s, QuestionRead(null, null, unreadable = "Scrolled back"))
            val row = agg.entries().single()
            assertEquals(q.question, row.prompt?.question)
            assertTrue(row.prompt?.choices?.isEmpty() == true)
            assertNull(row.target)
        }
        agg.applyRead(s, QuestionRead(q, "fresh"))
        assertEquals("fresh", agg.entries().single().target)
        agg.applyRead(s, QuestionRead(null, null))
        assertEquals(0, agg.openCount())
    }

    @Test fun anUnreadablePaneSaysWhyAndIsReadOnlyAfterTheWait() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(null, null, unreadable = "The pane is scrolled back."))
        val e = agg.entry(s.key)!!
        assertEquals(EntryState.UNREAD, e.state)
        assertEquals("The pane is scrolled back.", e.note)
        assertTrue("not read again at once", agg.due(5_000).isEmpty())
        now += 5_000
        assertEquals(listOf(s), agg.due(5_000))
    }

    @Test fun aFailedFirstReadSaysSoAndWaitsBeforeTheNext() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, null)
        assertEquals(EntryState.UNREAD, agg.entry(s.key)?.state)
        assertEquals(QuestionsAggregator.READ_FAILED_NOTE, agg.entry(s.key)?.note)
        assertTrue(agg.due(5_000).isEmpty())
        // Read fine later: the question shows, the note goes.
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes"), Any()))
        assertEquals(EntryState.READY, agg.entry(s.key)?.state)
        assertNull(agg.entry(s.key)?.note)
    }

    @Test fun aDialogThatNeverReadTheSameTwiceIsNotTakenAsAnswered() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes", "No"), Any()))
        agg.applyRead(s, QuestionRead(null, null, timedOut = true))
        assertEquals(EntryState.READY, agg.entry(s.key)?.state)
        assertEquals("Run it?", agg.entry(s.key)?.prompt?.question)
        // Never shown: it says the question kept changing, with Open pane, and is read again only after the wait.
        val p2 = src("open", "p2")
        agg.update(listOf(s, p2))
        agg.applyRead(p2, QuestionRead(null, null, timedOut = true))
        assertEquals(EntryState.UNREAD, agg.entry(p2.key)?.state)
        assertEquals(QuestionsAggregator.KEPT_CHANGING_NOTE, agg.entry(p2.key)?.note)
        assertFalse(p2 in agg.due(5_000))
        now += 5_000
        assertTrue(p2 in agg.due(5_000))
        // Then it settles: the question shows, the note goes.
        agg.applyRead(p2, QuestionRead(prompt("Now?", "Yes"), Any()))
        assertEquals(EntryState.READY, agg.entry(p2.key)?.state)
        assertNull(agg.entry(p2.key)?.note)
    }

    @Test fun aCandidatePaneIsListedOnlyOnceItShowsAQuestion() {
        val c = QuestionSource("open", "Open", true, pane("omp1", agent = "omp"), candidate = true)
        agg.update(listOf(c))
        assertTrue(agg.entries().isEmpty())
        assertEquals(0, agg.openCount())
        assertEquals("but it is read", listOf(c), agg.due(5_000))
        agg.applyRead(c, QuestionRead(null, null))
        assertTrue("no question: never shown", agg.entries().isEmpty())
        now += 5_000
        agg.applyRead(c, QuestionRead(prompt("Allow tool: bash?", "Approve", "Deny"), Any()))
        assertEquals(listOf(c.key), agg.entries().map { it.key })
        assertEquals(1, agg.openCount())
        agg.update(emptyList())
        assertEquals(EntryState.ANSWERED, agg.entries().single().state)
    }

    @Test fun rebindPreservesGenerationAndWaitForSamePromptAndResetsBothForDifferentPrompt() {
        val conn1 = Any()
        val conn2 = Any()
        val conn3 = Any()
        val s1 = src("open", "p1").copy(connection = conn1)
        val firstPrompt = prompt("First?", "Yes", "No")
        agg.update(listOf(s1))
        agg.applyRead(s1, QuestionRead(firstPrompt, "t1"))
        val initial = agg.entry(s1.key)!!
        val initialGen = initial.generation
        val initialSince = initial.since

        // Connection change + same prompt (with highlight move): keeps generation and original wait time.
        now += 60_000
        val s2 = s1.copy(connection = conn2)
        agg.update(listOf(s2))
        assertEquals(EntryState.READING, agg.entry(s1.key)?.state)
        agg.applyRead(s2, QuestionRead(firstPrompt.copy(selected = "2"), "t2"))
        val afterSame = agg.entry(s1.key)!!
        assertEquals(EntryState.READY, afterSame.state)
        assertEquals("same prompt across rebind keeps generation", initialGen, afterSame.generation)
        assertEquals("same prompt across rebind keeps original wait", initialSince, afterSame.since)

        // Connection change + different prompt: gets a new generation and a fresh wait time.
        now += 60_000
        val s3 = s1.copy(connection = conn3)
        agg.update(listOf(s3))
        assertEquals(EntryState.READING, agg.entry(s1.key)?.state)
        val secondPrompt = prompt("Second?", "Allow", "Deny")
        agg.applyRead(s3, QuestionRead(secondPrompt, "t3"))
        val afterDifferent = agg.entry(s1.key)!!
        assertEquals(EntryState.READY, afterDifferent.state)
        assertTrue("different prompt across rebind gets a new generation", afterDifferent.generation != initialGen)
        assertEquals("different prompt across rebind starts a fresh wait", now, afterDifferent.since)
    }

    @Test fun rebindThenConfirmedEmptyRetiresIdentityAndStartsFreshWaitForNextPrompt() {
        val conn1 = Any()
        val conn2 = Any()
        val s1 = src("open", "p1").copy(connection = conn1)
        val firstPrompt = prompt("First?", "Yes", "No")
        agg.update(listOf(s1))
        agg.applyRead(s1, QuestionRead(firstPrompt, "t1"))
        val initial = agg.entry(s1.key)!!
        val initialGen = initial.generation

        // Rebind, then a confirmed empty read (QuestionRead(null, null)) while the pane stays listed.
        now += 60_000
        val s2 = s1.copy(connection = conn2)
        agg.update(listOf(s2))
        assertEquals(EntryState.READING, agg.entry(s1.key)?.state)
        agg.applyRead(s2, QuestionRead(null, null))
        val unread = agg.entry(s1.key)!!
        assertEquals(EntryState.UNREAD, unread.state)
        assertTrue("confirmed empty read after rebind retires the prior generation", unread.generation != initialGen)

        // Later a different prompt appears on the still-listed pane: new generation and fresh wait.
        now += 60_000
        val secondPrompt = prompt("Second?", "Allow", "Deny")
        agg.applyRead(s2, QuestionRead(secondPrompt, "t2"))
        val next = agg.entry(s1.key)!!
        assertEquals(EntryState.READY, next.state)
        assertTrue("next prompt after confirmed empty does not reuse initial generation", next.generation != initialGen)
        assertEquals("next prompt after confirmed empty starts a fresh wait", now, next.since)
    }

    @Test fun restoreThenConfirmedEmptyThenDelayedPromptStartsFreshWait() {
        val s = src("open", "p1")
        val q1 = prompt("First?", "Yes", "No")
        var gen = 0L
        val agg1 = QuestionsAggregator({ now }, { ++gen }, emptyMap())
        agg1.update(listOf(s))
        agg1.applyRead(s, QuestionRead(q1, "t1"))
        val initialGen = agg1.entry(s.key)!!.generation

        // Hide Questions (snapshot), reopen on a fresh aggregator with the pane still listed and no dialog.
        val saved = agg1.snapshotForRestore()
        val agg2 = QuestionsAggregator({ now }, { ++gen }, saved)
        now += 10_000
        agg2.update(listOf(s))
        agg2.applyRead(s, QuestionRead(null, null))
        assertEquals(EntryState.UNREAD, agg2.entry(s.key)?.state)

        // Pane stays listed for 75 s before Q2 appears: Q2 must start a fresh wait at its own read time.
        now += 75_000
        val q2 = prompt("Second?", "Allow", "Deny")
        agg2.applyRead(s, QuestionRead(q2, "t2"))
        val next = agg2.entry(s.key)!!
        assertEquals(EntryState.READY, next.state)
        assertTrue("delayed Q2 after restored empty gets a new generation", next.generation != initialGen)
        assertEquals("delayed Q2 after restored empty starts a fresh wait at its read time", now, next.since)
    }

    /** hd-waiting-speed-1231: how long each question took to become readable, and whether the stream or a read did it. */
    @Test fun aStreamedQuestionRecordsItsStageTime() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        now += 1_940
        agg.applyRead(s, QuestionRead(prompt("Continue?", "Yes"), Any()), viaStream = true)
        val stage = agg.stages().single()
        assertEquals("p1", stage.paneId)
        assertEquals(1_940L, stage.readyMs)
        assertTrue(stage.viaStream)
    }

    /** hd-waiting-speed-1231: a card that came from a live read records the same stage, marked as such. */
    @Test fun aLiveReadRecordsItsStageToo() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        now += 600
        agg.applyRead(s, QuestionRead(prompt("Run it?", "Yes"), Any()))
        val stage = agg.stages().single()
        assertFalse(stage.viaStream)
        assertEquals(600L, stage.readyMs)
    }

    /** hd-waiting-speed-1231: a question that needs more than one round still reports the time since it first appeared. */
    @Test fun aQuestionStillReadingAcrossRoundsKeepsTheWaitItStartedWith() {
        val s = src("open", "p1")
        agg.update(listOf(s))
        now += 2_000
        agg.update(listOf(s))
        now += 1_000
        agg.update(listOf(s))
        agg.applyRead(s, QuestionRead(prompt("Continue?", "Yes"), Any()))
        val stage = agg.stages().single()
        assertEquals(3_000L, stage.readyMs)
    }
}
