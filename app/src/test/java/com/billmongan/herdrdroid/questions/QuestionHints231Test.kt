package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QuestionHints231Test {
    private val worker = Pane("worker", "t1", "w", "agent", Status.NEEDS_YOU, "", "/work", tabLabel = "builder")
    private val first = AdviceQuestion("a".repeat(32), "b".repeat(64), worker, "Which?", listOf("Red", "Blue"), "Pick a colour.")
    private val other = first.copy(id = "c".repeat(32), question = "What next?", options = emptyList(), digest = "d".repeat(64))
    private fun reply(q: AdviceQuestion, value: Any, reason: String = "It matches.") =
        "coordinator/${q.id} " + JSONObject().put("v", 1).put("id", q.id).put("digest", q.digest)
            .put("answer", value).put("reason", reason).put("by", "lead")

    @Test fun aPreviousPhoneIdRequiresTheSameQuestionAndDigest() {
        val old = JSONObject(reply(first, "Blue").substringAfter(' '))
            .put("pane", worker.id).put("question", first.question)
        val reopened = first.copy(id = other.id)
        fun read(q: AdviceQuestion) = readQuestionHints("coordinator/${first.id} $old", listOf(q), "lead")[q]
        assertEquals("Blue", read(reopened)?.answer)
        assertNull(read(reopened.copy(digest = other.digest)))
        assertNull(read(reopened.copy(question = other.question)))
        assertNull(read(reopened.copy(pane = worker.copy(id = "replacement"))))
    }

    @Test fun coordinatorCannotRecommendAnAnswerToItsOwnDialog() {
        val own = first.copy(pane = worker.copy(tabLabel = "lead"))
        val lead = CoordinatorFile(name = "lead", paneId = own.pane.id)
        assertTrue(readQuestionHints(reply(own, "Red"), listOf(own), "lead", coordinator = lead).isEmpty())
        assertEquals("Blue", readQuestionHints(reply(own, "Blue").replace("lead", "second"),
            listOf(own), "second", coordinator = lead)[own]?.answer)
    }

    @Test fun publicOnlyPreviousCoordinatorCannotSupplyOldAdvice() {
        val lead = CoordinatorFile(name = "new", previous = "lead", publicOnly = listOf("lead"), sinceMs = 2000)
        assertNull(lead.authorAt(1000))
        assertEquals("new", lead.authorAt(2000))
    }

    @Test fun ownProseGoesOnceAndOwnDialogNeverGoesToItsAuthor() {
        val prose = com.billmongan.herdrdroid.ui.TextQuestion("Which colour?", "Which colour?", emptyList())
        val q = adviceForProse("s", worker, prose).single()
        val batch = checkNotNull(questionNotice(worker, listOf(q, q, first), emptySet()))
        assertEquals(1, batch.keys.size)
        assertTrue("This is your own request" in batch.notice)
        assertFalse(first.id in batch.notice)
        assertNull(questionNotice(worker, listOf(q), batch.keys))
    }

    @Test fun nextAdvisorWrapsSkipsUnavailablePanesAndMustSignTheReply() {
        val other = worker.copy(id = "p2", tabId = "t2", tabLabel = "second", status = Status.IDLE)
        val held = other.copy(id = "p3", tabId = "t3", tabLabel = "held")
        val file = CoordinatorFile(order = listOf("second", "builder", "missing", "held"))
        val panes = listOf(worker, other, held)
        assertEquals(other, nextAdvisor(worker, file, panes) { it != held })
        assertNull(nextAdvisor(worker, file.copy(previous = "second"), panes) { it != held })
        assertEquals(other, nextAdvisor(worker, file.copy(previous = "held"), panes) { true })
        assertNull(nextAdvisor(worker, file.copy(publicOnly = listOf("second")), panes) { it != held })
        assertEquals(other, nextAdvisor(worker, file.copy(publicOnly = listOf("held")), panes) { true })
        assertNull(nextAdvisor(worker, file, panes) { false })
        assertNull(nextAdvisor(worker, file, panes + other) { it != held })
        val line = reply(first, "Blue")
        assertTrue(readQuestionHints(line, listOf(first), "second").isEmpty())
        assertEquals("Blue", readQuestionHints(line.replace("lead", "second"), listOf(first), "second")[first]?.answer)
    }

    @Test fun waitTwentySecondsAndForgetAnsweredQuestions() {
        val clock = AdviceClock()
        val pair = listOf(first, other)
        assertTrue(clock.ready(pair, 500).isEmpty())
        assertTrue(clock.ready(pair, 20_499).isEmpty())
        assertEquals(listOf(other), clock.ready(listOf(other), 20_500))
        assertEquals(listOf(other), clock.ready(pair, 20_501))
        assertTrue(clock.ready(listOf(first.copy(digest = other.digest)), 40_502).isEmpty())
    }

    @Test fun oneNoticeForTheGroupAndOnlyNewDigests() {
        val pair = listOf(first, other)
        val lead = worker.copy(id = "lead", tabId = "t2", status = Status.IDLE, tabLabel = "lead")
        val batch = checkNotNull(questionNotice(lead, pair, emptySet()))
        assertEquals(2, batch.keys.size)
        for (text in listOf(first.question, "Blue", other.question, "builder", first.digest, first.context, first.id))
            assertTrue(text, text in batch.notice)
        assertNull(questionNotice(lead, pair, batch.keys))
        assertNull(questionNotice(worker, pair, emptySet()))
        assertNotNull(questionNotice(lead, listOf(first.copy(digest = other.digest)), batch.keys))
    }

    @Test fun acceptOnlyMatchingCoordinatorFilesWithPlainAnswers() {
        fun read(q: AdviceQuestion, line: String) = readQuestionHints(line, listOf(q), "lead")[q]
        assertEquals("Blue", read(first, reply(first, "Blue"))?.answer)
        assertEquals("Try again", read(other, reply(other, "Try again"))?.answer)
        assertEquals(first.options, read(first, reply(first, JSONArray(first.options)))?.answers)
        assertNull(read(first, reply(first, "Blue").removePrefix("coordinator/")))
        assertNull(read(first, reply(first, "Blue").replace("lead", "other")))
        assertNull(read(first, reply(first, "Blue").replace(first.digest, other.digest)))
        assertNull(read(first, reply(first, "Red", "hidden\u202econtrol")))
        assertNull(read(first, reply(first, "Blue\nRed")))
        assertNull(read(first, reply(first, JSONArray(listOf("Blue", "Blue")))))
        assertNull(read(first, reply(first, JSONArray(listOf("Blue", "Green")))))
        assertNull(read(other, reply(other, "x".repeat(501))))
    }
}
