package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.12 (the agent lab, a throwaway Hermes v0.23.3 at 134x47): a long clarify question. Its status on
 * the composer's top rule is the question itself, cut with "..." so the rule loses its right end, and
 * each choice wraps onto rows under its label. The card showed only the question's last line, with the
 * numbers in the labels and "Other" as a choice. It now reads as Hermes's own clarify panel: the whole
 * question, each whole choice, answered by its digit, "Other" left to Terminal.
 */
class HermesLongClarify2212Test {
    private fun screen(ext: String) = checkNotNull(javaClass.getResource(
        "/screens/hermes/captured-2.2.12-idle-example/lab-long-clarify-134.visible.$ext")).readText()

    @Test fun theWholeLongQuestionAndItsWrappedChoicesReadAsHermesClarify() {
        for (ext in listOf("txt", "ansi")) {
            val s = screen(ext)
            assertTrue(ext, hermesScreenWaiting(s))
            val p = checkNotNull(detectPrompt(s, blocked = false, agent = "hermes")) { ext }
            assertTrue(ext, p.hermesClarify && p.numberKeys && !p.terminalReview)
            assertTrue(ext + ": " + p.question, p.question.startsWith("Start of the long lab question: the release notes for 2.2.12"))
            assertTrue(ext + ": " + p.question, p.question.endsWith("which layout should the lab pick?"))
            assertEquals(ext, listOf("1", "2", "3", "4"), p.choices.map { it.keys })
            assertTrue(ext, p.choices[0].label.startsWith("Single column: A long description of Single column that keeps going"))
            assertTrue(ext, p.choices[0].label.endsWith("short screen. (Recommended)"))
            assertTrue(ext, p.choices[2].label.endsWith("pushes the menu past the bottom of a short screen."))
            assertEquals(ext, "Other", p.choices.last().label)
            assertTrue(ext, isTypedAnswerChoice(p.choices.last().label))
            assertEquals(ext, "1", p.selected)
            assertEquals(ext, listOf("down", "enter"), menuKeys(p, p.choices[1]))
        }
    }

    @Test fun theCutTopRuleStillFindsTheComposer() {
        val c = checkNotNull(hermesComposer(screen("txt")))
        assertEquals("?", c.icon)
        assertTrue(c.waiting)
    }
}
