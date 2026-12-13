package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.17: a Claude Code pane can show a helper's (subagent's) view instead of the main session, and
 * a chat message then queues to the helper rather than the session. [claudeSubagentView] reads the
 * helper's name from the screen so the send can be held with a plain reason.
 */
class ClaudeSubagentView2217Test {
    private fun res(name: String) =
        checkNotNull(javaClass.getResource("/screens/claude/subagent-view-2.1.341/$name")) { name }.readText()

    @Test fun theSubagentViewNamesTheHelper() {
        assertEquals("general-purpose", claudeSubagentView(res("subagent-view.txt")))
    }

    @Test fun theMainViewIsNull() {
        assertNull(claudeSubagentView(res("main-view.txt")))
    }

    @Test fun aFilledHelperRowWithAMainRowIsAHelperView() {
        val swapped = res("main-view.txt")
            .replace("  ● main", "  ◯ main")
            .replace("  ◯ general-purpose  Reading sample files", "  ● general-purpose  Reading sample files")
        assertEquals("general-purpose", claudeSubagentView(swapped))
    }

    @Test fun thePlaceholderRowAloneNamesTheHelper() {
        val rule = "──── Sample Title ────"
        assertEquals("code-reviewer", claudeSubagentView("$rule\n❯ Message @code-reviewer…\n$rule"))
        assertEquals("code-reviewer", claudeSubagentView("$rule\n> Message @code-reviewer...\n$rule"))
        assertEquals("code-reviewer", claudeSubagentView("$rule\n! Message @code-reviewer…\n$rule"))
    }

    @Test fun anEmptyComposerUnderATitledRuleIsTheMainSession() {
        val rule = "──── Sample Title ────"
        assertNull(claudeSubagentView("$rule\n❯ \n$rule"))
    }

    @Test fun anOldPlaceholderInScrollbackAboveMainComposerIsIgnored() {
        val screen = listOf(
            "❯ Message @old-helper…",
            "────────────────────────",
            "❯ ",
            "────────────────────────",
        ).joinToString("\n")
        assertNull("scrollback placeholder above main composer must not trigger helper view", claudeSubagentView(screen))
    }

    @Test fun aStyledMainSessionReadIsNotNull() {
        val styled = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.329/composer-titled-list-empty.ansi")) {
            "composer-titled-list-empty.ansi"
        }.readText()
        assertNull(claudeSubagentView(styled))
    }

    @Test fun aStyledSubagentPlaceholderIsStillDetected() {
        val rule = "\u001B[2m────────────────────────\u001B[0m"
        val screen = "$rule\n\u001B[1m❯\u001B[0m \u001B[2mMessage @code-reviewer…\u001B[0m\n$rule"
        assertEquals("code-reviewer", claudeSubagentView(screen))
    }
}
