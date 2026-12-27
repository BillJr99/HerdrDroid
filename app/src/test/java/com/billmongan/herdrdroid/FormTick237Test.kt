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
        val pick = AnswerAct.Pick(p.choices[1])
        assertNull(followTick(p, p.copy(parts = muse("q1").shownParts()), pick))
        assertNotNull(followTick(live, live, AnswerAct.Pick(live.choices[4])))
    }
}
