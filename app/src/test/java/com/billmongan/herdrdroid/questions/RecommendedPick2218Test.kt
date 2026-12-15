package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hd2218 L5: a "(Recommended)" marker is model-authored text, so it earns the Recommended one-tap
 * button only when the row the agent's own UI highlights is that choice.
 */
class RecommendedPick2218Test {
    private fun prompt(selected: String?, vararg labels: String) =
        Prompt("Continue?", labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) }, selected = selected)

    /** The bad case: the model writes "(Recommended)" on a row the agent's UI does not highlight. */
    @Test fun markerOnANonHighlightedRowPicksNothing() {
        assertNull(recommendedChoice(prompt("2", "Yes, proceed (Recommended)", "No, cancel")))
    }

    /** The trusted case: the marker is on the row the agent's UI highlights. */
    @Test fun markerOnTheHighlightedRowPicksIt() {
        assertEquals("Yes, proceed (Recommended)",
            recommendedChoice(prompt("1", "Yes, proceed (Recommended)", "No, cancel"))?.label)
    }

    /** A prompt with no highlight (the app's own cards, or a frame read without its colour) keeps the marker. */
    @Test fun noHighlightKeepsTheMarker() {
        assertEquals("Yes, proceed (Recommended)",
            recommendedChoice(prompt(null, "Yes, proceed (Recommended)", "No, cancel"))?.label)
    }
}
