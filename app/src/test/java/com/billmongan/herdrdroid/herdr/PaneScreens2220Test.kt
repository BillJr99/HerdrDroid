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

    @Test fun scrolledOffRowsGoBeforeAnyPaneAndAWaitingPaneGoesLast() {
        val wide = (1..4).map { "$it".repeat(20) }
        val small = PaneScreens(maxChars = 200)
        small.take("srv", whole(wide).copy(pane = "asks", status = "blocked"), 1)
        small.take("srv", whole(wide).copy(pane = "w"), 2)
        small.take("srv", next(3, 1, (5..7).map { "$it".repeat(20) }).copy(pane = "w"), 3)
        assertEquals("only the rows on the computer's side stay", 4, small.get("srv", "w")!!.rows.size)
        assertFalse(small.lost)
        small.take("srv", whole(wide).copy(pane = "v"), 4)
        assertNotNull("the one that waits changes least and matters most", small.get("srv", "asks"))
        assertNull(small.get("srv", "w"))
        assertTrue("the computer must send it again", small.lost)
    }

    @Test fun aChangeToRowsThePhoneDroppedAsksForThemAgain() {
        assertNull(s.take("srv", next(0, 3, listOf("x")), 1))
        assertTrue(s.lost)
    }

    @Test fun anotherAgentInTheSameTerminalNeverFits() {
        val rows = s.take("srv", whole(screen).copy(agent = "codex", session = ""), 1)!!
        fun listed(agent: String?, session: String? = null) = Pane("p", "tab", "w", agent, Status.IDLE, "", "/work", terminalId = "t", sessionId = session)
        assertTrue(rows.fits(listed("codex")))
        assertFalse(rows.fits(listed("grok")))
        assertFalse("it quit", rows.fits(listed(null)))
        assertFalse(rows.fits(listed("codex", "new")))
    }

    @Test fun paneThatClosedWhileNoStreamRanGoes() {
        s.take("srv", whole(screen), 1)
        s.take("other", whole(screen), 1)
        s.keepOnly("srv", setOf("q"))
        assertNull(s.get("srv", "p"))
        assertNotNull(s.get("other", "p"))
    }

    @Test fun theSameScreenIsTheSameRowsAtTheEnd() {
        assertTrue(sameRows("old\na\nb  \n\n", "\u001b[1ma\u001b[0m\nb", 2))
        assertFalse(sameRows("a\nb", "a\nc", 2))
        assertFalse(sameRows("", "", 0))
        assertFalse("a cleared pane's last row is no proof", sameRows("question\n1. Yes\n> ", "> ", 3))
    }

    private val grok = stripAnsi(checkNotNull(javaClass.getResource("/captures/hd2215-tall/grok/tall-44x21.visible.ansi")).readText())
        .lines().map { it.trimEnd() }.dropLastWhile { it.isEmpty() }

    @Test fun aFullScreenRedrawWithAChangingTopRowStaysOneScreen() {
        var last = grok
        repeat(60) { i ->
            last = grok.toMutableList().also { r ->
                r[0] = r[0].replace("29k", "${29 + i}k")
                r[if (i % 2 == 0) 1 else 6] = "    step $i"
            }
            s.take("srv", whole(last, "d$i"), i.toLong())
        }
        assertEquals(last, s.get("srv", "p")!!.rows)
    }

    @Test fun outputUnderAChangingTopRowLosesNothingAndKeepsOneTopRow() {
        fun frame(i: Int) = listOf("${29 + i}k / 256k") + (1..10).map { "line ${'a' + (i + it) % 26}${i + it}" }
        for (i in 0..30) s.take("srv", whole(frame(i), "d$i"), i.toLong())
        assertEquals((1..30).map { "line ${'a' + it % 26}$it" } + frame(30), s.get("srv", "p")!!.rows)
    }

    @Test fun outputWithBlankRowsUnderAChangingTopRowIsJoinedToo() {
        for (every in 2..6) {
            val s = PaneScreens()
            fun line(n: Int) = if (n % every == 0) "" else "line ${'a' + n % 26}$n"
            fun frame(i: Int) = listOf("${29 + i}k / 256k") + (1..19).map { line(i + it) }
            for (i in 0..60) s.take("srv", whole(frame(i), "d$i"), i.toLong())
            assertEquals("a blank row every $every", (1..60).map(::line) + frame(60), s.get("srv", "p")!!.rows)
        }
    }

    @Test fun aLogThatPrintsTheSameLinesAgainAndAgainGrowsByWhatScrolled() {
        for (block in listOf(6, 12, 25)) {
            val s = PaneScreens()
            fun line(n: Int) = "step ${'a' + n % block}"
            fun frame(i: Int) = listOf("${29 + i}k / 256k") + (1..19).map { line(i + it) }
            for (i in 0..60) s.take("srv", whole(frame(i), "d$i"), i.toLong())
            assertEquals("the same $block lines", (1..60).map(::line) + frame(60), s.get("srv", "p")!!.rows)
        }
    }

    @Test fun rowsThatRepeatOrBlanksInOtherPlacesJoinNothing() {
        val old = listOf("a", "", "b", "c", "d", "e", "end")
        assertNull("the blank is elsewhere", resumesAt(old, listOf("a", "b", "", "c", "d", "e", "end")))
        assertNull("too few different rows", resumesAt(List(20) { if (it % 2 == 0) "ok" else "" }, List(10) { if (it % 2 == 0) "ok" else "" }))
        assertEquals(0, resumesAt(old, listOf("a", "", "b", "c", "d", "e", "more")))
    }

    @Test fun ordinaryOutputLosesNoRow() {
        for (i in 0..40) s.take("srv", if (i == 0) whole(screen) else next(1, 9, listOf("row ${10 + i}")), i.toLong())
        assertEquals((1..50).map { "row $it" }, s.get("srv", "p")!!.rows)
        // Another page with some rows in the same place is still another page.
        s.take("srv", whole((1..10).map { if (it < 4) "row ${40 + it}" else "other $it" }, "dx"), 99)
        val rows = s.get("srv", "p")!!.rows
        assertEquals("rows 41 to 43 still show, so (2.3.2) they are not repeated above", 47 + 1 + 10, rows.size)
        assertEquals((1..50).map { "row $it" }.toSet() + PANE_ROWS_GAP, rows.filter { "other" !in it }.toSet())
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
        assertEquals(PaneNews.Alive(7), PaneNews.parse("""{"n":7}"""))
        val m = PaneNews.parse("""{"n":1200,"p":"p","t":"t","a":"","g":"codex","s":"idle","d":"x","f":0,"k":0,"r":["a"],"h":1}""") as PaneNews.Screen
        assertEquals(1200L to "codex", m.ms to m.agent)
        assertNull(PaneNews.parse("Welcome to the server"))
    }
}
