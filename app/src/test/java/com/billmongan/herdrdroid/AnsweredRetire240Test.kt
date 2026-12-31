package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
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
            assertEquals(emptyList(), rig.vm.waiting.open().map { it.item.id })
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
