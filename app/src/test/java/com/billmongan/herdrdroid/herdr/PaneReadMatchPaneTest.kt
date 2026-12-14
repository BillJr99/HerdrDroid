package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.sessionName
import org.junit.Assert.assertEquals
import org.junit.Test

/** matchPane: the four name tiers (pane id, tab label, session name, agent name), each exact and case-insensitive. */
class PaneReadMatchPaneTest {

    private fun pane(id: String, label: String = "", agent: String = "claude", title: String = "Claude") =
        Pane(id, "tab-$id", "w2", agent, Status.IDLE, title, "/home/u", tabLabel = label)

    @Test fun `matches by pane id`() {
        val p = pane("w2:p1")
        assertEquals(PaneMatch.Found(p), matchPane(listOf(p), "w2:p1"))
        assertEquals(PaneMatch.None, matchPane(listOf(p), "w2:p"))       // no partial id
    }

    @Test fun `matches by tab label`() {
        val p = pane("w2:p2", label = "codex-2", agent = "codex", title = "Codex")
        assertEquals(PaneMatch.Found(p), matchPane(listOf(p), "codex-2"))
    }

    @Test fun `matches by session name`() {
        // A label that says more than the agent's own name: the session name is "Claude · work".
        val p = pane("w2:p3", label = "work")
        assertEquals("Claude · work", sessionName(p))
        assertEquals(PaneMatch.Found(p), matchPane(listOf(p), "Claude · work"))
    }

    @Test fun `matches by agent name`() {
        // The label is different, so the session name does not match; the agent name does.
        val p = pane("w2:p4", label = "work")
        assertEquals(PaneMatch.Found(p), matchPane(listOf(p), "Claude"))
    }

    @Test fun `an id hit wins over a label hit`() {
        val byId = pane("w2:p1", label = "alpha")
        val byLabel = pane("w2:p2", label = "w2:p1")
        assertEquals(PaneMatch.Found(byId), matchPane(listOf(byId, byLabel), "w2:p1"))
    }

    @Test fun `two panes with the same label are ambiguous`() {
        val a = pane("w2:p1", label = "dup")
        val b = pane("w2:p2", label = "dup")
        assertEquals(PaneMatch.Ambiguous, matchPane(listOf(a, b), "dup"))
    }

    @Test fun `an unknown name is none`() {
        assertEquals(PaneMatch.None, matchPane(listOf(pane("w2:p1"), pane("w2:p2", label = "work")), "nobody"))
    }

    @Test fun `case and surrounding spaces are ignored`() {
        val p = pane("w2:p1")
        assertEquals(PaneMatch.Found(p), matchPane(listOf(p), "  W2:P1  "))
        val named = pane("w2:p3", label = "work")
        assertEquals(PaneMatch.Found(named), matchPane(listOf(named), "  claude · work  "))
        assertEquals(PaneMatch.Found(named), matchPane(listOf(named), "CLAUDE"))
    }
}
