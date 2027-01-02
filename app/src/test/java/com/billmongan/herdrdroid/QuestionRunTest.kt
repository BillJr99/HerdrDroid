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

    @Test fun choosingTheSameAnswerAfterBackOnlyMovesForward() {
        val p = plan()
        p.choose(0, 1, 100)
        p.go(0, 110)
        p.choose(0, 1, 120)
        assertEquals(1, p.drawn)
        assertEquals(listOf(1, 0, 1), p.queue.map { it.to })
        assertEquals(1, p.queue.count { it.answer != null })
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

    @Test fun capturedMultiSelectMapsOnlyTheFourLoggedOptions() {
        val screen = checkNotNull(javaClass.getResource(
            "/screens/claude/captured-2.1.332-ask2-multiselect/tab1-134.visible.txt")).readText()
        val live = checkNotNull(detectPrompt(screen, true, "claude"))
        val step = StructuredStep("Checks", "Which checks should run before code is merged into the main branch?",
            listOf("Linting", "Unit tests", "Security scan", "Manual review only").map { StructuredOption(it) }, true)
        assertEquals(live.question, 4, step.liveChoices(live)?.size)
    }

    @Test fun failurePreservesConfirmedAndUnsentAndRetryRequiresATap() {
        val p = plan()
        p.choose(0, 0, 1)
        p.confirm(p.start()!!)
        p.checks(1, listOf("Second"))
        p.go(2, 100)
        p.type(2, "my text")
        p.submit()
        p.fail("Disconnected")
        assertEquals(listOf("First"), p.confirmed[0])
        assertTrue(p.words().contains("my text"))
        assertNull(p.start())
        assertTrue(p.restore(1))
        assertEquals(listOf("Second"), p.start()?.answer)
        assertFalse(p.submitting)
    }

    @Test fun compactRowsOnlyChangeWhenExplicitlyPicked() {
        val step = steps[1]
        val rows = Prompt("Choose Color", listOf(Choice("[ ] First", "1", false), Choice("Second", "2", false)),
            multi = true, claudeAsk = true)
        assertEquals(mapOf(1 to false), step.visibleTicks(rows))
        assertEquals(mapOf(2 to true), step.changes(emptyList(), listOf("Second")))
        assertEquals(mapOf(1 to false), step.changes(listOf("First"), emptyList()))
        assertTrue(step.changes(listOf("First"), listOf("First")).isEmpty())
    }

    @Test fun recordedCompactAskPreservesHiddenValuesAndProvesTheNextTab() {
        fun capture(file: String) = checkNotNull(javaClass.getResource("/captures/hd2219/compact-answer/$file")).readText()
        val logged = checkNotNull(LoggedAsk.parse(capture("c3.json")))
        val ask = StructuredQuestions.fromClaudeAsk("call", logged, open = true)
        fun live(part: String) = checkNotNull(ClaudeCompactAsk.card(capture("$part.visible.ansi"), logged))
        val first = live("f1-0")
        val step = ask.steps.first()
        assertEquals(ask.steps.map { it.header }, first.shownParts().tabs.dropLast(1).map { it.title })
        assertEquals(mapOf(1 to false), step.visibleTicks(first))
        val wanted = step.options.take(3).map { it.label }
        assertEquals(mapOf(1 to true, 2 to true, 3 to true), step.changes(emptyList(), wanted))
        assertEquals(true, step.visibleTicks(live("f1-at2-toggled"))?.get(2))
        val next = live("f2-0")
        assertNull(step.liveChoices(next))
        assertNotNull(ask.steps[1].liveChoices(next))
    }

    @Test fun onlyOneExtraSelectionMarkIsAllowedOnSingleChoices() {
        val options = listOf(StructuredOption("First ✔"), StructuredOption("Second"))
        val step = steps.first().copy(options = options)
        fun read(a: String, b: String) = step.liveChoices(Prompt(step.question,
            listOf(Choice(a, "1", false), Choice(b, "2", false))))
        assertNotNull(read("First ✔", "Second"))
        assertNotNull(read("First ✔ ✔", "Second"))
        assertNotNull(read("First ✔", "Second ✔"))
        assertNull(read("First", "Second"))
        assertNull(read("First ✔ ✔", "Second ✔"))
        assertNull(read("First ✔", "Changed ✔"))
    }
}
