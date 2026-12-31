package com.billmongan.herdrdroid

import android.os.Looper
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
            f.afterSend = "> "
            val choice = card.choices.first()
            f.vm.giveAnswer(HeldAnswer(server, pane, card, AnswerAct.Pick(choice), choice.label, fromQuestions = true))
            f.drainUntil { !f.vm.answerInFlight(server, pane.id) }
            assertEquals(EntryState.ANSWERED, f.vm.questionsFeed.aggregator.entry(key)?.state)
            assertTrue(f.vm.visibleInboxQuestions().none { it.key == key && it.state == EntryState.READY })
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
