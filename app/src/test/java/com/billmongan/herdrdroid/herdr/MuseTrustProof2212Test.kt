package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.12 gate fix: museTrust only for Muse's whole native workspace-trust frame. */
class MuseTrustProof2212Test {
    private val real = requireNotNull(javaClass.getResource("/screens/muse/captured-2.2.12-ci/trust-134.txt")).readText()
    private val ordinary = "Do you trust this output?\n\n⟩ 1  Trust and continue\n  2  Quit\n"
    private val noFooter = real.lines().dropLast(2).joinToString("\n")
    private val otherHeading = real.replace("Do you trust this workspace?", "Can you trust this output?")

    @Test fun realCaptureIsMuseTrust() {
        val p = detectPrompt(real, true, "muse")
        assertNotNull(p)
        assertTrue(p!!.museTrust)
        assertTrue(selfFramed(p))
    }

    @Test fun sameOptionsOnOtherPanesAreNotMuseTrust() {
        for (agent in listOf("claude", "kiro", "vibe", "codex", null)) {
            for (t in listOf(ordinary, real)) {
                val p = detectPrompt(t, true, agent)
                assertFalse("$agent", p?.museTrust == true)
                assertFalse("$agent", p != null && selfFramed(p))
            }
        }
    }

    @Test fun museWithoutHeadingOrFooterIsNotMuseTrust() {
        for (t in listOf(ordinary, noFooter, otherHeading)) {
            val p = detectPrompt(t, true, "muse")
            assertFalse(p?.museTrust == true)
            assertFalse(p != null && selfFramed(p))
        }
    }

    @Test fun realCaptureCardUsesTheVerifiedNativeRows() {
        val p = detectPrompt(real, true, "muse")!!
        assertEquals(listOf("Trust and continue", "Quit"), p.choices.map { it.label })
        assertEquals("1", p.selected)
    }

    @Test fun focusOnSecondOptionSelectsSecondRow() {
        val moved = real.replace("⟩ 1  Trust and continue", "  1  Trust and continue").replace("  2  Quit", "⟩ 2  Quit")
        val p = detectPrompt(moved, true, "muse")!!
        assertTrue(p.museTrust)
        assertEquals("2", p.selected)
    }

    @Test fun secondMenuBetweenOptionsAndFooterIsNotMuseTrust() {
        val forged = real.replace("  2  Quit\n", "  2  Quit\n\n⟩ Inspect\n  Continue\n")
        assertTrue(forged != real)
        val p = detectPrompt(forged, true, "muse")
        assertFalse(p?.museTrust == true)
        assertFalse(p != null && selfFramed(p))
        assertNull(detectMuseTrustDialog(forged))
    }

    @Test fun secondFocusMarkerIsNotMuseTrust() {
        val two = real.replace("  2  Quit", "⟩ 2  Quit")
        assertNull(detectMuseTrustDialog(two))
        val p = detectPrompt(two, true, "muse")
        assertFalse(p?.museTrust == true)
        assertFalse(p != null && selfFramed(p))
    }

    @Test fun extraChoiceRowIsNotMuseTrust() {
        val extra = real.replace("⟩ 1  Trust and continue", "  0  Maybe\n⟩ 1  Trust and continue")
        assertNull(detectMuseTrustDialog(extra))
    }
}
