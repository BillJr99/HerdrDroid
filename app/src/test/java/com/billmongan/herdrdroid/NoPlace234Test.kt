package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.AskAnswer
import com.billmongan.herdrdroid.questions.answerRecommended
import com.billmongan.herdrdroid.questions.recommendations
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 2.3.4 (the user: "refused to send an answer because it said the computer has as many tasks as it can take, never refuse"):
 * a computer with no free channel ran nothing, so the app keeps the answer and sends it by itself, once.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NoPlace234Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val said = mutableListOf<String>()

    private fun AdviceRig.asked(list: Boolean): HeldAnswer {
        question(a, cleanupMenu)
        look()
        val card = checkNotNull(entry(a).prompt)
        val choice = card.choices.single { it.label == "Keep everything" }
        return HeldAnswer(a.server.id, checkNotNull(vm.paneOn(a.server.id, "p1")), card, AnswerAct.Pick(choice), choice.label, fromQuestions = list, feedback = { said += it })
    }
    private fun AdviceRig.held() = vm.heldAnswer(a.server.id, "p1")

    private fun waitsAndGoes(list: Boolean) = adviceRig {
        val answer = asked(list)
        a.noPlace = 3
        vm.giveAnswer(answer)
        settle { a.askedForAPlace == 1 && held()?.phase == AnswerPhase.HELD }
        assertEquals("Waiting for the server", vm.heldTitle(held()))
        settle { a.keys.isNotEmpty() && held() == null }
        assertEquals("once", listOf("down down down enter"), listOf(a.keys.joinToString(" ")))
        assertEquals(3, a.askedForAPlace)
        assertEquals("nothing is said to have failed", emptyList<String>(), said)
    }

    @Test fun anAnswerFromTheListWaitsAndGoesOnce() = waitsAndGoes(list = true)
    @Test fun anAnswerFromTheChatWaitsAndGoesOnce() = waitsAndGoes(list = false)

    @Test fun itIsNotGivenToAnotherQuestionThatCameMeanwhile() = adviceRig {
        val answer = asked(list = true)
        a.noPlace = 1
        a.afterNoPlace = { a.worker.frame = cleanupMenu.replace("Which cleanup action should", "Which backup action should") }
        vm.giveAnswer(answer)
        settle { said.isNotEmpty() || a.keys.isNotEmpty() }
        assertEquals(emptyList<String>(), a.keys)
        assertTrue("$said", said.isNotEmpty())
    }

    @Test fun aQuestionThatWasAnsweredMeanwhileIsOverWithoutAnError() = adviceRig {
        val answer = asked(list = true)
        a.noPlace = 1
        a.afterNoPlace = { a.worker.frame = "Done.\n❯ "; a.worker.status = "idle"; ask.state("panes", a.panes()) }
        vm.giveAnswer(answer)
        settle { held() == null }
        assertNull("no card is left to dismiss", held())
        assertEquals(emptyList<String>(), a.keys)
    }

    @Test fun cancelStopsItWhileItWaits() = adviceRig {
        val answer = asked(list = true)
        a.noPlace = Int.MAX_VALUE
        vm.giveAnswer(answer)
        settle { held()?.phase == AnswerPhase.HELD }
        vm.cancelAnswer(checkNotNull(held()))
        a.noPlace = 0
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(emptyList<String>(), a.keys)
    }

    /** More refusals than a decision has tries: none of them was one. */
    @Test fun anApprovalWaitsAndIsDecidedOnce() = adviceRig {
        a.ask("Q-1"); look()
        a.noPlace = 5
        vm.waiting.batch.send("list", listOf(AskAnswer(vm.waiting.open().single(), true)))
        settle { a.askedForAPlace == 1 && vm.waiting.batch.results.none { it.done } && vm.waiting.chat.allHeld().isNotEmpty() }
        assertEquals(1, vm.waiting.chat.allHeld().size)
        repeat(8) { round(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); ask.idle() }
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(5, a.askedForAPlace)
    }

    /** The code never left the phone, so the same one may go. It is taken once. */
    @Test fun aCodeThatFoundNoPlaceGoesOnce() = adviceRig {
        a.decideExit = 5
        a.ask("Q-1"); look()
        vm.waiting.batch.send("list", listOf(AskAnswer(vm.waiting.open().single(), true)))
        settle { vm.waiting.batch.pending.isNotEmpty() }
        a.noPlace = 2
        vm.waiting.batch.code("123456")
        settle { a.items.getValue("Q-1").getString("status") != "open" }
        assertEquals("approved", a.items.getValue("Q-1").getString("status"))
        assertEquals(1, a.answers.size)
        assertEquals(2, a.askedForAPlace)
    }

    @Test fun answerAllWaitsForAPlaceForEachOfThem() = adviceRig {
        question(a, cleanupMenu); a.ask("Q-1")
        look(); later()
        a.leadAnswers("Which cleanup", "Keep everything"); a.leadAnswers("Q-1", "no")
        later()
        a.noPlace = 2
        vm.answerRecommended(vm.recommendations().coordinator)
        settle { a.askedForAPlace == 2 }
        repeat(6) { round(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); ask.idle() }
        settle { a.keys.any { "enter" in it } && a.decided.isNotEmpty() }
        assertEquals("down down down enter", a.keys.joinToString(" "))
        assertEquals(listOf("Q-1" to "deny"), a.decided.map { it[0] to it[1] })
    }
}
