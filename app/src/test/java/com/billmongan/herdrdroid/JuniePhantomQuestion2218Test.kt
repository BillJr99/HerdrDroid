package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectJunieQuestion
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.extraScreenNeedsYouReason
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.18 (Bill, 2026-12-15: "Junie had a phantom question card please fix in 2.2.18"). Junie's
 * ask_user picker keeps its footer ("enter / space to select", "esc to cancel") in scrollback after
 * the answer, so the detector matched an old, answered question and left a card on a pane that was
 * working again.
 *
 * A question card is shown only while the picker is live on the last non-blank screen lines: the
 * footer and "esc to cancel" must be the last rows of the screen, with nothing but blank rows after
 * them (the same rule [com.billmongan.herdrdroid.herdr.detectJuniePermission] already had).
 *
 * Fixtures under screens/junie/phantom-2218/: live-question.txt is the captured picker, the other
 * three are real Junie screens (answered-working, working-tail) or that picker with Junie's working
 * tail under it (answered-in-scrollback).
 */
class JuniePhantomQuestion2218Test {
    private fun fixture(name: String) =
        checkNotNull(javaClass.getResource("/screens/junie/phantom-2218/$name")).readText()

    private val live = fixture("live-question.txt")
    private val answeredInScrollback = fixture("answered-in-scrollback.txt")
    private val answeredWorking = fixture("answered-working.txt")
    private val workingTail = fixture("working-tail.txt")

    @Test fun aLivePickerAtTheBottomIsACard() {
        val p = detectJunieQuestion(live)
        assertNotNull("the picker is the last thing on the screen", p)
        assertEquals("Which color do you prefer?", p!!.question)
        assertEquals(listOf("Red (recommended)", "Green", "Blue", "Or type your own answer…"), p.choices.map { it.label })
        assertEquals("1", p.selected)
        // The full gate sees it too, and herdr's blocked status is not what makes it a card.
        assertNotNull(detectPrompt(forPhone(live), blocked = false, agent = "junie"))
    }

    @Test fun aPickerFollowedByWorkingLinesIsNoCard() {
        assertNull("the answer is given and Junie resumed under the picker", detectJunieQuestion(answeredInScrollback))
        assertNull(detectPrompt(forPhone(answeredInScrollback), blocked = false, agent = "junie"))
    }

    @Test fun theRealAnsweredWorkingScreenIsNoCard() {
        assertNull(detectJunieQuestion(answeredWorking))
        assertNull(detectPrompt(forPhone(answeredWorking), blocked = false, agent = "junie"))
    }

    @Test fun aWorkingTailWithNoPickerIsNoCard() {
        assertNull(detectJunieQuestion(workingTail))
        assertNull(detectPrompt(forPhone(workingTail), blocked = false, agent = "junie"))
    }

    @Test fun blankRowsUnderThePickerAreStillTheScreenEdge() {
        val padded = live + "\n\n\n   \n"
        assertNotNull("a trailing blank row is the screen's edge, not newer output", detectJunieQuestion(padded))
    }

    @Test fun theStatusOverrideDoesNotSayAQuestionIsOpenAfterThePickerScrolledUp() {
        assertNull(extraScreenNeedsYouReason(answeredInScrollback, "junie"))
        assertEquals("a question is open", extraScreenNeedsYouReason(live, "junie"))
    }

    @Test fun surveyTheFallbackCard() {
        for (name in listOf("answered-in-scrollback.txt", "answered-working.txt", "working-tail.txt", "live-question.txt")) {
            val t = fixture(name)
            val p = detectPrompt(forPhone(t), blocked = false, agent = "junie")
            println("SURVEY $name -> " + (p?.let { "\"${it.question}\" choices=" + it.choices.map { c -> c.label + it.keys } + " review=" + it.terminalReview } ?: "null"))
            val pb = detectPrompt(forPhone(t), blocked = true, agent = "junie")
            println("SURVEY-BLOCKED $name -> " + (pb?.let { "\"" + it.question + "\" choices=" + it.choices.map { c -> c.label + it.keys } } ?: "null"))
        }
    }

    @Test fun theWorkingTailStillReportsWorking() {
        // The phantom card was not only noise: it promoted a working pane to needs-you.
        val rows = stripAnsi(answeredInScrollback).lines()
        assertEquals("Running", rows.first { it.contains("Running") }.trim().substringAfter("⠙ ").substringBefore(" cd"))
    }
}