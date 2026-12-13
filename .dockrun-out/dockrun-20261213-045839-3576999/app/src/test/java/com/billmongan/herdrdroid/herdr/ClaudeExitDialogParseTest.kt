package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeExitDialogParseTest {
    private val rule = "▔".repeat(100)
    private val dialog = """
        |$rule
        |  Background work is running
        |  The following will stop when you exit:
        |
        |  shell · Run the sample test service
        |  shell · Watch the sample build against …
        |
        |  ❯ 1. Exit and stop tasks
        |    2. Move to background and exit
        |    3. Stay
        |
        |  Enter to confirm · Esc to cancel
    """.trimMargin()

    private val transcript = """
        |● The sample build is finished and every check passed.
        |
        |✻ Cogitated for 1m 27s · done 7:01 AM · 3 shells still running
    """.trimMargin()

    @Test fun theLiveLayoutWithTranscriptAndACogitatedRowAboveTheRuleIsAFullCard() {
        val p = claudeExitDialog("$transcript\n$dialog")!!
        assertFalse(p.terminalReview)
        assertEquals(listOf("Stay", "Exit and stop tasks", "Move to background and exit"), p.choices.map { it.label })
        assertEquals("1", p.selected)
    }

    @Test fun indentedProseWithNoTrailingLinesIsNotADialog() {
        assertNull(claudeExitDialog("● Status:\n  Background work is running"))
    }

    @Test fun indentedProseWithOneOrTwoTrailingLinesIsNotADialog() {
        assertNull(claudeExitDialog("● Status:\n  Background work is running\n  All tests pass."))
        assertNull(claudeExitDialog("● Status:\n  Background work is running\n  All tests pass.\n  Nothing else."))
    }

    @Test fun aStaleExitDialogAboveAnotherEnterToConfirmDialogDoesNotHijackIt() {
        val other = "$rule\n  Quick safety check:\n\n  ❯ 1. Yes, I trust this folder\n    2. No, exit\n\n  Enter to confirm · Esc to cancel"
        assertNull(claudeExitDialog("$dialog\n$other"))
        val model = "$rule\n  Switch model?\n\n  Enter to confirm · Esc to cancel"
        assertNull(claudeExitDialog("$dialog\n$model"))
    }

    @Test fun aTitleWithoutTheRuleAboveItIsNotADialog() {
        assertNull(claudeExitDialog(dialog.replace(rule, "")))
    }

    @Test fun aClippedFrameStillReviewsOnTheTerminalAndOwnsNoKeys() {
        val clipped = "$rule\n  Background work is running\n  The following will stop when you exit:\n\n  shell · Run the sample test service"
        val p = claudeExitDialog(clipped)
        assertNotNull(p)
        assertTrue(p!!.terminalReview)
        assertTrue(p.choices.isEmpty())
    }

    @Test fun aScrolledOffTitleWithTheRealOptionsStillReviewsOnTheTerminal() {
        val bottom = dialog.lines().takeLast(5).joinToString("\n")
        val p = claudeExitDialog(bottom)
        assertNotNull(p)
        assertTrue(p!!.terminalReview)
        assertNull(claudeExitDialog("  ❯ 1. Yes\n    2. No\n  Enter to confirm · Esc to cancel"))
    }

    @Test fun aRuleAndTitleAloneIsNotADialog() {
        assertNull(claudeExitDialog("$rule\n  Background work is running"))
    }

    @Test fun duplicateOptionTailsAreNotADialog() {
        assertNull(claudeExitDialog("    1. Exit and stop tasks\n    1. Exit and stop tasks"))
        assertNull(claudeExitDialog("  ❯ 1. Exit and stop tasks\n    1. Exit and stop tasks"))
        assertNull(claudeExitDialog("    2. Move to background and exit\n    1. Exit and stop tasks"))
    }

    @Test fun unmarkedOptionTailsWithoutFocusOrFooterAreNotADialog() {
        assertNull(claudeExitDialog("    1. Exit and stop tasks\n    2. Move to background and exit\n    3. Stay"))
    }

    @Test fun proseQuotingTwoOptionsIsNotADialog() {
        assertNull(claudeExitDialog("The menu offers:\n    1. Exit and stop tasks\n    3. Stay"))
        assertNull(claudeExitDialog("The menu offers:\n    1. Exit and stop tasks\n    2. Move to background and exit"))
    }

    @Test fun aFooterOrFocusMarkedOrderedTailStillReviews() {
        assertNotNull(claudeExitDialog("    2. Move to background and exit\n    3. Stay\n\n  Enter to confirm · Esc to cancel"))
        assertNotNull(claudeExitDialog("    1. Exit and stop tasks\n  ❯ 2. Move to background and exit\n    3. Stay"))
    }
}
