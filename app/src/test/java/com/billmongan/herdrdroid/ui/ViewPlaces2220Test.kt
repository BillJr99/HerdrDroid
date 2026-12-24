package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.*
import org.junit.Test

/** 2.2.20: a pane's chat and terminal open where they were left, and rows being read do not move. */
class ViewPlaces2220Test {
    private val places = ViewPlaces()
    private fun pane(id: String, terminal: String? = "t", session: String? = "s", agent: String? = "codex") = Pane(
        id = id, tabId = "tab", workspaceId = "w", agent = agent, tabLabel = "", status = Status.IDLE, title = "", cwd = "/work",
        sessionId = session, focused = false, scrollOffset = 0, terminalId = terminal)

    @Test fun aPaneKeepsItsPlaceWhileOthersAreOpen() {
        val a = places.of("srv", "a", pane("a"))
        a.terminalFollow.following = false
        assertNotSame(a, places.of("srv", "b", pane("b")))
        assertNotSame(a, places.of("other", "a", pane("a")))
        assertSame(a, places.of("srv", "a", pane("a")))
        assertFalse(places.of("srv", "a", pane("a")).terminalFollow.following)
    }

    @Test fun aNewSessionStartsAtTheBottomButANewTerminalIdDoesNot() {
        val a = places.of("srv", "a", pane("a", session = null))
        assertSame(a, places.of("srv", "a", null))
        assertSame(a, places.of("srv", "a", pane("a", session = "s1")))
        val b = places.of("srv", "a", pane("a", session = "s2"))
        assertNotSame(a, b)
        // 2.3.2: a reconnect that mints a terminal id keeps the place while the session and agent match.
        assertSame(b, places.of("srv", "a", pane("a", terminal = "t2", session = "s2")))
    }

    @Test fun anotherAgentInTheSameTerminalStartsAfresh() {
        val a = places.of("srv", "a", pane("a", session = null))
        assertSame("it quit", a, places.of("srv", "a", pane("a", session = null, agent = null)))
        assertNotSame(a, places.of("srv", "a", pane("a", session = null, agent = "grok")))
    }

    @Test fun textBeingReadStandsStillUntilTheBottomOrAnotherDialog() {
        val p = ViewPlace()
        assertEquals("one", p.terminalText("one", null))
        p.terminalFollow.following = false
        assertEquals("one", p.terminalText("one", null))
        assertEquals("one", p.terminalText("two", null))
        assertEquals("a dialog that comes up always shows", "three", p.terminalText("three", "dialog:1"))
        assertEquals("three", p.terminalText("four", "dialog:1"))
        assertEquals("and so does its end", "five", p.terminalText("five", null))
        p.terminalFollow.following = true
        assertEquals("six", p.terminalText("six", null))
    }

    @Test fun aRemovedServerIsForgotten() {
        val a = places.of("srv", "a", pane("a"))
        places.dropServer("srv")
        assertNotSame(a, places.of("srv", "a", pane("a")))
    }
}
