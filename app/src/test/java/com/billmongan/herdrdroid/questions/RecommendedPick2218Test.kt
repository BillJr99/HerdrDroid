package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * hd2218 L5: a "(Recommended)" marker is model-authored text, so the notification's Recommended
 * one-tap button is earned only by an app-owned card. A parsed agent prompt never earns it,
 * whatever its flags or highlight.
 */
class RecommendedPick2218Test {
    private fun prompt(selected: String?, vararg labels: String) =
        Prompt("Continue?", labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false) }, selected = selected)

    /** The shared picker: the marker on the highlighted row, else null. */
    @Test fun markerOnTheHighlightedRowPicksIt() {
        assertEquals("Yes, proceed (Recommended)",
            recommendedChoice(prompt("1", "Yes, proceed (Recommended)", "No, cancel"))?.label)
    }

    @Test fun markerOnANonHighlightedRowPicksNothing() {
        assertNull(recommendedChoice(prompt("2", "Yes, proceed (Recommended)", "No, cancel")))
    }

    /**
     * Finding 2: a typed-option parser's proven frame says the dialog is real, not that its option
     * labels are trusted. A numberKeys prompt with no highlight is model-authored text, so the
     * marker earns nothing from the shared picker either.
     */
    @Test fun numberKeysPromptWithNoHighlightEarnsNothingFromTheSharedPicker() {
        val p = Prompt(
            "Which database should the demo use?",
            listOf(Choice("SQLite (Recommended)", "1", false), Choice("Postgres", "2", false)),
            numberKeys = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** The notification allowlist: an app-owned card earns the button. */
    @Test fun notificationAcceptsAnAppOwnedCard() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            selected = "1", appOwned = true,
        )
        assertEquals("Yes, proceed (Recommended)", notificationRecommendedChoice(p)?.label)
    }

    /** The shared picker: a model-authored question with no highlight earns nothing. */
    @Test fun unhighlightedModelAuthoredPromptPicksNothingFromTheSharedPicker() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            claudeAsk = true,
        )
        assertNull(recommendedChoice(p))
    }

    /** A model-authored Claude Ask with no highlight earns nothing. */
    @Test fun notificationRejectsAModelAuthoredPrompt() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            claudeAsk = true,
        )
        assertNull(notificationRecommendedChoice(p))
    }

    /** The High case: Claude's Ask defaults the highlight to row 1, so a marker there must still earn nothing. */
    @Test fun notificationRejectsAHighlightedClaudeAsk() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            selected = "1", claudeAsk = true,
        )
        assertNull(notificationRecommendedChoice(p))
    }

    /** A self-framed OpenCode question is still model-authored, so the marker earns nothing. */
    @Test fun notificationRejectsASelfFramedOpenCodePrompt() {
        val p = Prompt(
            "Which database should the demo use?",
            listOf(Choice("SQLite (Recommended)", "1", false), Choice("Postgres", "2", false)),
            numberKeys = true, openCodeQuestionFrame = "frame",
        )
        assertNull(notificationRecommendedChoice(p))
    }

    /** A self-framed Hermes clarify is still model-authored, so the marker earns nothing. */
    @Test fun notificationRejectsASelfFramedHermesClarifyPrompt() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            numberKeys = true, hermesClarify = true,
        )
        assertNull(notificationRecommendedChoice(p))
    }

    /**
     * Finding 3: the two consumers disagree on purpose. The shared picker (take-all, timed default)
     * trusts the agent's own highlight; the notification's Recommended button never trusts a parsed
     * prompt, whatever its highlight.
     */
    @Test fun sharedPickerTrustsTheHighlightTheNotificationNeverDoes() {
        val p = Prompt(
            "Continue?",
            listOf(Choice("Yes, proceed (Recommended)", "1", false), Choice("No", "2", false)),
            selected = "1", claudeAsk = true,
        )
        assertEquals("Yes, proceed (Recommended)", recommendedChoice(p)?.label)
        assertNull(notificationRecommendedChoice(p))
    }

    /** The missed prompts from the cheap review: an OpenCode permission and a guarded approval. */
    @Test fun notificationRejectsAnOpenCodePermissionPrompt() {
        val p = Prompt(
            "Allow this command?",
            listOf(Choice("Allow once (Recommended)", "1", false), Choice("Reject", "2", false)),
            horizontal = true, approvalIdentity = "cmd", openCodePermission = true,
        )
        assertNull(notificationRecommendedChoice(p))
    }

    @Test fun notificationRejectsAGuardedApprovalPrompt() {
        val p = Prompt(
            "Approve?",
            listOf(Choice("Approve (Recommended)", "1", false), Choice("Deny", "2", false)),
            agyApproval = true,
        )
        assertNull(notificationRecommendedChoice(p))
    }
}
