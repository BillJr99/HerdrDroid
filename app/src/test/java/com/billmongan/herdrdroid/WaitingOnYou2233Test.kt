package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.ASK_ALREADY
import com.billmongan.herdrdroid.questions.ASK_CHANGED
import com.billmongan.herdrdroid.questions.ASK_CUT
import com.billmongan.herdrdroid.questions.ASK_GONE
import com.billmongan.herdrdroid.questions.ASK_LOCKED
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_WHOLE
import com.billmongan.herdrdroid.questions.ASK_OFFLINE
import com.billmongan.herdrdroid.questions.ASK_UNSURE
import com.billmongan.herdrdroid.questions.WaitingOnYou
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.2.33: the approval queues of two servers in the "Waiting on you" list, and what a decision sends. */
@RunWith(AndroidJUnit4::class)
class WaitingOnYou2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) = AskRig().run { try { test() } finally { close() } }
    private fun sent(id: String, approve: Boolean, digest: String) = listOf(id, if (approve) "approve" else "deny", "--digest", digest, "--via", "app")

    @Test fun twoServersShareTheListAndEachDecisionGoesToItsOwn() = rig {
        a.ask("Q-1", age = 60); b.ask("Q-1", command = "touch other.txt", age = 600)
        assertEquals(2, read().size)
        val there = row("Q-1", b)
        decide(there)
        assertEquals(listOf(sent("Q-1", true, there.item.digest)), b.decided)
        assertEquals("nothing for the same id on the other server", emptyList<List<String>>(), a.decided)
        assertEquals(WaitingOnYou.APPROVED, vm.waiting.said)
        assertEquals(listOf(a.server.id), vm.waiting.open().map { it.serverId })
        decide(row("Q-1"), approve = false)
        assertEquals("deny", a.decided.single()[1])
        assertEquals(WaitingOnYou.DENIED, vm.waiting.said)
        assertEquals(0, vm.waiting.count())
    }

    @Test fun aRequestThatChangedSinceItWasDrawnIsNotDecided() = rig {
        a.ask("Q-1", command = "touch one.txt")
        val drawn = read().single()
        a.ask("Q-1", command = "touch two.txt")
        val now = read().single()
        decide(drawn)
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(ASK_CHANGED, vm.waiting.said)
        assertEquals("the new text says so too", ASK_CHANGED, vm.waiting.noteOf(now))
        decide(now)
        assertEquals(listOf(sent("Q-1", true, now.item.digest)), a.decided)
    }

    @Test fun theComputersOwnAnswerIsWhatIsSaid() = rig {
        a.ask("Q-1")
        read()
        a.decideExit = 3
        decide(row("Q-1"))
        assertEquals(ASK_CHANGED, vm.waiting.said)
        assertEquals("it is read again and stays", 1, vm.waiting.open().size)
        a.decideExit = 4
        decide(row("Q-1"))
        assertEquals(ASK_ALREADY, vm.waiting.said)
        assertEquals(0, vm.waiting.open().size)
    }

    @Test fun aBrokenConnectionIsNeverReportedAsDoneAndNeverSentAgain() = rig {
        a.ask("Q-1")
        read()
        a.decideExit = null
        decide(row("Q-1"))
        assertEquals(ASK_UNSURE, vm.waiting.said)
        assertEquals(ASK_UNSURE, vm.waiting.noteOf(row("Q-1")))
        repeat(3) { read(); idle() }
        assertEquals(1, a.decided.size)
    }

    @Test fun aShortenedCommandIsApprovedOnlyAfterAllOfItWasOpened() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.whole["Q-1"] = "echo start; echo end"
        val r = read().single()
        assertNull(vm.waiting.wholeOf(r))
        decide(r)
        assertEquals(ASK_CUT, vm.waiting.said)
        assertEquals(emptyList<List<String>>(), a.decided)
        vm.waiting.openWhole(r); idle()
        assertEquals("echo start; echo end", vm.waiting.wholeOf(r))
        decide(r)
        assertEquals(listOf(sent("Q-1", true, r.item.digest)), a.decided)
    }

    @Test fun aComputerThatCannotGiveTheWholeCommandLeavesOnlyDeny() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.hasShow = false
        val r = read().single()
        vm.waiting.openWhole(r); idle()
        assertEquals(ASK_NO_WHOLE, vm.waiting.noteOf(r))
        decide(r)
        assertEquals(emptyList<List<String>>(), a.decided)
        decide(r, approve = false)
        assertEquals("deny", a.decided.single()[1])
    }

    @Test fun aCommandWithAHiddenPartIsShownButOnlyDenied() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.whole["Q-1"] = "echo start; login --token=[masked]"; a.masked += "Q-1"
        val r = read().single()
        assertFalse(vm.waiting.hidden(r))
        vm.waiting.openWhole(r); idle()
        assertEquals("echo start; login --token=[masked]", vm.waiting.wholeOf(r))
        assertTrue(vm.waiting.hidden(r))
        repeat(2) { read(); decide(r); assertEquals(ASK_MASKED, vm.waiting.said) }
        assertEquals(emptyList<List<String>>(), a.decided)
        decide(r, approve = false)
        assertEquals("deny", a.decided.single()[1])
    }

    @Test fun aRowTheListAlreadyMarksAsHiddenIsNotApprovedEither() = rig {
        a.ask("Q-1"); a.items.getValue("Q-1").put("masked", true)
        val r = read().single()
        assertFalse("nor with several", vm.waiting.together(r))
        decide(r)
        assertEquals(ASK_MASKED, vm.waiting.said)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun nothingIsShownOrDecidedWhileLocked() = rig {
        a.ask("Q-1")
        val r = read().single()
        state("locked", true)
        assertEquals(0, vm.waiting.count())
        decide(r); decide(r, approve = false)
        assertEquals(ASK_LOCKED, vm.waiting.said)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun anOfflineServersRowsAreJustNotThere() = rig {
        a.ask("Q-1"); b.ask("Q-2")
        read()
        val gone = row("Q-2", b)
        seed(error = "Connection refused")
        assertEquals(listOf("Q-1"), vm.waiting.open().map { it.item.id })
        decide(gone)
        assertEquals(ASK_OFFLINE, vm.waiting.said)
        assertEquals(emptyList<List<String>>(), b.decided)
        assertEquals(listOf(b.server.id), vm.serverProblems().map { it.serverId })
        seed(error = null)
        assertEquals(2, read().size)
    }

    @Test fun rowsOfAnEarlierConnectionAreNotShownOrDecidedUntilTheyAreReadAgain() = rig {
        a.ask("Q-1"); b.ask("Q-2")
        val old = read().single { it.serverId == a.server.id }
        a.connection = Any()
        assertEquals(listOf("Q-2"), vm.waiting.open().map { it.item.id })
        a.items.clear()
        decide(old); decide(old, approve = false)
        assertEquals(emptyList<List<String>>(), a.decided)
        a.ask("Q-1")
        assertEquals(2, read().size)
        decide(row("Q-1"))
        assertEquals(1, a.decided.size)
    }

    /** The tile and the notification count a request that ran out until something tells them. */
    @Test fun aRequestThatRunsOutLeavesTheCountToo() = rig {
        a.ask("Q-1")
        a.items.getValue("Q-1").put("expires", System.currentTimeMillis() / 1000 + 4)
        assertEquals(1, read().size)
        vm.refreshWaitingSummaryAndTile()
        assertEquals(1, com.billmongan.herdrdroid.notify.WaitingTileState.queued)
        while (vm.waiting.open().isNotEmpty()) Thread.sleep(100)
        read()
        assertEquals(0, com.billmongan.herdrdroid.notify.WaitingTileState.queued)
    }

    @Test fun aServerWithoutTheToolHasNoRowsNoErrorAndIsLeftAlone() = rig {
        a.hasTool = false; b.ask("Q-2")
        assertEquals(listOf("Q-2"), read().map { it.item.id })
        val asked = a.lists
        repeat(3) { read() }
        assertEquals(asked, a.lists)
        assertNull(vm.notice)
        a.hasTool = true; a.ask("Q-1"); a.connection = Any()
        assertEquals("a new connection is asked again", 2, read().size)
    }

    @Test fun anAnswerThatIsNoListIsNoRows() = rig {
        a.ask("Q-1"); a.garbage = true
        assertEquals(0, read().size)
        assertNull(vm.notice)
    }

    @Test fun aRequestThatRanOutIsNotDecided() = rig {
        a.ask("Q-1", age = 86_401)
        assertEquals(0, read().size)
        a.ask("Q-2")
        val r = read().single()
        a.items.clear(); read()
        decide(r)
        assertEquals(ASK_GONE, vm.waiting.said)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun aRequestIsShownOnceWhileItsCardIsOnThePanesScreen() = rig {
        a.ask("Q-1", command = "git push origin demo")
        assertEquals(1, read().size)
        val asking = a.pane().copy(status = Status.NEEDS_YOU)
        state("panes", listOf(asking))
        val card = Prompt("Run this?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git push origin demo"))))
        vm.cardCache.put(a.server.id, CachedCard(asking, card, "", android.os.SystemClock.elapsedRealtime()))
        assertEquals(0, vm.waiting.open().size)
        vm.cardCache.drop(a.server.id, "p1")
        assertEquals("the card is gone and the request still open: it must not be lost", 1, vm.waiting.open().size)
    }

    /** Two agents share a tab: which of them filed the request is not known, so the other one's card never hides it. */
    @Test fun aCardInASplitPaneDoesNotHideTheRequest() = rig {
        a.ask("Q-1", command = "git push origin demo")
        val other = a.pane().copy(id = "p2", terminalId = "t-other", status = Status.NEEDS_YOU)
        state("panes", listOf(a.pane(), other))
        val card = Prompt("Run this?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git push origin demo"))))
        vm.cardCache.put(a.server.id, CachedCard(other, card, "", android.os.SystemClock.elapsedRealtime()))
        assertEquals(1, read().size)
        // A request that names the pane itself is that pane's.
        a.ask("Q-1", command = "git push origin demo", tab = "p2")
        assertEquals(0, read().size)
    }

    @Test fun severalAreApprovedOnlyWhereTheServerSaysTheyCanBeUndone() = rig {
        a.ask("Q-1"); a.ask("Q-2", undo = "no"); a.ask("Q-3", undo = "unknown"); a.ask("Q-4", cut = true); a.ask("Q-5", command = "rm notes.txt"); b.ask("Q-6")
        val rows = read()
        assertEquals(setOf("Q-1", "Q-6"), rows.filter(vm.waiting::together).map { it.item.id }.toSet())
        vm.waiting.approveTogether(rows); idle()
        assertEquals("even when more were handed over", listOf("Q-1"), a.decided.map { it[0] })
        assertEquals(listOf("Q-6"), b.decided.map { it[0] })
    }

    @Test fun oneThatChangedWhileTheListWasOpenIsLeftOutOfSeveral() = rig {
        a.ask("Q-1"); a.ask("Q-2")
        val listed = read()
        a.ask("Q-2", command = "touch else.txt"); read()
        vm.waiting.approveTogether(listed); idle()
        assertEquals(listOf("Q-1"), a.decided.map { it[0] })
        assertTrue(checkNotNull(vm.waiting.said).startsWith("Approved 1 of 2."))
    }

    @Test fun afterTheAppWasEndedNothingIsRepeatedAndAShortenedCommandIsOpenedAgain() {
        val a = AskSide("fixture-a")
        a.ask("Q-1", command = "echo start", cut = true); a.whole["Q-1"] = "echo start; echo end"
        AskRig(a).run {
            vm.waiting.openWhole(read().single()); idle()
            a.decideExit = null
            decide(row("Q-1"))
            close()
        }
        AskRig(a).run {
            try {
                assertEquals("nothing is remembered", 0, vm.waiting.count())
                a.decideExit = 0
                val r = read().single()
                idle()
                assertEquals("the one decision from before", 1, a.decided.size)
                assertNull(vm.waiting.wholeOf(r))
                decide(r)
                assertEquals(ASK_CUT, vm.waiting.said)
            } finally { close() }
        }
    }

    @Test fun aMessageThatNeedsATapIsInTheListAndTheCount() = rig {
        state("queued", listOf(
            AppViewModel.QueuedPrompt(1, a.server.id, "p1", "stuck text", needsTap = true),
            AppViewModel.QueuedPrompt(2, a.server.id, "p1", "maybe sent", mayHaveSent = true),
            AppViewModel.QueuedPrompt(3, a.server.id, "p1", "goes by itself"),
        ))
        val m = vm.waiting.messages()
        assertEquals(listOf("stuck text", "maybe sent"), m.map { it.text })
        assertEquals("one that may have arrived is only sent from its chat", listOf(true, false), m.map { it.queued != null })
        assertEquals(2, vm.waiting.count())
        assertEquals(2, vm.openQuestionCount())
    }
}
