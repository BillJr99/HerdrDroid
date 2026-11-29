package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
}
