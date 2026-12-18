package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/** 2.2.20: the rows kept for every pane. */
class PaneScreens2220Test {
    private val s = PaneScreens()
    private fun whole(rows: List<String>, d: String = "d1", session: String = "a") =
        PaneNews.Screen("p", "t", session, "working", d, 0, 0, rows, rows.size, null, false)
    private fun next(from: Int, keep: Int, rest: List<String>, d: String = "d2", session: String = "a") =
        PaneNews.Screen("p", "t", session, "working", d, from, keep, rest, 2, null, false)
    private val screen = (1..10).map { "row $it" }

    @Test fun rowsThatScrollOffStayAbove() {
        s.take("srv", whole(screen), 1)
        s.take("srv", next(4, 6, listOf("row 11", "row 12", "row 13", "row 14")), 2)
        val p = s.get("srv", "p")!!
        assertEquals((1..14).map { "row $it" }, p.rows)
        assertEquals((5..14).map { "row $it" }, p.wire)
        assertEquals(listOf("row 13", "row 14"), p.viewport)
    }

    @Test fun aRedrawInPlaceNeverPilesUp() {
        s.take("srv", whole(screen), 1)
        repeat(50) { s.take("srv", next(0, 9, listOf("Working ${it}s")), 2) }
        assertEquals(screen.dropLast(1) + "Working 49s", s.get("srv", "p")!!.rows)
    }

    @Test fun aMatchOnBlankRowsIsNotScrolling() {
        s.take("srv", whole(listOf("title", "", "", "", "menu")), 1)
        s.take("srv", next(1, 3, listOf("other")), 2)
        assertEquals(listOf("", "", "", "other"), s.get("srv", "p")!!.rows)
    }

    @Test fun rowsOfAnotherSessionAreNeverBuiltOn() {
        s.take("srv", whole(screen), 1)
        assertNull(s.take("srv", next(0, 5, listOf("x"), session = "b"), 2))
        assertNull(s.get("srv", "p"))
    }

    @Test fun aMessageThatPointsPastTheHeldRowsDropsThePane() {
        s.take("srv", whole(screen), 1)
        assertNull(s.take("srv", next(8, 9, emptyList()), 2))
        assertTrue(s.known("srv").isEmpty())
    }

    @Test fun unchangedRowsAreKeptAcrossAReconnect() {
        s.take("srv", whole(screen), 1)
        assertEquals(mapOf("p" to "d1"), s.known("srv"))
        assertEquals(screen, s.take("srv", PaneNews.Screen("p", "t", "a", "idle", "d1", 0, 0, emptyList(), null, null, true), 9)!!.rows)
    }

    @Test fun aGapIsMarkedAndAClosedMenuLeavesNothingBehind() {
        s.take("srv", whole(screen), 1)
        val menu = listOf("Pick a model", "1. one", "2. two")
        s.take("srv", whole(menu, "d3"), 2)
        assertEquals(screen + PANE_ROWS_GAP + menu, s.get("srv", "p")!!.rows)
        s.take("srv", whole(screen, "d4"), 3)
        assertEquals(screen, s.get("srv", "p")!!.rows)
    }

    @Test fun rowsAboveNeedAProvenPlace() {
        assertEquals(listOf("row 1", "row 2"), rowsAbove(screen, screen.drop(2).joinToString("\n")))
        assertEquals(emptyList<String>(), rowsAbove(screen, "something else\n$ "))
    }

    @Test fun serversAreApartAndTheOldestPaneGoesFirst() {
        val small = PaneScreens(maxChars = 150)
        for (p in listOf("a", "b", "c")) small.take("srv", whole(listOf("x".repeat(60))).copy(pane = p), 1)
        assertNull(small.get("srv", "a"))
        assertNotNull(small.get("srv", "c"))
        small.take("other", whole(listOf("y")), 1)
        small.dropServer("srv")
        assertNull(small.get("srv", "c"))
        assertNotNull(small.get("other", "p"))
    }

    @Test fun theStreamsLinesAreRead() {
        val n = PaneNews.parse("""{"p":"w:p1","t":"t1","a":"","s":"blocked","d":"x","f":2,"k":3,"r":["a"],"v":["b"]}""") as PaneNews.Screen
        assertEquals(listOf<Any?>(2, 3, listOf("a"), listOf("b"), false), listOf(n.from, n.keep, n.rest, n.view, n.same))
        assertEquals(PaneNews.Gone(listOf("q")), PaneNews.parse("""{"gone":["q"]}"""))
        assertEquals(PaneNews.Ready(4), PaneNews.parse("""{"ready":4}"""))
        assertEquals(PaneNews.Alive, PaneNews.parse("{}"))
        assertNull(PaneNews.parse("Welcome to the server"))
    }
}
