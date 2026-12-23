package com.billmongan.herdrdroid

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.notify.Notify
import com.billmongan.herdrdroid.questions.ASK_CHANGED
import com.billmongan.herdrdroid.questions.ASK_CHANGED_AWAY
import com.billmongan.herdrdroid.questions.ASK_GONE
import com.billmongan.herdrdroid.questions.ASK_MASKED
import com.billmongan.herdrdroid.questions.ASK_NO_CODE_WAY
import com.billmongan.herdrdroid.questions.ASK_TROUBLE
import com.billmongan.herdrdroid.questions.ASK_UNSURE
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.bangCardsInPane
import com.billmongan.herdrdroid.questions.bangCardsShown
import com.billmongan.herdrdroid.herdr.BangCommands
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** 2.2.33: the approval queue's requests as cards in the chat of the pane that filed them. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class QueueCards2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun rig(test: AskRig.() -> Unit) = AskRig().run { vm.screen = Screen.Agent("p1"); try { test() } finally { close() } }
    private val AskRig.chat get() = vm.waiting.chat
    private fun AskRig.cards(pane: Pane = a.pane()): List<AskRow> = chat.rows(a.server.id, pane)
    private fun AskRig.card() = cards().single()
    private fun AskRig.done(): List<String> = chat.done(a.server.id, a.pane()).map { it.text }
    private fun AskRig.tap(row: AskRow, approve: Boolean = true) { send(row to approve, place = "${a.server.id}|p1") }
    private fun AskSide.sent() = decided.map { it[0] to it[1] }

    // ---- which chat ----

    @Test fun aRequestIsInTheChatOfThePaneThatFiledItAndTheOthersAreCounted() = rig {
        val other = Pane("p2", "tab2", "w1", "codex", com.billmongan.herdrdroid.herdr.Status.IDLE, "", "/work", tabLabel = "helper", terminalId = "t2")
        state("panes", listOf(a.pane(), other))
        a.ask("Q-new", age = 10); a.ask("Q-old", age = 100); a.ask("Q-x", tab = "tab2"); a.ask("Q-y", tab = "tab-gone"); b.ask("Q-z")
        read()
        assertEquals("the oldest first", listOf("Q-old", "Q-new"), cards().map { it.item.id })
        assertEquals("not those of another server", 2, chat.others(a.server.id, cards()))
        assertEquals(listOf("Q-x"), cards(other).map { it.item.id })
        assertEquals(listOf("Q-z"), chat.rows(b.server.id, b.pane()).map { it.item.id })
    }

    @Test fun aNewSessionInThePaneKeepsTheCard() = rig {
        a.ask("Q-1"); read()
        val again = a.pane().copy(terminalId = "t-new", sessionId = "another")
        state("panes", listOf(again)); read()
        assertEquals(1, cards(again).size)
    }

    // ---- answers ----

    @Test fun eachAnswerCarriesTheIdAndTheDigestThatWereOnScreen() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        val (one, two) = cards()
        tap(one); tap(two, approve = false)
        assertEquals(listOf(listOf("Q-1", "approve", "--digest", one.item.digest, "--via", "app"), listOf("Q-2", "deny", "--digest", two.item.digest, "--via", "app")), a.decided)
        assertEquals(listOf("Approved. Claude runs it now.", "Denied."), done())
        assertEquals(0, cards().size)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(7, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("then the line goes too", emptyList<String>(), done())
    }

    @Test fun aDoubleTapSendsOne() = rig {
        a.ask("Q-1"); read()
        val r = card()
        val batch = vm.waiting.batch
        batch.pick(r, AskPick.YES)
        repeat(3) { batch.send("here", listOf(r)) }; idle()
        assertEquals(listOf("Q-1" to "approve"), a.sent())
    }

    @Test fun severalGoOutEachWithItsOwnDigestAndOnlyThoseThatWereChosen() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); a.ask("Q-4"); a.items.getValue("Q-4").put("masked", true)
        read()
        val rows = cards()
        val batch = vm.waiting.batch
        rows.filter { it.item.id != "Q-3" }.forEach { batch.pick(it, AskPick.YES) }
        assertNull("a yes to a masked one is no choice here", batch.pickOf(rows.last()))
        batch.send("here", rows); batch.send("here", rows); idle()
        assertEquals(rows.filter { it.item.id in setOf("Q-1", "Q-2") }.map { it.item.digest }, a.decided.map { it[3] })
        assertEquals(listOf("Q-3", "Q-4"), cards().map { it.item.id })
    }

    @Test fun aRowThatChangedShowsTheNewOneAndSaysSo() = rig {
        a.ask("Q-1", command = "touch one.txt"); read()
        val old = card()
        vm.waiting.batch.pick(old, AskPick.YES)
        a.ask("Q-1", command = "touch two.txt"); read()
        val now = card()
        assertEquals("touch two.txt", now.item.command)
        assertEquals(ASK_CHANGED, vm.waiting.noteOf(now))
        assertNull("the new text has no answer yet", vm.waiting.batch.pickOf(now))
        tap(old)
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    @Test fun aChangeTheComputerSeesFirstIsReadAgain() = rig {
        a.ask("Q-1"); read()
        a.decideExit = 3
        tap(card())
        assertEquals(ASK_CHANGED, vm.waiting.noteOf(card()))
        assertEquals(emptyList<String>(), done())
    }

    @Test fun oneThatWasDecidedElsewhereSaysByWhom() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); read()
        val (one, _, three) = cards()
        a.end("Q-1", "denied", "telegram"); a.decideExit = 4
        decide(one)
        assertEquals("between the last look and the answer", listOf("Already denied from Telegram. Nothing was sent."), done())
        a.end("Q-3", "denied", "telegram"); val sent = a.decided.size
        tap(three)
        assertEquals("seen by the look right before sending", "Denied from Telegram.", done().last())
        assertEquals(listOf("Denied from Telegram. Nothing was sent."), vm.waiting.batch.results.map { it.text })
        assertEquals(sent, a.decided.size)
        a.end("Q-2", "approved", "shell"); read()
        assertEquals("without a tap as well", "Approved in a terminal.", done()[1])
        assertEquals(0, cards().size)
    }

    @Test fun everyOtherExitSaysWhatToDoAndKeepsTheCard() = rig {
        a.ask("Q-1"); read()
        for ((exit, text) in listOf(1 to ASK_TROUBLE, 2 to ASK_TROUBLE)) {
            a.decideExit = exit
            tap(card())
            assertEquals("exit $exit", text, vm.waiting.noteOf(card()))
        }
        assertFalse(vm.waiting.hidden(card()))
        a.decideExit = 6
        tap(card())
        assertEquals(ASK_MASKED, vm.waiting.noteOf(card()))
        assertTrue("from now on it offers the terminal", vm.waiting.hidden(card()))
        a.decideExit = 0
        tap(card(), approve = false)
        assertEquals(listOf("Denied."), done())
    }

    // ---- offline ----

    private fun AskRig.offline() { state("link", Link.OFFLINE); idle() }
    private fun AskRig.online() { a.connection = Any(); state("link", Link.CONNECTED); idle() }

    @Test fun aTapWithoutAConnectionWaitsAndGoesOutOnce() = rig {
        a.ask("Q-1"); read()
        offline(); read()
        assertEquals("the card stays, the list has nothing to decide", 1 to 0, cards().size to vm.waiting.open().size)
        tap(card()); tap(card())
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(true, chat.heldFor(card())?.approve)
        online(); read(); idle(); read(); idle()
        assertEquals(listOf("Q-1" to "approve"), a.sent())
        assertEquals(listOf("Approved. Claude runs it now."), done())
        assertEquals(0, cards().size)
    }

    @Test fun aWaitingTapDoesNotGoToAChangedRequest() = rig {
        a.ask("Q-1", command = "touch one.txt"); read()
        offline(); tap(card())
        a.ask("Q-1", command = "touch two.txt")
        online(); read(); idle(); read(); idle()
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(ASK_CHANGED_AWAY, vm.waiting.noteOf(card()))
        assertNull(chat.heldFor(card()))
    }

    @Test fun aWaitingTapForARequestThatIsGoneSaysHowItEnded() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        offline(); cards().forEach { tap(it) }
        a.end("Q-1", "approved", "telegram"); a.items.remove("Q-2")
        online(); read(); idle()
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(listOf("Already approved from Telegram. Nothing was sent.", ASK_GONE), done())
    }

    @Test fun aWaitingTapCanBeTakenBack() = rig {
        a.ask("Q-1"); read()
        offline(); tap(card()); chat.cancelHold(card())
        online(); read(); idle()
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals(1, cards().size)
    }

    @Test fun aWaitingTapIsNotKeptForEver() = rig {
        a.ask("Q-1"); read()
        offline(); tap(card())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(11))
        read()
        assertNull(chat.heldFor(card()))
        online(); read(); idle()
        assertEquals(emptyList<List<String>>(), a.decided)
    }

    /** The connection broke after the command left. The next list says whether it arrived. */
    @Test fun aBrokenSendIsRepeatedOnlyWhileTheRequestIsStillOpen() = rig {
        a.ask("Q-1"); read()
        a.downAfterBreak = true; a.decideExit = null
        tap(card())
        assertEquals(1, a.decided.size)
        assertEquals("the card waits", 1, chat.heldFor(card())?.tries)
        a.listFails = false; a.decideExit = 0
        a.end("Q-1", "approved", "app")
        read(); idle()
        assertEquals("it had arrived, so it is not sent again", 1, a.decided.size)
        assertEquals(listOf("Approved. Claude runs it now."), done())
    }

    @Test fun aSendThatNeverArrivesStopsAfterThreeTries() = rig {
        a.ask("Q-1"); read()
        a.decideExit = null
        tap(card())
        repeat(5) { read(); idle() }
        assertEquals(3, a.decided.size)
        assertEquals(ASK_UNSURE, vm.waiting.noteOf(card()))
        assertNull(chat.heldFor(card()))
    }

    @Test fun twoServersKeepTheirOwnWaitingTaps() = rig {
        a.ask("Q-1"); b.ask("Q-1"); read()
        offline(); tap(card())
        read(); idle()
        assertEquals("the other server is connected, and is not told", emptyList<List<String>>(), b.decided)
        online(); read(); idle()
        assertEquals(1 to 0, a.decided.size to b.decided.size)
    }

    @Test fun anotherPaneOnScreenDoesNotStopAWaitingTap() = rig {
        a.ask("Q-1"); read()
        offline(); tap(card())
        vm.screen = Screen.Home
        online(); read(); idle()
        assertEquals(listOf("Q-1" to "approve"), a.sent())
    }

    @Test fun nothingIsShownOrSentWhileLockedAndAWaitingTapGoesAfterTheUnlock() = rig {
        a.ask("Q-1"); read()
        val r = card()
        offline(); tap(r)
        state("locked", true); online(); read(); idle()
        assertEquals(0, cards().size)
        assertEquals(emptyList<List<String>>(), a.decided)
        state("locked", false); read(); idle()
        assertEquals(1, a.decided.size)
    }

    // ---- the terminal ----

    @Test fun aRequestWithAHiddenPartIsApprovedByTypingYesInATerminal() = rig {
        a.ask("Q-1", command = "login --token=[masked]"); a.items.getValue("Q-1").put("masked", true); read()
        val r = card()
        tap(r)
        assertEquals("never by the button", emptyList<List<String>>(), a.decided)
        chat.openTerminal(r); idle()
        val t = checkNotNull(chat.terminal)
        assertTrue(t.text, t.text.startsWith("Q as the tool prints it\nType yes"))
        assertTrue(r.item.digest in a.terminals.single())
        assertEquals("the app types nothing itself", emptyList<String>(), a.typedLines)
        chat.type(t, " yes "); idle()
        assertEquals(listOf("yes"), a.typedLines)
        assertNull(chat.terminal)
        assertEquals(listOf("Approved. Claude runs it now."), done())
    }

    @Test fun aTerminalThatWasClosedOrGotAnotherWordDecidesNothing() = rig {
        a.ask("Q-1"); a.items.getValue("Q-1").put("masked", true); read()
        chat.openTerminal(card()); idle(); chat.closeTerminal(); idle()
        assertEquals(1, cards().size)
        chat.openTerminal(card()); idle()
        val t = checkNotNull(chat.terminal)
        chat.type(t, "maybe"); idle()
        assertFalse(t.running)
        assertEquals(1, cards().size)
        assertEquals(emptyList<String>(), done())
        chat.openTerminal(card()); idle()
        a.terminalExit = 3
        chat.type(checkNotNull(chat.terminal), "yes"); idle()
        assertEquals(ASK_CHANGED, vm.waiting.noteOf(card()))
    }

    // ---- reading ----

    @Test fun theOpenChatsServerIsReadOftenAndTheOthersAreNot() = rig {
        a.ask("Q-1"); read()
        assertTrue(chat.near(a.server.id))
        assertFalse(chat.near(b.server.id))
        val before = a.lists to b.lists
        kotlinx.coroutines.runBlocking { vm.waiting.round(all = false) }
        assertEquals(before.first + 1 to before.second, a.lists to b.lists)
        vm.screen = Screen.Home
        kotlinx.coroutines.runBlocking { vm.waiting.round(all = false) }
        assertEquals(before.first + 1, a.lists)
    }

    @Test fun aServerWithoutTheToolIsAskedOnceAndShowsNothing() = rig {
        a.hasTool = false
        repeat(4) { read() }
        assertEquals(1, a.lists)
        assertEquals(0, cards().size + chat.others(a.server.id, cards()))
        assertNull(vm.notice)
    }

    @Test fun aReadThatFailsKeepsTheCard() = rig {
        a.ask("Q-1"); read()
        a.listFails = true; read()
        assertEquals(1, cards().size)
        assertFalse(vm.waiting.fresh(a.server.id))
        a.listFails = false; read()
        assertTrue(vm.waiting.fresh(a.server.id))
    }

    @Test fun aQueueInTroubleKeepsTheCardAndTheTap() = rig {
        a.ask("Q-1"); read()
        offline(); tap(card())
        online(); a.listExit = 1; read(); idle()
        assertEquals(1 to 0, cards().size to a.decided.size)
        a.listExit = 0; read(); idle()
        assertEquals(listOf("Q-1" to "approve"), a.sent())
    }

    // ---- with a code ----

    private fun AskRig.typed() = a.others.filter { "send-text" in it || "send-keys" in it || "'run'" in it || "'prompt'" in it }
    /** This login may not decide without a code: the first tap finds that out. */
    private fun AskRig.locked() { a.decideExit = 5; tap(cards().first()); assertTrue(vm.waiting.needsCode(a.server.id)) }
    private fun AskRig.answer(vararg picks: Pair<AskRow, Boolean>, code: String = "123456") = runBlocking { vm.waiting.answerWithCode(a.server.id, picks.toList(), code) }.also { idle() }

    @Test fun aCodeIsAskedForOnlyWhenTheComputerRefusesThisLogin() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read()
        assertFalse(vm.waiting.needsCode(a.server.id))
        tap(cards().first())
        assertFalse(vm.waiting.needsCode(a.server.id))
        locked()
        assertFalse("not on another server", vm.waiting.needsCode(b.server.id))
        a.connection = Any()
        assertFalse("a new connection is asked again", vm.waiting.needsCode(a.server.id))
    }

    /** Every kind of pane, busy or with a draft: the app asks and answers the queue itself, and types nothing into the pane. */
    @Test fun everyKindOfPaneIsAnsweredWithACodeAndNothingIsTypedThere() {
        for (agent in listOf("claude", "codex", "pi", "omp", "opencode", "agy", "grok", "copilot", "muse", "vibe", "kiro", "junie", "freehand", "")) rig {
            val pane = a.pane().copy(agent = agent, status = com.billmongan.herdrdroid.herdr.Status.WORKING)
            state("panes", listOf(pane)); state("paneText", "half a message"); state("paneTextPane", pane.id)
            a.ask("Q-1", agent = agent); a.ask("Q-2", agent = agent); a.ask("Q-3", tab = "elsewhere", agent = "codex"); read()
            locked()
            val rows = cards(pane)
            assertEquals(agent, listOf("Q-1", "Q-2"), rows.map { it.item.id })
            val (one, two) = rows
            answer(one to true, two to false)
            assertEquals(agent, listOf(listOf("answer", "-", "yes", "Q-1:${one.item.digest}", "no", "Q-2:${two.item.digest}")), a.answers)
            assertEquals(agent, listOf("123456\n"), a.stdin)
            assertEquals(agent, 2, chat.done(a.server.id, pane).size)
            // The list line in this pane shows the others' requests too.
            assertEquals(agent, listOf("Q-3"), chat.rows(a.server.id, pane, "Two wait.\n! demo-ask-queue").map { it.item.id })
            assertTrue(agent, vm.queued.isEmpty())
            assertEquals(agent, emptyList<String>(), typed())
        }
    }

    @Test fun aRequestShowsWhereItsNameOrTheListIsMentioned() = rig {
        a.ask("Q-1", tab = "elsewhere"); a.ask("Q-12", tab = "elsewhere"); read()
        fun ids(text: String) = chat.rows(a.server.id, a.pane(), text).map { it.item.id }
        assertEquals(emptyList<String>(), ids(""))
        assertEquals(listOf("Q-1"), ids("It waits as Q-1."))
        for (all in listOf("! demo-ask-queue", "Send `! demo-ask-queue` when you can", "me@host:~$ ask-queue list", "! demo-ask-queue answer CODE yes 1", "demo-ask-queue")) assertEquals(all, 2, ids(all).size)
        for (none in listOf("The demo-ask-queue tool is new", "xQ-1", "! my-task-queue")) assertEquals(none, 0, ids(none).size)
    }

    /** An agent that names the queue's command gives you nothing to run or to fill in: the requests are cards already. */
    @Test fun theQueuesOwnCommandsHaveNoRunCardWhereTheAppReadsTheQueue() = rig {
        fun named(vararg lines: String) = vm.bangCards.seen(a.server.id, a.pane(), lines.flatMap { BangCommands.find("Look:\n```\n! $it\n```") }, 1)
        a.ask("Q-1"); read()
        named("demo-ask-queue", "demo-ask-queue answer CODE yes 1", "demo-ask-queue show 1", "make test")
        assertEquals(listOf("make test"), vm.bangCardsInPane(a.pane()).map { it.request.command })
        assertEquals(listOf("make test"), vm.bangCardsShown().map { it.request.command })
        a.listFails = true; read()
        assertTrue("without the app's own list the command is offered again", "demo-ask-queue" in vm.bangCardsInPane(a.pane()).map { it.request.command })
    }

    @Test fun anotherNameForTheToolIsTheOnlyOneThatCounts() = rig {
        vm.changeApprovalTool(a.server.id, "gatekeeper")
        a.ask("Q-1", tab = "elsewhere"); read()
        assertEquals(1, chat.rows(a.server.id, a.pane(), "! gatekeeper list").size)
        assertEquals(0, chat.rows(a.server.id, a.pane(), "The gatekeeper is new").size)
        vm.bangCards.seen(a.server.id, a.pane(), listOf("gatekeeper answer CODE yes 1", "make test").flatMap { BangCommands.find("Look:\n```\n! $it\n```") }, 1)
        assertEquals(listOf("make test"), vm.bangCardsInPane(a.pane()).map { it.request.command })
        assertEquals("", vm.approvalTool(b.server.id))
        assertEquals("kept", "gatekeeper", AppViewModel(app).approvalTool(a.server.id))
        vm.changeApprovalTool(a.server.id, "")
        assertEquals("", AppViewModel(app).approvalTool(a.server.id))
    }

    @Test fun aPaneThatClosesMeanwhileLosesNothing() = rig {
        a.ask("Q-1"); read(); locked()
        val row = card()
        state("panes", emptyList<Pane>())
        answer(row to true)
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
        a.ask("Q-2"); read()
        assertEquals("still in the list", listOf("Q-2"), vm.waiting.open().map { it.item.id })
    }

    @Test fun aRefusedCodeIsSaidAndNothingIsSentAgain() = rig {
        a.ask("Q-1"); read(); locked()
        val row = card()
        val said = checkNotNull(answer(row to true, code = "000000"))
        assertEquals(mapOf(row.key to "The code was not accepted: it is wrong, too old or already used. Nothing changed."), said)
        read(); read()
        assertEquals("no answer by itself", 1, a.answers.size)
        assertEquals(1, cards().size)
        assertTrue(vm.waiting.needsCode(a.server.id))
        answer(row to true)
        assertEquals(listOf("Approved: Q-1, worker. Made up."), done())
    }

    @Test fun eachRowSaysWhatBecameOfIt() = rig {
        a.ask("Q-1"); a.ask("Q-2"); a.ask("Q-3"); a.ask("Q-4"); read(); locked()
        val rows = cards()
        a.items.remove("Q-2"); a.end("Q-3", "denied", "telegram"); a.items.getValue("Q-4").put("masked", true)
        val said = checkNotNull(answer(*rows.map { it to true }.toTypedArray()))
        assertEquals(listOf("Approved: Q-1, worker. Made up.", ASK_CHANGED, "Already denied from Telegram. Nothing was sent.", ASK_MASKED), rows.map { said[it.key] })
    }

    @Test fun anAnswerThatMayHaveArrivedIsNeverRepeated() = rig {
        a.ask("Q-1"); read(); locked()
        a.answerBreaks = true
        assertTrue(checkNotNull(answer(card() to true)).values.single().startsWith("The app couldn't tell whether"))
        a.answerBreaks = false
        read(); read(); idle()
        assertEquals(1, a.answers.size)
    }

    @Test fun nothingGoesOutForARowThatChangedOrWithoutSixDigits() = rig {
        a.ask("Q-1"); a.ask("Q-2"); read(); locked()
        val rows = cards()
        for (code in listOf("", "12345", "1234567", "12345a")) assertEquals(emptyMap<String, String>(), answer(rows[0] to true, code = code))
        a.ask("Q-1", command = "touch other.txt"); read()
        val said = checkNotNull(answer(rows[0] to true, rows[1] to true))
        assertEquals(ASK_CHANGED, said[rows[0].key])
        assertTrue(said.getValue(rows[1].key).startsWith("Nothing was sent."))
        assertEquals(0, a.answers.size)
    }

    @Test fun aToolWithoutCodesSaysSo() = rig {
        a.ask("Q-1"); read(); locked()
        a.code = null
        assertNull(answer(card() to true))
        tap(card()); vm.waiting.batch.code("123456"); idle()
        assertEquals(ASK_NO_CODE_WAY, vm.waiting.batch.results.single().text)
    }

    @Test fun theCodeIsInNoCommandLogOrNotice() = rig {
        val log = com.billmongan.herdrdroid.diag.DiagLog
        log.clear()
        a.ask("Q-1"); read(); locked()
        val batch = vm.waiting.batch
        tap(card()); batch.code("000000"); idle()
        assertTrue(batch.codeNote.orEmpty().startsWith("The code was not accepted"))
        batch.code("123456"); idle()
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
        val kept = a.answers.toString() + a.others + log.text() + vm.notice + vm.queued + batch.codeNote + batch.results
        assertFalse("123456" in kept || "000000" in kept)
    }

    // ---- the notification ----

    private fun shown() = Shadows.shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        .filter { it.extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.contains("needs you") == true || it.publicVersion?.extras?.getCharSequence(NotificationCompat.EXTRA_TEXT) == "An approval is waiting" }

    @Test fun aNewRequestAlertsLikeAQuestionAndNamesNoCommand() = rig {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        state("watching", true)
        a.ask("Q-1", command = "secret-command --now", summary = "Runs the secret thing."); read()
        assertEquals("its chat is on screen", 0, shown().size)
        state("foreground", false)
        assertTrue(chat.near(a.server.id) && chat.near(b.server.id))
        a.ask("Q-2", command = "secret-command --later", summary = "Runs the secret thing."); read()
        val n = shown().single()
        assertEquals("Claude needs you · fixture-a", n.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals("2 commands wait for your approval. Open the chat to read and answer.", n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        assertEquals(Notify.ATTENTION, n.channelId)
        assertEquals(0, n.actions.orEmpty().size)
        val public = checkNotNull(n.publicVersion)
        assertEquals("An approval is waiting", public.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        for (e in listOf(n.extras, public.extras)) assertFalse("secret" in e.keySet().joinToString { k -> @Suppress("DEPRECATION") e.get(k).toString() })
        a.items.clear(); read()
        assertEquals("gone with the requests", 0, shown().size)
    }

    @Test fun whileLockedOnlyThatSomethingWaitsIsTold() = rig {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        state("watching", true)
        state("foreground", false)
        state("locked", true)
        a.ask("Q-1"); read()
        val n = shown().single()
        assertEquals("HerdrDroid is locked", n.extras.getCharSequence(NotificationCompat.EXTRA_TITLE).toString())
        assertEquals(Notify.LOCKED_TEXT, n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        state("locked", false)
        assertEquals("nothing of the read was kept", 0, vm.waiting.open().size)
        read()
        assertNotNull(cards().single())
    }
}
