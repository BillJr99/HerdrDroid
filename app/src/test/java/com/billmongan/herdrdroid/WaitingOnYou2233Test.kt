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
import com.billmongan.herdrdroid.questions.ASK_GONE
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.ASK_LOCKED
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_CODE_WAY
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
        assertEquals(WaitingOnYou.APPROVED, said)
        assertEquals(listOf(a.server.id), vm.waiting.open().map { it.serverId })
        decide(row("Q-1"), approve = false)
        assertEquals("deny", a.decided.single()[1])
        assertEquals(WaitingOnYou.DENIED, said)
        assertEquals(0, vm.waiting.count())
    }

    @Test fun aRequestThatChangedSinceItWasDrawnIsNotDecided() = rig {
        a.ask("Q-1", command = "touch one.txt")
        val drawn = read().single()
        a.ask("Q-1", command = "touch two.txt")
        val now = read().single()
        decide(drawn)
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(COMMAND_CHANGED, said)
        assertEquals("the new text says so too", COMMAND_CHANGED, vm.waiting.noteOf(now))
        decide(now)
        assertEquals(listOf(sent("Q-1", true, now.item.digest)), a.decided)
    }

    @Test fun theComputersOwnAnswerIsWhatIsSaid() = rig {
        a.ask("Q-1")
        read()
        a.decideExit = 3
        decide(row("Q-1"))
        assertEquals(ASK_CHANGED, said)
        assertEquals("it is read again and stays", 1, vm.waiting.open().size)
        a.decideExit = 4
        decide(row("Q-1"))
        assertEquals(ASK_ALREADY, said)
        assertEquals(0, vm.waiting.open().size)
    }

    @Test fun aBrokenConnectionIsNeverReportedAsDoneAndNeverSentAgain() = rig {
        a.ask("Q-1")
        read()
        a.decideExit = null
        decide(row("Q-1"))
        assertEquals(ASK_UNSURE, said)
        assertEquals(ASK_UNSURE, vm.waiting.noteOf(row("Q-1")))
        repeat(3) { read(); idle() }
        assertEquals(1, a.decided.size)
    }

    @Test fun theHistorySaysWhetherADecisionArrived() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3")
        read()
        a.decideExit = null
        decide(row("Q-1"))
        a.decideExit = 3
        decide(row("Q-2"))
        a.decideExit = 0
        decide(row("Q-3"), approve = false)
        val kept = answerHistory(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        assertEquals(listOf("Deny" to "arrived", "Approve" to "not sent", "Approve" to "not confirmed"), kept.map { it.answer to it.arrival.words })
    }

    @Test fun aShortenedCommandIsApprovedForExactlyThatRequestOpenedOrNot() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.whole["Q-1"] = "echo start; echo end"
        val r = read().single()
        assertNull(vm.waiting.wholeOf(r))
        decide(r)
        assertEquals(listOf(sent("Q-1", true, r.item.digest)), a.decided)
    }

    @Test fun aComputerThatCannotGiveTheWholeCommandSaysSoAndStillTakesAYes() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.hasShow = false
        val r = read().single()
        vm.waiting.openWhole(r); idle()
        assertEquals(ASK_NO_WHOLE, vm.waiting.noteOf(r))
        decide(r)
        assertEquals("approve", a.decided.single()[1])
    }

    @Test fun aCommandWithAHiddenPartIsShownButOnlyDenied() = rig {
        a.ask("Q-1", command = "echo start", cut = true)
        a.whole["Q-1"] = "echo start; login --token=[masked]"; a.masked += "Q-1"
        val r = read().single()
        assertFalse(vm.waiting.hidden(r))
        vm.waiting.openWhole(r); idle()
        assertEquals("echo start; login --token=[masked]", vm.waiting.wholeOf(r))
        assertTrue(vm.waiting.hidden(r))
        repeat(2) { read(); decide(r); assertEquals(ASK_MASKED, said) }
        assertEquals(emptyList<List<String>>(), a.decided)
        decide(r, approve = false)
        assertEquals("deny", a.decided.single()[1])
    }

    @Test fun aRowTheListAlreadyMarksAsHiddenIsNotApprovedEither() = rig {
        a.ask("Q-1"); a.items.getValue("Q-1").put("masked", true)
        val r = read().single()
        decide(r)
        assertEquals(ASK_MASKED, said)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun nothingIsShownOrDecidedWhileLocked() = rig {
        a.ask("Q-1")
        val r = read().single()
        state("locked", true)
        assertEquals(0, vm.waiting.count())
        decide(r); decide(r, approve = false)
        assertEquals(ASK_LOCKED, said)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun anOfflineServersRowsAreJustNotThere() = rig {
        a.ask("Q-1"); b.ask("Q-2")
        read()
        val gone = row("Q-2", b)
        seed(error = "Connection refused")
        assertEquals(listOf("Q-1"), vm.waiting.open().map { it.item.id })
        decide(gone)
        assertEquals(ASK_OFFLINE, said)
        assertEquals(emptyList<List<String>>(), b.decided)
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
        assertEquals(ASK_GONE, said)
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
        assertTrue(vm.waiting.listed(inbox = false).isEmpty())
        // While checking, both an unread pane and its distinct queue request can be visible.
        assertEquals("Q-1", vm.waiting.open().single().item.id)
        assertEquals("Chat cache alone cannot replace an inbox approval", "Q-1",
            vm.waiting.listed(inbox = true).single().item.id)
        val src = vm.questionSources().single { it.serverId == a.server.id && it.pane.id == asking.id }
        val feed = vm.questionsFeed
        feed.aggregator.update(listOf(src))
        feed.aggregator.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(card, Any()))
        feed.publish()
        assertTrue("The live card covers the request", vm.waiting.listed(inbox = true).isEmpty())
        feed.hide()
        assertTrue(a.decided.isEmpty())
        vm.cardCache.drop(a.server.id, "p1")
        assertEquals("the card is gone and the request still open: it must not be lost", 1, vm.waiting.open().size)
    }

    @Test fun closedInboxCountsAnApprovalEvenWithACachedChatCard() = rig {
        a.ask("Q-1", command = "git status")
        val pane = a.pane().copy(status = Status.WORKING)
        state("panes", listOf(pane))
        val card = Prompt("Run this?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
            parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "git status"))))
        vm.cardCache.put(a.server.id, CachedCard(pane, card, "", android.os.SystemClock.elapsedRealtime()))
        assertFalse(vm.questionsFeed.visible)
        assertEquals("Q-1", read().single().item.id)
        assertTrue(vm.waiting.listed(inbox = false).isEmpty())
        assertEquals(1, vm.serverWaitingCount(a.server.id))
        assertEquals(1, vm.openQuestionCount())
        assertTrue(a.decided.isEmpty())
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
        assertEquals("Q-1", vm.waiting.listed(inbox = false).single().item.id)
        // Only Chat can use a cached match when the request names this pane.
        a.ask("Q-1", command = "git push origin demo", tab = "p2")
        assertEquals("Q-1", read().single().item.id)
        assertTrue(vm.waiting.listed(inbox = false).isEmpty())
        val src = vm.questionSources().single { it.serverId == a.server.id && it.pane.id == other.id }
        val feed = vm.questionsFeed
        feed.aggregator.update(listOf(src))
        feed.aggregator.applyRead(src, com.billmongan.herdrdroid.questions.QuestionRead(card, Any()))
        feed.publish()
        assertTrue("A live match covers the named pane's request", vm.waiting.open().isEmpty())
        assertTrue(a.decided.isEmpty())
    }

    // ---- after a yes ----

    private fun AskRig.wait(seconds: Long) = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(seconds))

    @Test fun anAgentThatDoesNotGoOnIsToldWithOneTapAndTheAppRunsNothing() = rig {
        a.ask("Q-1", command = "touch secret-place.txt"); read()
        send(row("Q-1") to true)
        assertEquals(emptyList<AskRow>(), vm.waiting.chat.stalled())
        wait(62)
        val still = vm.waiting.chat.stalled().single()
        assertEquals(listOf(still), vm.waiting.chat.stalled(a.server.id, a.pane()))
        assertEquals(emptyList<AskRow>(), vm.waiting.chat.stalled(b.server.id, b.pane()))
        val before = a.others.size
        vm.waiting.chat.nudge(still)
        val told = vm.queued.single { "Q-1" in it.text }
        assertEquals("p1", told.paneId)
        assertEquals("Your request Q-1 is approved. Send exactly the same command once, from the same folder.", told.text)
        assertEquals(emptyList<AskRow>(), vm.waiting.chat.stalled())
        assertFalse(a.others.drop(before).any { "secret-place" in it })
    }

    @Test fun anAgentThatGoesOnOrWasDeniedNeedsNoWord() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        send(row("Q-1") to true, row("Q-2") to false)
        state("panes", listOf(a.pane().copy(status = com.billmongan.herdrdroid.herdr.Status.WORKING)))
        wait(10)
        state("panes", listOf(a.pane()))
        wait(62)
        assertEquals(emptyList<AskRow>(), vm.waiting.chat.stalled())
    }

    @Test fun oneAnswerInEitherPlaceClearsBoth() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        val chat = vm.waiting.chat
        send(row("Q-1") to true, place = "${a.server.id}|p1")
        assertEquals(listOf("Q-2"), vm.waiting.open().map { it.item.id })
        send(row("Q-2") to true)
        assertEquals(emptyList<AskRow>(), chat.rows(a.server.id, a.pane()))
        assertEquals(emptyList<AskRow>(), vm.waiting.open())
    }

    // ---- several answers with one tap ----

    @Test fun severalAnswersGoToTheirOwnServersAndEachSaysWhatCameOfIt() = rig {
        a.ask("Q-1", age = 60); a.ask("Q-2", age = 50); b.ask("Q-3", age = 40); b.ask("Q-4", age = 30)
        read()
        assertEquals(listOf(WaitingOnYou.APPROVED, WaitingOnYou.DENIED, WaitingOnYou.APPROVED), send(row("Q-1") to true, row("Q-2") to false, row("Q-3", b) to true))
        assertEquals(listOf(sent("Q-1", true, a.items.getValue("Q-1").getString("digest")), sent("Q-2", false, a.items.getValue("Q-2").getString("digest"))), a.decided)
        assertEquals(listOf("Q-3"), b.decided.map { it[0] })
        assertEquals("what was left is still there", listOf("Q-4"), vm.waiting.open().map { it.item.id })
    }

    @Test fun oneThatChangedIsNamedAndTheOtherGoes() = rig {
        a.ask("Q-1", command = "touch one.txt"); a.ask("Q-2")
        read()
        val drawn = row("Q-1"); val other = row("Q-2")
        a.ask("Q-1", command = "touch two.txt")
        // The app has not read the new list by itself: it does so before it sends.
        assertEquals(listOf(COMMAND_CHANGED, WaitingOnYou.APPROVED), send(drawn to true, other to true))
        assertEquals(listOf("Q-2"), a.decided.map { it[0] })
        assertEquals("touch two.txt", row("Q-1").item.command)
        assertNull("the choice for the old text is not one for the new", vm.waiting.batch.pickOf(row("Q-1")))
    }

    @Test fun aServerThatWantsACodeTakesAllOfThemWithOne() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3")
        a.decideExit = 5
        read()
        val picks = arrayOf(row("Q-1") to true, row("Q-2") to false)
        val batch = vm.waiting.batch
        assertEquals("both wait for a code", emptyList<String>() to 2, send(*picks) to batch.pending.size)
        assertEquals("the second one is not tried", 1, a.decided.size)
        assertTrue(vm.waiting.needsCode(a.server.id))
        assertEquals("no code, no call", emptyList<String>() to 2, send(*picks) to batch.pending.size)
        assertEquals(1, a.decided.size)
        assertEquals(emptyList<String>(), a.stdin)
        val refused = send(*picks, codes = mapOf(a.server.id to "000000"))
        assertEquals(emptyList<String>() to 2, refused to batch.pending.size)
        assertEquals("The code was not accepted: it is wrong, too old or already used. Nothing changed. Your answers are kept.", batch.codeNote)
        assertEquals("still chosen", AskPick.YES, batch.pickOf(row("Q-1")))
        repeat(3) { read(); idle() }
        assertEquals("a code is never sent again", listOf("000000\n"), a.stdin)
        // One of them gets another digest between the look and the send. Its text is the same, so it still goes.
        a.items.getValue("Q-2").put("digest", AskSide.digestOf("other"))
        assertEquals("the tool's own words", listOf("Approved: Q-1, worker. Made up.", "Denied: Q-2, worker. Made up."), send(*picks, codes = mapOf(a.server.id to "123456")))
        assertEquals("with the digest of now", "Q-2:" + AskSide.digestOf("other"), a.answers.last().last())
        assertEquals(listOf("000000\n", "123456\n"), a.stdin)
        assertFalse("the code is in no command line", a.answers.flatten().any { "123456" in it })
        assertEquals(1, a.decided.size)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        assertEquals(2, answerHistory(app).count { it.arrival == com.billmongan.herdrdroid.herdr.Arrival.ARRIVED })
        // The times are long numbers that could hold any six digits.
        val log = com.billmongan.herdrdroid.store.AppPrefs(app).answerLog.replace(Regex("\"at\":\\d+"), "")
        assertFalse("no code is in the history", "123456" in log || "000000" in log)
    }

    @Test fun aToolThatTakesNoCodeIsReachedThroughThePluginOnly() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.code = null; a.decideExit = 5
        read()
        val picks = arrayOf(row("Q-1") to true, row("Q-2") to true)
        send(*picks)
        val codes = mapOf(a.server.id to "123456")
        assertEquals(listOf(ASK_NO_CODE_WAY, ASK_NO_CODE_WAY), send(*picks, codes = codes))
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.0.0", true, "/srv/approvals")
        val asked = mutableListOf<org.json.JSONObject>()
        a.plugins.script = { command, body ->
            if (command != "answer") null else { asked += body; a.end("Q-1", "approved", "code")
                org.json.JSONObject("""{"ok":true,"results":[{"id":"Q-1","outcome":"approved"},{"id":"Q-2","outcome":"refused","text":"has changed"}]}""") }
        }
        val came = send(*picks, codes = codes)
        assertEquals(WaitingOnYou.APPROVED, came[0]); assertEquals("It was not answered. The computer says: has changed", came[1])
        assertEquals("123456", asked.single().getString("code"))
        assertEquals(picks[0].first.item.digest, asked.single().getJSONArray("answers").getJSONObject(0).getString("digest"))
        assertFalse(a.plugins.ran.any { "123456" in it })
        // An answer that broke off: said so, not sent again.
        a.plugins.script = { _, _ -> null }
        assertEquals(listOf(ASK_UNSURE), send(row("Q-2") to true, codes = codes))
    }

    @Test fun thePluginsNoticeHasTheListReadAtOnce() = rig {
        a.ask("Q-1")
        a.plugins.listWorks = true
        a.plugins.herdr["herdrdroid.approvals"] = FakePlugins.Entry("1.0.0", true, "/srv/approvals")
        val marks = ArrayDeque(listOf("one"))
        a.plugins.script = { command, _ -> if (command == "wait" && marks.isNotEmpty()) org.json.JSONObject().put("ok", true).put("mark", marks.removeFirst()) else null }
        read(); idle()
        assertEquals("one held call, then none after it broke", 2, a.plugins.ran.count { it.endsWith(" wait") })
        read(); idle()
        assertEquals(2, a.plugins.ran.count { it.endsWith(" wait") })
    }

    @Test fun afterTheAppWasEndedNothingIsRepeatedAndAShortenedCommandIsNotKept() {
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
                assertEquals("one more, for this tap", 2, a.decided.size)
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
