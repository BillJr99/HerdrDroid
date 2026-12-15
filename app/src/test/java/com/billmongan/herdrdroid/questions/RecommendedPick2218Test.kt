package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hd2218 L5: a "(Recommended)" marker is model-authored text, so it earns the Recommended one-tap
 * button only from a trusted source. A model-authored question prompt never earns it, highlighted
 * or not; an app-owned card keeps the marker.
 */
class RecommendedPick2218Test {
    private fun prompt(selected: String?, vararg labels: String) =
        Prompt("Continue?", labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) }, selected = selected, appOwned = true)

    /** An app-owned card: the marker on the highlighted row earns the button. */
    @Test fun markerOnTheHighlightedRowPicksIt() {
        assertEquals("Yes, proceed (Recommended)",
            recommendedChoice(prompt("1", "Yes, proceed (Recommended)", "No, cancel"))?.label)
    }

    /** An app-owned card: the marker on a row the highlight is not on earns nothing. */
    @Test fun markerOnANonHighlightedRowPicksNothing() {
        assertNull(recommendedChoice(prompt("2", "Yes, proceed (Recommended)", "No, cancel")))
    }

    /** A model-authored Claude Ask with no highlight earns nothing. */
    @Test fun noHighlightOnAModelAuthoredPromptPicksNothing() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            claudeAsk = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** The High case: Claude's Ask defaults the highlight to row 1, so a marker there must still earn nothing. */
    @Test fun highlightedClaudeAskPromptPicksNothing() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            selected = "1", claudeAsk = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** A self-framed OpenCode question is still model-authored, so the marker earns nothing. */
    @Test fun selfFramedOpenCodePromptPicksNothing() {
        val p = Prompt(
            "Which database should the demo use?",
            listOf(Choice("SQLite (Recommended)", "1", false), Choice("Postgres", "2", false)),
            numberKeys = true, openCodeQuestionFrame = "frame",
        )
        assertNull(recommendedChoice(p))
    }

    /** A self-framed Hermes clarify is still model-authored, so the marker earns nothing. */
    @Test fun selfFramedHermesClarifyPromptPicksNothing() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            numberKeys = true, hermesClarify = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** An OpenCode permission dialog is model-authored, so the marker earns nothing. */
    @Test fun openCodePermissionPromptPicksNothing() {
        val p = Prompt(
            "Allow this command?",
            listOf(Choice("Allow once (Recommended)", "1", false), Choice("Reject", "2", false)),
            horizontal = true, approvalIdentity = "cmd", openCodePermission = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** A guarded approval prompt is model-authored, so the marker earns nothing. */
    @Test fun guardedApprovalPromptPicksNothing() {
        val p = Prompt(
            "Approve?",
            listOf(Choice("Approve (Recommended)", "1", false), Choice("Deny", "2", false)),
            agyApproval = true,
        )
        assertNull(recommendedChoice(p))
    }
}
