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

    @Test fun aNewSessionOrProgramStartsAtTheBottomAndALateIdDoesNot() {
        val a = places.of("srv", "a", pane("a", session = null))
        assertSame(a, places.of("srv", "a", null))
        assertSame(a, places.of("srv", "a", pane("a", session = "s1")))
        val b = places.of("srv", "a", pane("a", session = "s2"))
        assertNotSame(a, b)
        // hd232-place item 16: a replaced terminal id on the same session and agent keeps the place.
        assertSame("item 16: same session, the terminal changed", b,
            places.of("srv", "a", pane("a", terminal = "t2", session = "s2")))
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

    /** hd232-place item 16: a reconnect that replaces a known terminal id is still this pane, so the place is kept. */
    @Test fun aChangedTerminalKeepsThePlaceWhenPaneSessionAndAgentAreUnchanged() {
        val a = places.of("srv", "a", pane("a", terminal = "t1"))
        assertSame("same pane, session and agent: a replaced terminal id must not throw away where you scrolled",
            a, places.of("srv", "a", pane("a", terminal = "t2")))
    }

    @Test fun aChangedTerminalStillResetsWhenTheSessionOrAgentChanged() {
        val a = places.of("srv", "a", pane("a", terminal = "t1", session = "s1", agent = "codex"))
        assertNotSame("a new session is a different conversation, however the terminal changed",
            a, places.of("srv", "a", pane("a", terminal = "t2", session = "s2", agent = "codex")))
        assertNotSame("a different agent is a different place",
            a, places.of("srv", "a", pane("a", terminal = "t2", session = "s1", agent = "grok")))
    }

    @Test fun aRemovedServerIsForgotten() {
        val a = places.of("srv", "a", pane("a"))
        places.dropServer("srv")
        assertNotSame(a, places.of("srv", "a", pane("a")))
    }
}
