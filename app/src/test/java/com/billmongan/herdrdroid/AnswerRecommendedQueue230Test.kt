package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.recommendations
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.0: queue requests answered by "Answer N as recommended": one batch, each alone, one code. */
@RunWith(AndroidJUnit4::class)
class AnswerRecommendedQueue230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try {
            rig.a.ask("Q-1"); rig.a.suggest("Q-1")
            rig.b.ask("Q-2"); rig.b.suggest("Q-2", "no")
            rig.read()
            rig.test()
        } finally { rig.close(); rig.a.home.deleteRecursively(); rig.b.home.deleteRecursively() }
    }

    private fun AskRig.tap(drawn: List<com.billmongan.herdrdroid.questions.Recommended>) {
        // The bar marks a command read once all of it was on the screen.
        drawn.forEach { d -> d.mustRead?.let { vm.waiting.batch.read[it] = true } }
        vm.answerRecommended(drawn); idle()
    }

    @Test fun aYesWhoseCommandWasNeverOnScreenIsNotSent() = rig {
        vm.answerRecommended(vm.recommendations().picks); idle()
        assertEquals(0, a.decided.size)
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
    }

    @Test fun coordinatorYesCountsButWaitsForTheWholeCommand() = rig {
        a.suggest("Q-1", by = "lead")
        val folder = java.io.File(a.hints, "coordinator").apply { mkdirs() }
        java.io.File(a.hints, "Q-1.json").copyTo(java.io.File(folder, "Q-1.json"))
        a.suggest("Q-1", "no")
        read()
        val drawn = vm.recommendations().picks
        assertEquals(listOf("Approve", "Deny"), drawn.map { it.answer })
        assertEquals("lead", drawn.first().by)
        assertEquals(row("Q-1").key, drawn.first().mustRead)
        vm.answerRecommended(drawn); idle()
        assertEquals(0, a.decided.size)
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
        tap(vm.recommendations().picks)
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
    }

    @Test fun theSuggestedAnswersGoTogether() = rig {
        val drawn = vm.recommendations()
        assertEquals(listOf("Approve", "Deny"), drawn.picks.map { it.answer })
        assertEquals("helper", drawn.picks.first().by)
        tap(drawn.picks)
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
        assertEquals("2 answered", vm.recommendedRun.line)
    }

    /** The same id and words, another request: what was drawn is not sent, and the other answer is not held back. */
    @Test fun aRequestReplacedByAnotherWithTheSameWordsIsNotSentAndStopsNoOther() = rig {
        val drawn = vm.recommendations().picks
        a.ask("Q-1", digest = AskSide.digestOf("a later one")); a.suggest("Q-1")
        tap(drawn)
        assertEquals(0, a.decided.size)
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
        assertEquals("1 answered, 1 changed: open", vm.recommendedRun.line)
    }

    @Test fun aLinkLostHalfWayLeavesThatOneOpen() = rig {
        a.decideExit = null
        tap(vm.recommendations().picks)
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
        assertEquals("1 answered, 1 changed: open", vm.recommendedRun.line)
    }

    @Test fun aRequestWithoutASuggestionNeedsItsOwnAnswer() = rig {
        a.ask("Q-3")
        read()
        val now = vm.recommendations()
        assertEquals(2, now.picks.size)
        assertEquals(1, now.others)
    }
}
