package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.3.2 ("Terminal view keeps no earlier rows. It should."): what the app saw of a full-screen agent stays, joined once. Invented rows. */
class EarlierRows232Test {
    private val rule = "─".repeat(30)
    private val s = PaneScreens()
    private var n = 0
    private fun show(rows: List<String>, from: Int = 0, keep: Int = 0) {
        val rest = if (keep > 0) rows.drop(keep) else rows
        s.take("srv", PaneNews.Screen("p", "t", "a", "working", "d${n++}", from, keep, rest, rows.size, null, false), n.toLong())
    }
    private fun rows() = s.get("srv", "p")!!.rows
    private fun box(tokens: Int) = listOf(rule, "❯ ", rule, "  $tokens tokens")
    private fun lines(range: IntRange) = range.map { "line ${'a' + it % 26}$it" }

    @Test fun atAGapTheInputBoxIsNotRepeated() {
        show(lines(1..10) + box(120))
        show(lines(50..59) + box(340))
        assertEquals(lines(1..10) + PANE_ROWS_GAP + lines(50..59) + box(340), rows())
    }

    @Test fun rowsThatScrolledUnderAMovingClockAreJoinedOnce() {
        fun frame(first: Int, clock: Int) = lines(first..first + 9).toMutableList().also { it[4] = "running ${clock}s" } + box(100 + clock)
        show(frame(1, 1))
        show(frame(4, 2))
        assertEquals(lines(1..3) + frame(4, 2), rows())
    }

    /** One row in common at the end of the screen is no proof of a redraw: the old screen stays. */
    @Test fun aScreenTiedByOneRowIsNotDropped() {
        show(lines(1..10))
        val next = listOf("line k10") + lines(40..48)
        show(next, from = 9, keep = 1)
        assertEquals("the row that still shows is not repeated", lines(1..9) + PANE_ROWS_GAP + next, rows())
    }

    @Test fun aListThatOpensAndClosesAgainAndAgainIsKeptOnce() {
        val list = listOf("Tasks", "one: done", "two: running", "three: waits")
        repeat(20) {
            show(lines(1..10) + box(it))
            show(list + lines(20..25) + box(it))
        }
        val nonBlank = rows().filter { it != PANE_ROWS_GAP && it != rule }
        assertEquals(nonBlank.distinct(), nonBlank)
    }

    @Test fun aSmallRedrawStillPilesNothingUp() {
        show(listOf("title", "", "menu") + box(1))
        show(listOf("other", "", "menu") + box(1))
        show(listOf("third", "", "menu") + box(1))
        assertEquals(0, rows().count { it == "title" })
    }
}
