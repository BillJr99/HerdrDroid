package com.billmongan.herdrdroid

import android.os.Looper
import com.billmongan.herdrdroid.herdr.StructuredQuestion
import kotlinx.coroutines.runBlocking
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QTab
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.3.22: an answered card must leave Waiting on You at once, not flash back
 * until the next read. A recorded decision retires its queue row; a sent
 * answer retires its feed entry (generation-gated, so a new question still
 * shows). Refused answers and lost connections keep their cards: covered by
 * AnswerRefresh234Test (ASK_CHANGED stays) and the offline tests there.
 */
@RunWith(AndroidJUnit4::class)
class AnsweredRetire240Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    @Test fun aDecidedRequestLeavesTheListAtOnce() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1")
            rig.read()
            rig.send(rig.row("Q-1") to true)
            assertEquals(emptyList<String>(), rig.vm.waiting.open().map { it.item.id })
        } finally {
            rig.close()
        }
    }

    @Test fun aLateDecisionDoesNotRetireAChangedRequest() {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1")
            val old = rig.read().single()
            rig.a.ask("Q-1", command = "touch another.txt")
            val fresh = rig.read().single()
            assertTrue(fresh.key != old.key)
            rig.vm.waiting.retireDecided(old)
            assertEquals(fresh, rig.vm.waiting.open().single())
        } finally {
            rig.close()
        }
    }

    @Test fun decidingAlsoRetiresTheMatchingChatCard() {
        val rig = AskRig()
        try {
            val pane = rig.a.pane()
            val command = "touch Q-1.txt"
            rig.a.ask("Q-1", command = command, tab = pane.id)
            val row = rig.read().single()
            val card = Prompt("Run this?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)),
                parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, command))))
            assertEquals(pane, rig.vm.waiting.chat.paneFor(row))
            val cache = rig.vm.cardCache
            cache.put(row.serverId, CachedCard(pane, card, "", android.os.SystemClock.elapsedRealtime()))
            assertTrue(cache.get(row.serverId, pane.id, pane) != null)
            rig.send(row to true)
            assertTrue(rig.vm.waiting.open().isEmpty())
            assertTrue(cache.get(row.serverId, pane.id, pane) == null)
        } finally { rig.close() }
    }

    @Test fun ticksNavigationAndIntermediateAnswersStayUntilAFreshRead() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val feed = vm.questionsFeed
            val agg = feed.aggregator
            val src = QuestionSource(rig.a.server.id, "Fixture", true, rig.a.pane(), connection = Any())
            agg.update(listOf(src))
            val choices = listOf("Blue", "Red", "Green").mapIndexed { i, name -> Choice(name, "${i + 1}", false) }
            val check = Prompt("Pick colors", choices, multi = true)
            val one = Prompt("Pick one", choices, parts = QuestionParts(listOf(
                QTab("Color", false, true), QTab("Size", false, false), QTab("Submit", false, false, true)), emptyList()))
            fun step(prompt: Prompt, action: AnswerAct) {
                agg.applyRead(src, QuestionRead(prompt, Any()))
                feed.publish()
                val entry = feed.entries.single()
                val held = HeldAnswer(src.serverId, src.pane, prompt, action, "Test", fromQuestions = true)
                held.questionGeneration = entry.generation
                val id = src.serverId to src.pane.id
                vm.heldAnswers[id] = held
                assertTrue(!vm.submittingCard(src.serverId, src.pane, prompt))
                vm.heldAnswers.remove(id)
                val stale = agg.beginRead(src.key)
                vm.finishQuestion(held)
                agg.applyRead(src, QuestionRead(prompt, Any()), stale)
                val pending = feed.entries.single()
                assertEquals(EntryState.READY, pending.state)
                assertEquals(entry.generation, pending.generation)
                assertEquals(prompt, pending.prompt)
                assertTrue(checkNotNull(agg.entry(src.key)).target == null)
                agg.applyRead(src, QuestionRead(prompt, Any()))
                assertTrue(checkNotNull(agg.entry(src.key)).target != null)
                assertEquals(entry.generation, checkNotNull(agg.entry(src.key)).generation)
            }
            step(check, AnswerAct.Pick(choices.first()))
            step(one, AnswerAct.Key("right"))
            step(one, AnswerAct.Pick(choices.first()))
        } finally { rig.close() }
    }

    private val edit = """
        Edit file src/example.kt
        - val size = 3
        + val size = 4
        shift+tab to auto-approve file edits
        Accept this file edit?
        > 1. Yes, accept this change
          2. No, reject this change
          ↑/↓ Navigate · f full diff
          esc to cancel                  Gemini Neon · high · ⚠ 1 needs you · alt+[ agents
    """.trimIndent()

    @Test fun sendingOnlyTheLastAnswerClearsItsOwnServerAndFailureRestoresIt() {
        val rig = AskRig()
        try {
            val vm = rig.vm
            val a = rig.a.server.id
            val b = rig.b.server.id
            val here = rig.a.pane().copy(status = Status.NEEDS_YOU)
            val there = rig.b.pane().copy(status = Status.NEEDS_YOU)
            rig.state("panes", listOf(here))
            val fleet = rig.field("fleet").get(vm) as Fleet
            fleet.seedForTest(rig.b.server, rig.b.ssh, rig.b.client,
                FleetState(rig.b.server, listOf(there), null, System.currentTimeMillis()))
            rig.state("serverHealth", mapOf(b to AppViewModel.ServerHealth(AppViewModel.Health.NEEDS_YOU, "Waiting", 1)))
            val choice = Choice("Blue", "1", false)
            val card = Prompt("Choose a color", listOf(choice, Choice("Red", "2", false)))
            val src = QuestionSource(a, "Here", true, here, connection = Any())
            val feed = vm.questionsFeed
            feed.aggregator.update(listOf(src))
            feed.aggregator.applyRead(src, QuestionRead(card, Any()))
            feed.publish()
            val held = HeldAnswer(a, here, card, AnswerAct.Pick(choice), "Blue")
            vm.heldAnswers[a to here.id] = held
            assertEquals(Status.WORKING, vm.shownStatus(here, a))
            assertEquals(0, vm.serverWaitingCount(a))
            assertEquals(AppViewModel.Health.UP, vm.healthFor(a)?.health)
            assertEquals(AppViewModel.Health.NEEDS_YOU, vm.healthFor(b)?.health)
            vm.heldAnswers[b to there.id] = HeldAnswer(b, there, card, AnswerAct.Pick(choice), "Blue")
            assertEquals(AppViewModel.Health.UP, vm.healthFor(b)?.health)
            assertEquals(0, vm.openQuestionCount())
            rig.a.ask("Q-2", tab = here.id)
            rig.read()
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(here, a))
            rig.send(rig.row("Q-2") to false)
            held.phase = AnswerPhase.HELD
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(here, a))
            held.phase = AnswerPhase.DROPPED
            assertEquals(1, vm.serverWaitingCount(a))
            held.phase = AnswerPhase.SENDING
            rig.state("panes", listOf(here, here.copy(id = "other")))
            assertEquals(AppViewModel.Health.NEEDS_YOU, vm.healthFor(a)?.health)
            feed.aggregator.applyRead(src, QuestionRead(card.copy(question = "Choose a second color"), Any()))
            feed.publish()
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(here, a))
        } finally { rig.close() }
    }

    @Test fun slowFeedReadCannotReopenASubmission() = readAcrossSubmit(feed = true)

    @Test fun slowPaneReadCannotReopenASubmission() = readAcrossSubmit(feed = false)

    private fun readAcrossSubmit(feed: Boolean) {
        val dialog = ClaudeAskSim(listOf("Size", "Shape").map {
            SimQ(it, "Choose a $it", false, listOf("First" to "", "Second" to ""))
        }, width = 100)
        dialog.press("1")
        dialog.press("2")
        val review = dialog.screen()
        val f = SuccessiveCardAnswerTest.Fixture("claude", review)
        val vm = f.vm
        try {
            f.foreground(true)
            f.reconnected()
            vm.holdReconnectForTest()
            val pane = checkNotNull(vm.pane("p1"))
            val key = "fixture" to pane.id

            fun read() {
                if (feed) {
                    vm.questionsFeed.reread("fixture|p1")
                    runBlocking { vm.questionsFeed.refreshNow() }
                } else f.readSelectedPane()
            }
            fun live(): Prompt? = if (feed) vm.questionsFeed.entries.singleOrNull()?.prompt
                else vm.cardDecisions["fixture|p1"]?.parsed
            repeat(3) { read() }
            val card = checkNotNull(live()) { "Missing review, feed=$feed, state=${vm.questionsFeed.entries.firstOrNull()?.state}" }
            assertTrue("Review must match itself", sameAsk(card, card))
            val plan = AnswerPlan(StructuredQuestion("call", card.question, emptyList(), false, true), emptyList(), 0)
            vm.questionRuns[key] = QuestionRun().also { it.plan = plan }
            // Finish Submit after the transport has started, before it returns the old screen.
            var submitted = false
            fun submit() {
                if (submitted) return
                submitted = true
                plan.finished = true
                vm.submittedQuestions[key] = AppViewModel.SubmittedQuestion(pane, card)
            }
            f.onPaneGet = ::submit
            f.afterGuardedVisibleRead = ::submit
            f.recentCapture = { submit(); review }
            read()
            assertTrue("The transport must have started", submitted)
            assertEquals("", plan.returned)
            assertTrue(plan.finished)
            assertEquals(Status.WORKING, vm.shownStatus(pane, key.first))
            read()
            assertTrue("Fresh read must reopen the review, pending=${vm.submittedQuestions.containsKey(key)}, " +
                "same=${live()?.let { sameAsk(card, it) }}, verdict=${vm.cardDecisions["fixture|p1"]?.verdict?.shows}",
                plan.returned.contains("still open"))
            assertTrue(!plan.finished)
            assertEquals(Status.NEEDS_YOU, vm.shownStatus(pane, key.first))
        } finally {
            vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun anAnsweredCardRetiresWithoutAnotherRead() {
        val f = SuccessiveCardAnswerTest.Fixture("agy", edit)
        try {
            f.readSelectedPane()
            val card = f.displayed()
            val pane = checkNotNull(f.vm.pane("p1"))
            val server = "fixture"
            val src = QuestionSource(server, "Fixture", true, pane, connection = Any())
            f.vm.questionsFeed.aggregator.update(listOf(src))
            f.vm.questionsFeed.aggregator.applyRead(src, QuestionRead(card, Any()))
            f.vm.questionsFeed.publish()
            shadowOf(Looper.getMainLooper()).idle()
            val key = "$server|${pane.id}"
            val was = checkNotNull(f.vm.questionsFeed.aggregator.entry(key))
            assertEquals(EntryState.READY, was.state)
            f.showTerminalQuestionAlert(card)
            assertTrue(f.terminalAlertIsShowing())
            f.afterSend = "> "
            val choice = card.choices.first()
            f.vm.giveAnswer(HeldAnswer(server, pane, card, AnswerAct.Pick(choice), choice.label, fromQuestions = true))
            assertTrue(!f.terminalAlertIsShowing())
            f.drainUntil { !f.vm.answerInFlight(server, pane.id) }
            assertEquals(EntryState.ANSWERED, f.vm.questionsFeed.aggregator.entry(key)?.state)
            assertTrue(f.vm.visibleInboxQuestions().none { it.key == key && it.state == EntryState.READY })
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
