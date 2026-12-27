package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FormTick237Test {
    private fun card(agent: String, path: String): Prompt {
        val raw = checkNotNull(javaClass.getResource("/$path.ansi")).readText()
        return checkNotNull(detectPrompt(raw, agent == "muse", agent))
    }
    private fun muse(name: String) = card("muse", "captures/hd2232-render/muse/two-$name")
    private fun form(name: String) = card("opencode", "screens/opencode/captured-2.3.2-dialogs/question-$name-60")

    @Test fun onlyCompleteMultiSelectStepsQueue() {
        for (p in listOf(muse("q2"), form("tab2"))) {
            assertTrue(p.queuesTicks())
            assertFalse(p.copy(topOffScreen = true).queuesTicks())
            assertFalse(p.copy(clipped = true).queuesTicks())
            assertNull(followTick(p, p.copy(question = "Another question"), AnswerAct.Pick(p.choices.first())))
        }
        for (p in listOf(muse("q1"), muse("review"), form("tab1"), form("submit"))) assertFalse(p.queuesTicks())
        val p = form("tab2")
        assertNotNull(cardChoiceBlockedReason(p, p.choices.last()))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))
        assertNull(followTick(p, form("submit"), AnswerAct.Pick(p.choices.first())))
    }

    @Test fun museReadbackMatchesTheOriginalRowsButNotAnotherStep() {
        val p = muse("q2")
        val live = muse("q2-ticked")
        assertTrue(p.queuesTicks())
        assertEquals("Submit answer", live.choices[4].label)
        assertEquals(listOf("down", "space"), menuKeys(p, p.choices[1]))
        assertNull(p.rowKeys(p.copy(parts = muse("q1").shownParts())))
        assertEquals(emptyMap<String, String>(), p.rowKeys(live))
        assertTrue(live.isTickSubmit(live.choices[4]))
        assertNull(followTick(live, live, AnswerAct.Pick(live.choices[4])))
    }

    @Test fun fiveFastTapsCancelOppositesAndKeepMuseSubmitLast() = runBlocking {
        for (p in listOf(muse("q2"), form("tab2"))) {
            val sent = mutableListOf<String>()
            val queue = TickQueue<Choice>(p.tickState(), { 0L }) { edit, expected, write ->
                assertTrue(write())
                sent += edit.key
                expected
            }
            val submit = p.choices.singleOrNull { p.isTickSubmit(it) }
            assertEquals(p.museAsk, submit != null)
            for (i in listOf(0, 1, 2, 1, 0)) {
                val row = p.choices[i]
                queue.add(TickEdit(row.keys, row, toggle = true))
                if (i == 2 && submit != null) queue.add(TickEdit(submit.keys, submit, submit = true))
            }
            assertEquals(listOf("3"), queue.wanted.ticks.filterValues { it }.keys.toList())
            assertTrue(sent.isEmpty())
            queue.drain()
            assertEquals(listOfNotNull("3", submit?.keys), sent)
        }
    }

    @Test fun lostKeyStopsBeforeTheNextRowOrSubmit() = runBlocking {
        for (p in listOf(muse("q2"), form("tab2"))) {
            val sent = mutableListOf<String>()
            val queue = TickQueue<Choice>(p.tickState(), { 0L }) { edit, _, write ->
                if (write()) sent += edit.key
                p.tickState()
            }
            for (row in p.choices.take(2)) queue.add(TickEdit(row.keys, row, toggle = true))
            p.choices.find { p.isTickSubmit(it) }?.let { queue.add(TickEdit(it.keys, it, submit = true)) }
            queue.drain()
            assertEquals(listOf("1"), sent)
            assertNotNull(queue.failure)
            assertEquals(p.tickState(), queue.wanted)
        }
    }

    @Test fun onlyTheFullyAnsweredOpenCodeReviewCanSubmit() {
        val path = "/screens/opencode/captured-2.3.2-dialogs/question-submit-60.ansi"
        val partial = checkNotNull(javaClass.getResource(path)).readText().replaceFirst("(not answered)", "Red")
        val waiting = checkNotNull(detectPrompt(partial, true, "opencode"))
        assertTrue(waiting.choices.isEmpty())
        assertTrue(hasUnansweredSubmitQuestions(waiting))
        val done = checkNotNull(detectPrompt(partial.replace("(not answered)", "Spring"), true, "opencode"))
        assertFalse(hasUnansweredSubmitQuestions(done))
        assertNull(cardChoiceBlockedReason(done, done.choices.single()))
    }

    @Test fun readBackTicksByParserKey() {
        assertEquals(mapOf("1" to true, "2" to false, "3" to false, "4" to false), muse("q2-ticked").tickState().ticks)
        val path = "/screens/opencode/captured-2.3.2-dialogs/question-tab2-60.ansi"
        val raw = checkNotNull(javaClass.getResource(path)).readText()
        val checked = checkNotNull(detectPrompt(raw.replaceFirst("[ ]", "[✓]"), false, "opencode"))
        assertEquals(true, checked.tickState().ticks["1"])
    }
}
