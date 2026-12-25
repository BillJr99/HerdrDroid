package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.TEXT_QUESTION_NEW
import com.billmongan.herdrdroid.ui.TextQuestion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.5: "1. Review" was sent although 1 meant Publish by then, because only the question was compared. A tapped answer is
 * found by its words among the answers that are there now, by itself and with Answer all.
 */
@RunWith(AndroidJUnit4::class)
class ChosenAnswer235Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val rule = "─".repeat(80)
    private fun asks(vararg options: String, question: String = "Which one next?") =
        "The beds are dug.\n\n$question\n\n" + options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n")
    private fun screen(message: String) =
        message.lines().mapIndexed { i, r -> if (i == 0) "● $r" else if (r.isEmpty()) "" else "  $r" }.joinToString("\n") + "\n\n✻ Baked for 41s\n\n$rule\n❯ \n$rule\n  ⏵⏵ auto mode on"

    private val AdviceSide.pane: Pane get() = panes().single { it.id == "p1" }
    /** What was typed into the agent; the notices to the coordinator hold JSON. */
    private val AdviceSide.typed get() = prompts.filter { '{' !in it }
    private fun AdviceRig.waits(side: AdviceSide, message: String): ProseWait {
        vm.prose.note(side.server.id, side.pane, checkNotNull(TextQuestion.of(message)), null)
        return vm.prose.open().single { it.serverId == side.server.id }
    }
    private fun ProseWait.pick(label: String) = question.choices.single { it.label == label }

    /** What a tap on [label] of [w] sends when the pane shows [now]. */
    private fun AdviceRig.out(w: ProseWait, label: String, now: String, all: Boolean = false, pane: Pane = w.pane, log: List<Item>? = null) =
        runBlocking { vm.prose.outgoing(w.copy(pick = w.pick(label), mustShow = all), pane, now, w.pick(label).send) { log } }

    @Test fun theAnswerIsFoundByItsWords() = adviceRig {
        val w = waits(a, asks("Review", "Publish"))
        val changed = null to ProseQuestions.CHANGED
        for (all in listOf(false, true)) {
            fun out(now: String) = out(w, "Review", screen(now), all)
            assertEquals("1. Review" to "", out(asks("Review", "Publish")))
            assertEquals("another order", "2. Review" to "", out(asks("Publish", "Review")))
            assertEquals("one more", "3. Review" to "", out(asks("Publish", "Wait", "Review")))
            assertEquals("swapped for another", changed, out(asks("Delete", "Publish")))
            assertEquals("there twice", changed, out(asks("Review", "Review")))
            assertEquals("only a part of it", changed, out(asks("Review and publish", "Wait")))
            assertEquals("another question", changed, out(asks("Review", "Publish", question = "Which one should go?")))
            assertEquals("no list any more", changed, out("The beds are dug.\n\nWhich one next?"))
        }
        assertEquals("your own words need only the question", "1. Review", runBlocking { vm.prose.outgoing(w, w.pane, screen(asks("Delete", "Publish")), "1. Review") { null } }.first)
    }

    @Test fun punctuationCountsAndSpacesDoNot() = adviceRig {
        val w = waits(a, asks("Delete it?", "Keep  the\u00a0log", question = "Which one is it?"))
        assertEquals(null to ProseQuestions.CHANGED, out(w, "Delete it?", screen(asks("Delete it.", "Keep the log", question = "Which one is it?"))))
        assertEquals("2. Keep the log" to "", out(w, w.question.choices[1].label, screen(asks("Delete it?", "Keep the log", question = "Which one is it?"))))
    }

    /** The list stands above the question, and its first rows are off the screen. */
    @Test fun aListThatIsNotAllOnTheScreenComesFromTheLogOnlyWhenItEndsWithThatQuestion() = adviceRig {
        fun list(vararg options: String) = options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n") + "\n\nWhich one first?"
        val whole = list("Review", "Publish", "Wait")
        val w = waits(a, whole)
        val shown = screen("2. Publish\n3. Wait\n\nWhich one first?").replace("● ", "  ")
        val you = UserItem("u", "dig the beds")
        for (all in listOf(false, true)) {
            fun out(vararg log: Item) = out(w, "Review", shown, all, log = log.toList())
            assertEquals("1. Review" to "", out(you, TextItem("t", whole)))
            val changed = null to ProseQuestions.CHANGED
            assertEquals("no log", changed, out(w, "Review", shown, all))
            assertEquals("it went on since", changed, out(you, TextItem("t", whole), UserItem("u2", "[FROM:north] hi"), TextItem("t2", "Hello.")))
            assertEquals("the log has another list than the screen", changed, out(you, TextItem("t", list("Review", "Delete", "Wait"))))
            assertEquals("the end of its list is not on the screen", changed, out(you, TextItem("t", list("Review", "Publish", "Wait", "Burn"))))
        }
    }

    /** The agent went on: the message names the question and the answer, and has no number that could mean something else. */
    @Test fun aLateTapHasNoNumber() = adviceRig {
        val w = waits(a, asks("Review", "Publish"))
        val busy = w.pane.copy(status = Status.WORKING)
        assertEquals("Answer to your question \"Which one next?\": Review", out(w, "Review", screen("The hose is mended."), pane = busy).first)
        assertNull("not with Answer all", out(w, "Review", screen("The hose is mended."), all = true, pane = busy).first)
        assertEquals("nothing shows it, and no log says so", null to ProseQuestions.CHANGED, out(w, "Review", screen("The hose is mended.")))
        assertEquals("Answer to your question \"Which one next?\": Review", out(w.copy(moved = true), "Review", screen("The hose is mended.")).first)
    }

    /** A question at the end of the screen is open, also when herdr calls the agent at work: then nothing is late. */
    @Test fun aTapIsLateOnlyWhenNoQuestionIsOpen() = adviceRig {
        val w = waits(a, asks("Review", "Publish")).copy(moved = true)
        val changed = null to ProseQuestions.CHANGED
        for (pane in listOf(w.pane, w.pane.copy(status = Status.WORKING))) {
            fun out(now: String) = out(w, "Review", screen(now), pane = pane)
            assertEquals("the same question with other answers", changed, out(asks("Wait", "Publish")))
            assertEquals("another question", changed, out(asks("Review", "Publish", question = "Which bed comes first?")))
            assertEquals("still open", "2. Review" to "", out(asks("Publish", "Review")))
        }
    }

    @Test fun anAnswerThatCouldDoHarmNeverGoesLateAndItsCardStays() = adviceRig {
        val gone = screen("The hose is mended.")
        for (side in listOf(a, b)) for (label in listOf("Delete the old logs", "Publish it", "Pay for the seeds")) {
            side.worker.frame = gone
            val w = waits(side, asks("Review", label)).copy(moved = true)
            assertEquals(null to ProseQuestions.TOO_LATE, out(w, label, gone))
            assertEquals("a harmless answer beside it goes", "Answer to your question \"Which one next?\": Review", out(w, "Review", gone).first)
            assertEquals(false, tap(side, w, label))
            assertEquals(emptyList<String>(), side.typed)
            val still = vm.prose.open().single { it.serverId == side.server.id }
            assertEquals(listOf("Review", label), still.question.choices.map { it.label })
            assertTrue(vm.prose.failed(still).orEmpty().startsWith("Not sent: the agent has gone on"))
        }
        val w = waits(a, asks("Yes", "No", question = "Which one is it for deleting the logs?")).copy(moved = true)
        assertEquals("the question says it", null to ProseQuestions.TOO_LATE, out(w, "Yes", gone))
    }

    /** The tap itself, on the open server and on another: what is typed, the card after it, and the one line. */
    private fun AdviceRig.tap(side: AdviceSide, w: ProseWait, label: String): Boolean {
        side.prompts.clear()
        var ended: Boolean? = null
        vm.prose.answer(w, w.pick(label).send, w.pick(label)) { ended = it }
        settle { ended != null }
        return ended == true
    }

    @Test fun aTapSendsTheNumberThatItsAnswerHasNow() = adviceRig {
        for (side in listOf(a, b)) {
            side.worker.frame = screen(asks("Publish", "Review"))
            val w = waits(side, asks("Review", "Publish"))
            assertTrue(tap(side, w, "Review"))
            settle { side.typed.isNotEmpty() }
            assertEquals(listOf("2. Review"), side.typed)
            assertTrue(vm.prose.open().none { it.serverId == side.server.id })
        }
    }

    @Test fun anAnswerThatIsGoneSendsNothingAndTheCardIsTheNewOne() = adviceRig {
        for (side in listOf(a, b)) {
            side.worker.frame = screen(asks("Delete", "Publish"))
            val w = waits(side, asks("Review", "Publish"))
            assertEquals(false, tap(side, w, "Review"))
            assertEquals(emptyList<String>(), side.typed)
            val now = vm.prose.open().single { it.serverId == side.server.id }
            assertEquals(listOf("Delete", "Publish"), now.question.choices.map { it.label })
            assertNull("no line stays on the card", vm.prose.failed(now))
            assertEquals(TEXT_QUESTION_NEW, vm.notice)
            settle { vm.notice == null }
            assertNull("the line goes by itself", vm.notice)
        }
    }

    /** A screen that the app reads between its look and the write. */
    @Test fun aNewerScreenStopsTheWrite() = adviceRig {
        a.worker.frame = screen(asks("Review", "Publish"))
        val w = waits(a, asks("Review", "Publish"))
        a.onGet = { a.worker.frame = screen(asks("Delete", "Publish")); runBlocking { vm.prose.read(a.server.id, w.pane, a.worker.frame) } }
        tap(a, w, "Review")
        settle { vm.notice == TEXT_QUESTION_NEW }
        assertEquals(emptyList<String>(), a.typed)
        assertEquals(listOf("Delete", "Publish"), vm.prose.open().single().question.choices.map { it.label })
        assertEquals("nothing is left in the message box", "", vm.composerDraft("p1"))
    }
}
