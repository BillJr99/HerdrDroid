package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hd2218 L5: a "(Recommended)" marker is model-authored text, so it earns the Recommended one-tap
 * button only from a trusted source: the row the agent's UI highlights, or a parser that proved
 * its own frame.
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

    /** The residual hole: a model-authored prompt with no highlight must not trust the marker. */
    @Test fun noHighlightOnAModelAuthoredPromptPicksNothing() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No, cancel", "2", false)),
            claudeAsk = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** A parser that proved its frame is a trusted source even without a highlight. */
    @Test fun noHighlightOnASelfFramedPromptKeepsTheMarker() {
        val p = Prompt(
            "Which database should the demo use?",
            listOf(Choice("SQLite (Recommended)", "1", false), Choice("Postgres", "2", false)),
            numberKeys = true, openCodeQuestionFrame = "frame",
        )
        assertEquals("SQLite (Recommended)", recommendedChoice(p)?.label)
    }
}
