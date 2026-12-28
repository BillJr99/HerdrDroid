package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.32: Oh My Pi's status hint drawn twice on its prompt row showed as a typed draft. */
class Omp2232ShakeHintTest {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/omp/synthetic-2.2.32-shake-hint/$name")) { name }.readText()

    private val hint = "🫨 Shake ❄ <64k"
    private val twice = res("twice-busy.ansi")
    private fun box(text: String, screen: String = twice) = screen.replace("$hint $hint", text).also { assertTrue(text, text in it) }
    /** The same row in the accent colour omp draws its own hint in. */
    private val accent = twice.replace("38;2;229;229;231m$hint", "38;2;0;180;255m$hint")

    @Test fun theRepeatedHintIsNoDraft() {
        for (screen in listOf(twice, accent, stripAnsi(twice), box("$hint $hint $hint"), box(hint))) {
            assertNull(screen, paneDraftOf(screen, "omp"))
            assertTrue(screen, paneBoxEmpty(screen, "omp", display = true))
        }
    }

    @Test fun writesTreatTheRepeatedHintAsTheyTreatOne() {
        for (text in listOf(hint, "$hint $hint")) {
            assertTrue(text, paneBoxEmpty(box(text, accent), "omp"))
            assertTrue(text, paneBoxEmpty(stripAnsi(box(text)), "omp"))
            // In the typing colour it may really be typed, so a send still does not go on top of it.
            assertTrue(text, !paneBoxEmpty(box(text), "omp"))
        }
    }

    @Test fun anEmptyBoxUnderShakenRowsIsEmpty() {
        val screen = res("empty-busy.ansi")
        assertNull(paneDraftOf(screen, "omp"))
        assertTrue(paneBoxEmpty(screen, "omp"))
    }

    @Test fun typedTextStaysADraft() {
        val typed = listOf(
            "please $hint", "$hint please", "$hint and $hint", "$hint $hint please", "Shake", "$hint Shake",
            "$hint 🫨 Sha", "$hint 🫨 Shake ❄ <6", "$hint 🫨 Shake ❄ <128k", "$hint$hint",
        )
        for (text in typed) for (screen in listOf(box(text), box(text, accent), stripAnsi(box(text)))) {
            assertEquals(text, paneDraftOf(screen, "omp")?.text)
            assertTrue(text, !paneBoxEmpty(screen, "omp"))
        }
    }

    @Test fun aHintWrappedOnANarrowPaneStaysADraft() {
        val screen = box(hint) + "\n   $hint"
        assertEquals("$hint\n$hint", paneDraftOf(screen, "omp")?.text)
        assertTrue(!paneBoxEmpty(screen, "omp"))
    }
}
