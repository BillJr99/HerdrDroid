package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17: the Claude Code view list under the composer (main and its helpers). */
class ClaudeViews2217Test {
    private fun screen(name: String): String =
        checkNotNull(javaClass.classLoader?.getResource("screens/claude/view-switch-2.1.341/$name")) { name }.readText()

    @Test fun theSubagentViewSelectsTheHelper() {
        val text = screen("subagent-view.txt")
        assertEquals("general-purpose", claudeActiveView(text))
        val views = claudeViews(text)
        assertEquals("main", views.first().name)
        assertEquals(1, views.count { it.selected })
        assertTrue(views.first { it.selected }.name == "general-purpose")
    }

    @Test fun theMainViewSelectsMain() {
        assertEquals("main", claudeActiveView(screen("main-view.txt")))
    }

    @Test fun noAgentListIsEmpty() {
        val text = "● Done.\n\n  ? for shortcuts"
        assertEquals(emptyList<ClaudeView>(), claudeViews(text))
        assertNull(claudeActiveView(text))
    }

    @Test fun switchKeysMoveFromTheSelectedRowToTheTarget() {
        val views = claudeViews(screen("subagent-view.txt"))
        val keys = claudeSwitchKeys(views, 0)
        assertNotNull(keys)
        assertTrue(keys!!.last() == "enter")
        assertTrue(keys.size > 1)
        assertNull(claudeSwitchKeys(views, views.first { it.selected }.row))
        assertNull(claudeSwitchKeys(views, views.size))
    }

    @Test fun ansiStyledRowsStillMatch() {
        // Round 2 H1: live Claude screens carry SGR escapes on the agent rows;
        // the parser must strip them before matching.
        val raw = screen("subagent-view.txt")
        val styled = raw.lines().joinToString("\n") { line ->
            if (line.startsWith("  ◯") || line.startsWith("  ●")) "\u001B[0m" + line + "\u001B[0m" else line
        }
        assertEquals("general-purpose", claudeActiveView(styled))
        assertEquals(3, claudeViews(styled).size)
    }

    @Test fun transcriptRowsWithoutAComposerRuleAreNotViews() {
        // Round 2 H1: with no agent list under a composer rule, transcript lines
        // shaped like agent rows must not be read as views.
        val text = "  ● main\n  ◯ helper doing things\n\nSome transcript text.\n\n❯ \n  ? for shortcuts\n"
        assertEquals(emptyList<ClaudeView>(), claudeViews(text))
    }

    @Test fun duplicateHelperNamesKeepTheirSummariesDistinct() {
        // Round 2 M1: two helpers sharing a type name stay distinguishable by summary.
        val views = claudeViews(screen("subagent-view.txt"))
        val helpers = views.filter { it.name == "general-purpose" }
        assertEquals(2, helpers.size)
        assertTrue(helpers[0].label != helpers[1].label)
        assertTrue(helpers.map { it.label }.all { it.contains("general-purpose") })
    }

    @Test fun theMoreRowIsNotAView() {
        val views = claudeViews(screen("subagent-view.txt"))
        assertTrue(views.none { it.name.startsWith("↓") || it.name.contains("more") })
    }
}
