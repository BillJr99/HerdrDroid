package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.*
import org.junit.Assert.*
import org.junit.Test

class QuestionRunTest {
    private val steps = listOf("Size", "Color", "Notes").map {
        StructuredStep(it, "Choose $it", listOf(StructuredOption("First"), StructuredOption("Second")), it == "Color")
    }
    private val ask = StructuredQuestion("call", "Choose Size", steps[0].options, false, true, steps, realCallId = true)
    private val binding = listOf("one")
    private fun plan() = AnswerPlan(ask, binding, 0)

    @Test fun earlyPickMovesPhoneAndNextWithinFiftyMsDoesNotSkip() {
        val p = plan()
        p.choose(0, 1, 100)
        p.go(2, 149)
        assertEquals(1, p.drawn)
        assertEquals(0, p.remote)
        assertEquals(listOf("Second"), p.answers[0])
        assertEquals(1, p.queue.size)
        p.go(2, 200)
        assertEquals(2, p.drawn)
    }

    @Test fun fastNextNextPreservesOrder() {
        val p = plan()
        p.go(1, 10)
        p.go(2, 20)
        assertEquals(2, p.drawn)
        assertEquals(listOf(1, 2), p.queue.map { it.to })
    }

    @Test fun heldChoiceReplacedAndSentChoiceCorrectedInOrder() {
        val p = plan()
        p.choose(0, 1, 100)
        p.choose(0, 0, 110)
        assertEquals(listOf("First"), p.queue.single().answer)
        val first = p.start()!!
        p.choose(0, 1, 200)
        assertEquals(listOf("First"), first.answer)
        assertEquals(listOf("Second"), p.queue.last().answer)
        assertNull(p.start())
    }

    @Test fun lostLinkWrongTabNewCallOrChangedOptionsReturnPicks() {
        for ((at, live, id) in listOf(Triple(1, ask, binding), Triple(0, ask.copy(callId = "new"), binding),
            Triple(0, ask, emptyList()), Triple(0, ask.copy(steps = steps.reversed()), binding))) {
            val p = plan()
            p.choose(0, 1, 1)
            assertFalse(p.accepts(at, live, id))
            p.fail("Check the live question")
            assertNull(p.start())
            assertEquals(listOf("Second"), p.answers[0])
        }
    }

    @Test fun exactQuestionAndOrderedLabelsAreBothRequired() {
        val rows = listOf(Choice("First", "1", false), Choice("Second", "2", false))
        val shown = Prompt("Choose Size", rows)
        assertEquals(rows, steps.first().liveChoices(shown))
        assertNull(steps.first().liveChoices(shown.copy(question = "Changed")))
        assertNull(steps.first().liveChoices(shown.copy(choices = rows.reversed())))
    }

    @Test fun threeEditsBecomeOneVisitAndTypingDoesNotSubmit() {
        val plan = AnswerPlan(ask, binding, 1)
        plan.checks(1, listOf("First"))
        plan.checks(1, listOf("First", "Second"))
        plan.checks(1, listOf("Second"))
        plan.go(2, 500)
        assertEquals(listOf(AnswerVisit(1, 2, listOf("Second"))), plan.queue)
        plan.type(2, "my answer")
        assertEquals("my answer", plan.answers[2]?.single())
        assertFalse(plan.queue.any { it.submit })
    }

    @Test fun submitTapWaitsBehindPicksAndNeverDuplicates() {
        val p = plan()
        p.choose(0, 1, 100)
        p.checks(1, listOf("First"))
        p.go(2, 200)
        p.type(2, "other")
        p.submit()
        p.submit()
        assertTrue(p.submitting)
        assertEquals(1, p.queue.count { it.submit })
        repeat(3) {
            val op = p.start()!!
            assertFalse(op.submit)
            p.confirm(op)
        }
        assertEquals(p.answers, p.confirmed)
        assertTrue(p.start()!!.submit)
        p.fail("Lost link")
        assertFalse(p.submitting)
        assertEquals(3, p.answers.size)
        assertNull(p.start())
    }
}
