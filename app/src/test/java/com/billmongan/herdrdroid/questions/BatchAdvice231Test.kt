package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatchAdvice231Test {
    private val first = Choice("Run locally", "1", true)
    private val second = Choice("Run remotely", "2", true)
    private val menu = Prompt("Which runner?", listOf(first, second), selected = "1", claudeAsk = true)
    private fun advice(vararg labels: String) = QuestionAdvice(labels.toList(), "The local runner is idle.")

    @Test fun coordinatorMarkerUsesTheExistingChoiceAndPermissionGuards() {
        val marked = first.copy(label = "Run locally (Recommended)")
        val question = menu.copy(choices = listOf(marked, second))
        val advice = checkNotNull(ownRecommendation(question))
        assertEquals(marked, batchChoice(question, advice))
        assertNull(ownRecommendation(question.copy(selected = "2")))
        assertNull(ownRecommendation(question.copy(claudeAsk = false, approvalIdentity = "permission")))
        assertNull(batchChoice(question.copy(clipped = true), advice))
    }

    @Test fun onlyAnExactSingleChoiceQualifies() {
        val local = advice(first.label)
        assertEquals(first, batchChoice(menu, local))
        assertNull(batchChoice(menu, null))
        assertNull(batchChoice(menu, advice("Run")))
        assertNull(batchChoice(menu, advice(first.label, second.label)))
        assertNull(batchChoice(menu.copy(choices = listOf(first, second.copy(label = first.label))), local))
        // 2.3.4: the coordinator names the option, so the highlight adds nothing. An agent's own marker still needs it.
        for (at in listOf(menu.copy(selected = null), menu.copy(selectedAssumed = true), menu.copy(selected = "2"))) {
            assertEquals(first, batchChoice(at, local))
            assertNull(batchChoice(at.copy(choices = listOf(first.copy(label = "Run locally (Recommended)"), second)), null))
        }
    }

    @Test fun conflictingAdviceNeverFallsBackToTheAgentsMarker() {
        val marked = first.copy(label = "Run locally (Recommended)")
        val prompt = menu.copy(choices = listOf(marked, second))
        assertEquals(marked, batchChoice(prompt, null))
        assertEquals("the coordinator's own word, not the marker", second, batchChoice(prompt, advice(second.label)))
    }

    private val once = Choice("Allow once", "1", true)
    private val permission = Prompt("Permission required", listOf(once, Choice("Reject", "2", true)), selected = "1",
        openCodePermission = true, approvalIdentity = "rm -rf build ../data")

    @Test fun adviceNeverApprovesAPermissionInTheBatch() {
        assertNull(batchChoice(permission, advice("Allow once")))
        assertNull(batchChoice(permission.copy(question = "Run this?"), advice("Allow once")))
        assertEquals("Reject", batchChoice(permission.copy(selected = "2"), advice("Reject"))?.label)
    }

    @Test fun aRiskyYesIsLeftOutWhoeverRecommendsIt() {
        val yes = first.copy(label = "Yes (Recommended)")
        val risky = menu.copy(question = "Delete the old data?", choices = listOf(yes, second))
        assertNull(batchChoice(risky, null))
        assertNull(batchChoice(risky, advice(yes.label)))
        assertEquals(yes, batchChoice(risky.copy(question = "Keep the old data?"), null))
    }

    @Test fun adviceCannotBypassTheSingleTapChecks() {
        for (prompt in listOf(menu.copy(multi = true), menu.copy(clipped = true), menu.copy(terminalReview = true),
            menu.copy(unreadQuestion = true), menu.copy(claudeAsk = false))) {
            assertNull(batchChoice(prompt, advice(first.label)))
        }
        for (label in listOf("Type something.", "Yes, allow all edits during this session", "Buy more credits")) {
            assertNull(label, batchChoice(menu.copy(choices = listOf(first.copy(label = label), second)), advice(label)))
        }
    }

    @Test fun eachOneLeftOutSaysWhy() {
        fun why(p: Prompt, a: QuestionAdvice?): OwnWhy? {
            var said: OwnWhy? = null
            batchChoice(p, a) { said = it }
            return said
        }
        assertNull(why(menu, advice(first.label)))
        assertEquals(OwnWhy.NONE, why(menu, null))
        assertEquals(OwnWhy.VIEW, why(menu.copy(clipped = true), advice(first.label)))
        assertEquals(OwnWhy.TICKS, why(menu, advice(first.label, second.label)))
        assertNull("the highlight says nothing about the coordinator's option", why(menu.copy(selected = "2"), advice(first.label)))
        assertEquals(OwnWhy.PERMISSION, why(permission, advice("Allow once")))
        val yes = first.copy(label = "Yes (Recommended)")
        assertEquals(OwnWhy.RISKY, why(menu.copy(question = "Delete the old data?", choices = listOf(yes, second)), null))
    }
}
