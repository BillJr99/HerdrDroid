package com.billmongan.herdrdroid.questions

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.herdr.detectJunieQuestion
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * hd2218-lows-4 first review M1: a parser that found no highlight on screen must not invent one.
 * Junie's detectors and Codex's queued question used to report row 1 as highlighted when no marker
 * was captured, so a model that wrote "(Recommended)" into option 1 earned take-all and the timed
 * default. The pick must come only from a highlight the terminal actually showed.
 */
@RunWith(AndroidJUnit4::class)
class RecommendedPickParsed2218Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()

    private val junieQuestion get() = res("/captures/hd2217-junie/fixture-question-single.txt")

    @Test fun aCodexQueueMarkerOnlyOffersAManualPick() {
        val screen = res("/screens/codex/derived-2.2.15-queued-question/queued.txt").trimEnd()
        val removal = checkNotNull(detectPrompt(screen, true, "codex"))
        assertEquals(Risk.HIGH, riskOf(removal))
        assertNull(batchChoice(removal, null))
        assertNull(ownRecommendation(removal))
        assertNull(recommendedChoice(removal))
        assertNull(notificationRecommendedChoice(removal))
        val safe = screen.substringBefore("? The build host") + "? Which cache strategy?\n\n" +
            screen.substring(screen.indexOf("  • Rotate"))
        val p = checkNotNull(detectPrompt(safe, true, "codex"))
        assertTrue(p.codexQueued)
        assertEquals("Rotate the Ferrite cache (Recommended)", p.choices.first().label)
        assertNull(recommendedChoice(p))
        assertNull(notificationRecommendedChoice(p))
        assertEquals(p.choices.first(), batchChoice(p, null))
        assertEquals(listOf(p.choices.first().label), ownRecommendation(p)?.answers)
        for (bad in listOf(p.copy(clipped = true), p.copy(codexPickerOpen = true),
            p.copy(choices = p.choices + p.choices.first()), p.copy(terminalReview = true))) {
            assertNull(batchChoice(bad, null))
            assertNull(ownRecommendation(bad))
        }
    }

    @Test fun aJunieQuestionWithNoCapturedHighlightEarnsNoPick() {
        val noArrow = junieQuestion.replace("   → ○ Red (recommended)", "     ○ Red (recommended)")
        val p = checkNotNull(detectJunieQuestion(noArrow))
        assertTrue("2.2.20: without a visible focus the answer is given in the terminal", p.terminalReview && p.choices.isEmpty())
        assertNull(recommendedChoice(p))
    }

    @Test fun aJunieQuestionWithItsHighlightCapturedOnTheMarkedRowStillPicksIt() {
        val p = checkNotNull(detectJunieQuestion(junieQuestion))
        assertEquals("1", p.selected)
        assertEquals("Red (recommended)", recommendedChoice(p)?.label)
        assertNull(notificationRecommendedChoice(p))
    }
}
