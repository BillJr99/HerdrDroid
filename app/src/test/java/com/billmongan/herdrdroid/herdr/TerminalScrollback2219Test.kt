package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.19 (the user: "Make sure I can scroll up in terminal view as far as I want"): the Terminal view
 * showed only the last 200 rows it read (herdr's own recent read stops at 1,000). Older rows now load
 * a page at a time from everything herdr holds, while the app keeps at most a few pages.
 */
class TerminalScrollback2219Test {

    /** A pane whose herdr holds [total] rows, "line 1" at row 0, read as herdr's history script answers. */
    private class Screen(var total: Int, val cols: Int = 93, val viewport: Int = 28, val text: (Int) -> String = { "line ${it + 1}" }) {
        fun row(r: Int) = text(r)
        fun page(first: Int, end: Int): HistoryPage {
            val a = first.coerceIn(0, total)
            val b = end.coerceIn(a, total)
            return HistoryPage(total, viewport, cols, a, b, (a until b).map(::row),
                before = if (a > 0) row(a - 1) else null, after = if (b < total) row(b) else null)
        }
        fun bottom(count: Int) = page(total - count, total)
        /** The live tail the Terminal view already reads: herdr's last 200 rows. */
        fun tail() = (maxOf(0, total - TERMINAL_TAIL_ROWS) until total).joinToString("\n", transform = ::row)
    }

    private fun TerminalScrollback.load(s: Screen, older: Boolean = true): TerminalScrollback {
        val range = if (!loaded) null else if (older) olderRange() else newerRange()
        val page = if (range == null) s.bottom(TerminalScrollback.INITIAL_ROWS) else s.page(range.first, range.last + 1)
        return checkNotNull(withPage(page)) { "page $range did not join" }
    }

    @Test
    fun scrollsPastTheOldTwoHundredAndThousandRowLimitsToTheFirstRowHerdrHolds() {
        val s = Screen(20_000)
        var sb = TerminalScrollback().load(s)
        var loads = 1
        while (sb.olderRange() != null) { sb = sb.load(s); loads++ }
        val shown = sb.display(s.tail())
        assertEquals("line 1", shown.rows.first())
        assertFalse("rows 0..1000 were out of reach before", sb.olderAvailable)
        assertTrue("$loads loads", loads > 20_000 / TerminalScrollback.PAGE_ROWS - 2)
        // Memory stays bounded by paging, not by a cap on how far back he can go.
        assertTrue(sb.rows().size <= TerminalScrollback.PAGE_ROWS * TerminalScrollback.MAX_PAGES)
    }

    @Test
    fun eachLoadAsHeScrollsUpAddsTheRowsJustAboveWithNoGapOrRepeat() {
        val s = Screen(5_000)
        val first = TerminalScrollback().load(s)
        val shownFirst = first.display(s.tail())
        assertFalse(shownFirst.gap)
        // Joined to the live tail: the last history row is the row right above the tail.
        assertEquals("line ${5_000 - TERMINAL_TAIL_ROWS}", shownFirst.rows.last())
        val topBefore = shownFirst.rows.first()
        val more = first.load(s)
        val shownMore = more.display(s.tail())
        assertEquals(TerminalScrollback.PAGE_ROWS, shownMore.rows.size - shownFirst.rows.size)
        val topIndex = shownMore.rows.indexOf(topBefore)
        assertEquals(TerminalScrollback.PAGE_ROWS, topIndex)
        assertEquals("line ${topBefore.removePrefix("line ").toInt() - 1}", shownMore.rows[topIndex - 1])
        assertEquals(shownMore.rows.size, shownMore.rows.toSet().size)
    }

    @Test
    fun scrollingBackDownReloadsTheNewerPagesDroppedToKeepMemoryBounded() {
        val s = Screen(20_000)
        var sb = TerminalScrollback().load(s)
        while (sb.olderRange() != null) sb = sb.load(s)
        assertTrue("the newest pages were let go", sb.display(s.tail()).gap)
        var guard = 0
        while (sb.display(s.tail()).gap && guard++ < 100) sb = sb.load(s, older = false)
        val shown = sb.display(s.tail())
        assertFalse(shown.gap)
        assertEquals("line ${20_000 - TERMINAL_TAIL_ROWS}", shown.rows.last())
        assertTrue(sb.rows().size <= TerminalScrollback.PAGE_ROWS * TerminalScrollback.MAX_PAGES)
    }

    @Test
    fun newOutputAfterTheHistoryLoadShowsAGapUntilTheNewerRowsAreRead() {
        val s = Screen(3_000)
        var sb = TerminalScrollback().load(s)
        s.total += 450 // more than the live tail's 200 rows arrived since
        assertTrue(sb.display(s.tail()).gap)
        sb = sb.load(s, older = false)
        val shown = sb.display(s.tail())
        assertFalse(shown.gap)
        assertEquals("line ${3_450 - TERMINAL_TAIL_ROWS}", shown.rows.last())
    }

    @Test
    fun rowsShiftedByHerdrTrimmingItsOldestRowsAreRefusedNotJoinedWrong() {
        val s = Screen(4_000)
        val sb = TerminalScrollback().load(s)
        val range = checkNotNull(sb.olderRange())
        // herdr hit its byte cap and dropped 300 rows at the top: every row index moved by 300.
        val shifted = Screen(4_000, text = { "line ${it + 301}" }).page(range.first, range.last + 1)
        assertNull(sb.withPage(shifted))
    }

    @Test
    fun anAlternateScreenAgentHasNoScrollbackAndSaysSo() {
        val s = Screen(28)
        val sb = TerminalScrollback().load(s)
        assertTrue(sb.noScrollback)
        assertFalse(sb.olderAvailable)
        assertNull(sb.olderRange())
        assertTrue(sb.display(s.tail()).rows.isEmpty())
    }

    @Test
    fun aWrappedLineIsSplitIntoTheRowsTheTailShows() {
        val long = "A".repeat(200)
        val sb = TerminalScrollback().withPage(HistoryPage(10, 5, 93, 0, 10,
            listOf("one", long, "two", "three", "four", "five"), before = null, after = null))!!
        val rows = sb.rows()
        assertEquals(listOf("one", "A".repeat(93), "A".repeat(93), "A".repeat(14), "two", "three", "four", "five"), rows)
        val shown = sb.display("A".repeat(14) + "\ntwo\nthree\nfour\nfive")
        assertEquals(listOf("one", "A".repeat(93), "A".repeat(93)), shown.rows)
    }

    private fun held(vararg rows: String) = checkNotNull(TerminalScrollback().withPage(
        HistoryPage(rows.size, 5, 93, 0, rows.size, rows.toList(), before = null, after = null)))

    @Test
    fun rowsThatRepeatInNewerOutputNeverHideTheRowsAfterThem() {
        val all = listOf("start", "A", "B", "C", "important", "end")
        val sb = held(*all.toTypedArray())
        for (tail in listOf("A\nB\nC\nnew", "x\ny\nimportant\nz\nend", "other\nrows\nend")) {
            val shown = sb.display(tail)
            assertEquals("nothing read is hidden: $tail", all, shown.rows)
            assertTrue("and the view says rows may be missing: $tail", shown.gap)
        }
    }

    @Test
    fun aBlockRepeatedInTheHistoryJoinsTheTailWhereEveryLaterRowAgrees() {
        val sb = held("start", "A", "B", "C", "one", "A", "B", "C", "two")
        val shown = sb.display("A\nB\nC\ntwo\nthree")
        assertEquals(listOf("start", "A", "B", "C", "one"), shown.rows)
        assertFalse(shown.gap)
    }

    @Test
    fun theSameRowPrintedManyTimesIsNotShownTwice() {
        val s = Screen(900, text = { "same" })
        val shown = TerminalScrollback().load(s).display(s.tail())
        assertEquals(TerminalScrollback.INITIAL_ROWS - TERMINAL_TAIL_ROWS, shown.rows.size)
        assertFalse(shown.gap)
    }

    @Test
    fun aPromptTypedAfterTheHistoryReadAndBlankRowsBelowItStillJoin() {
        val shown = held("one", "two", "three", "$ ", "", "").display("two\nthree\n$ ls\nfile")
        assertEquals(listOf("one"), shown.rows)
        assertFalse(shown.gap)
    }

    @Test
    fun aTailInsideTheHeldRowsNeverHidesTheRowsAfterIt() {
        // The same output ran twice; the history ends part way into the second run and the tail shows that run's end.
        val run = (1..6).map { "line $it" }
        val rows = listOf("$ run") + run + listOf("$ run again", "line 1", "line 2")
        val shown = held(*rows.toTypedArray()).display(run.drop(2).joinToString("\n"))
        assertEquals(rows, shown.rows)
        assertTrue(shown.gap)
    }

    @Test
    fun aTailReadJustBeforeTheHistoryRepeatsItsRowsUntilItsNextRead() {
        val rows = listOf("one", "two", "three", "four", "five")
        val before = held(*rows.toTypedArray()).display("two\nthree\nfour")
        assertEquals(rows, before.rows)
        assertTrue(before.gap)
        val after = held(*rows.toTypedArray()).display("three\nfour\nfive")
        assertEquals(listOf("one", "two"), after.rows)
        assertFalse(after.gap)
    }

    @Test
    fun aCutFirstRowAndATypedLastRowInOneOverlapNeedEveryRowBetweenToAgree() {
        val held = held("one", "a long row", "three", "$ ")
        assertEquals(listOf("one"), held.display("long row\nthree\n$ ls").rows)
        val other = held.display("long row\nanother\n$ ls")
        assertEquals(listOf("one", "a long row", "three", "$ "), other.rows)
        assertTrue(other.gap)
    }

    @Test
    fun aTailWhoseFirstRowIsTheEndOfACutLineStillJoins() {
        val shown = held("one", "a long row", "three", "four").display("long row\nthree\nfour\nfive")
        assertEquals(listOf("one"), shown.rows)
        assertFalse(shown.gap)
    }

    @Test
    fun parsesTheHistoryScriptAnswer() {
        val json = JSONObject().put("total", 11542).put("viewport", 28).put("cols", 93).put("first", 100).put("end", 103)
            .put("text", "a\nb\nc").put("before", "z").put("after", JSONObject.NULL).toString()
        val p = assertNotNull(parseHistoryPage(json)).let { parseHistoryPage(json)!! }
        assertEquals(HistoryPage(11542, 28, 93, 100, 103, listOf("a", "b", "c"), "z", null), p)
        assertNull(parseHistoryPage("not json"))
        assertEquals(emptyList<String>(), parseHistoryPage(JSONObject(json).put("first", 103).put("text", "").toString())!!.lines)
    }

    private class Fake(core: Boolean = false, val answer: (String) -> ExecResult) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 1, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", if (core) Backend.CORE else Backend.TUI, if (core) "/fixture/hc" else null, this)
        override var connection: Any? = Any()
        val commands = mutableListOf<String>()
        override suspend fun bulk(command: String) = immediate(command, 0, null)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            return answer(command)
        }
    }

    @Test
    fun herdrReadsARowRangeThroughTheSelectionReadAndNothingOnHerdrCore() = runBlocking {
        val out = JSONObject().put("total", 900).put("viewport", 28).put("cols", 93).put("first", 100).put("end", 102)
            .put("text", "x\ny").put("before", "w").put("after", "z").toString()
        val fake = Fake { ExecResult(0, out, "") }
        val page = fake.client.readHistoryRows("w1:p1", 100 until 102, fake.connection!!)
        assertEquals(listOf("x", "y"), page?.lines)
        val cmd = fake.commands.single()
        assertTrue(cmd, "pane.selection.read" in cmd && "'w1:p1' range 100 102" in cmd)
        fake.client.readHistoryRows("w1:p1", null, fake.connection!!)
        assertTrue(fake.commands.last(), "'w1:p1' bottom ${TerminalScrollback.INITIAL_ROWS} 0" in fake.commands.last())
        // An older herdr without the method: no page, and no error for the view.
        val old = Fake { ExecResult(3, "", "") }
        assertNull(old.client.readHistoryRows("w1:p1", null, old.connection!!))
        val core = Fake(core = true) { error("herdr-core has no history read") }
        assertNull(core.client.readHistoryRows("w1:p1", null, core.connection!!))
    }
}
