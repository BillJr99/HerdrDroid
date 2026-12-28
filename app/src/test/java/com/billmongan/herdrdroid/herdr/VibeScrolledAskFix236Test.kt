package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 2.3.7 (LongCat sweep, bugs-c4ffa97908): a cut Vibe box draws its options one column in from the
 * border. That indent is what tells an option row from prose, so it must survive the box unwrap.
 */
class VibeScrolledAskFix236Test {
    private fun box(indent: String) = """
        User input required
        ┌───────────────┐
        │ Pick one       │
        │$indent 1. Alpha     █│
        │$indent 2. Beta      █│
        └───────────────┘
    """.trimIndent()

    @Test fun aOneSpaceOptionRowIsStillAnOption() {
        val p = vibeScrolledAsk(box(""))
        assertNotNull("a one-space Vibe option row was dropped", p)
        assertEquals(listOf("Alpha", "Beta"), p!!.parts?.blocks?.takeLast(2)?.map { it.text })
    }

    @Test fun aTwoSpaceOptionRowStillParses() {
        val p = vibeScrolledAsk(box(" "))
        assertNotNull(p)
        assertEquals(listOf("Alpha", "Beta"), p!!.parts?.blocks?.takeLast(2)?.map { it.text })
    }
}
