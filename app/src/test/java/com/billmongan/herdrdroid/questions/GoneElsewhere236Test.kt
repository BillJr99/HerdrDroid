package com.billmongan.herdrdroid.questions

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isStaleBlockedStatus
import com.billmongan.herdrdroid.herdr.markScreenNeedsYou
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.6 (hd236-gone-elsewhere): a question answered elsewhere leaves Chat and Waiting on you at once. */
@RunWith(AndroidJUnit4::class)
class GoneElsewhere236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private var now = 1_000_000L
    private val confirm = GoneConfirm { now }

    @Test fun `a first gone sighting keeps, a second confirms`() {
        assertFalse(confirm.confirm("s|p1"))
        assertTrue(confirm.confirm("s|p1"))
    }

    @Test fun `a confirmed key starts over`() {
        assertFalse(confirm.confirm("s|p1"))
        assertTrue(confirm.confirm("s|p1"))
        assertFalse(confirm.confirm("s|p1"))
    }

    @Test fun `a question in between resets the wait`() {
        assertFalse(confirm.confirm("s|p1"))
        confirm.reset("s|p1")
        assertFalse(confirm.confirm("s|p1"))
        assertTrue(confirm.confirm("s|p1"))
    }

    @Test fun `an old sighting alone never confirms`() {
        assertFalse(confirm.confirm("s|p1"))
        now += GoneConfirm.CONFIRM_WINDOW_MS + 1
        assertFalse(confirm.confirm("s|p1"))
    }

    @Test fun `different panes confirm apart`() {
        assertFalse(confirm.confirm("s|p1"))
        assertFalse(confirm.confirm("s|p2"))
        assertTrue(confirm.confirm("s|p1"))
        assertTrue(confirm.confirm("s|p2"))
    }

    @Test fun `a decided row with no fresh row drops its card`() {
        val decided = AskDecided("approved", "shell")
        assertTrue(shouldDropResolvedCard(fresh = emptyList(), rowId = "q1", decided = decided))
        assertTrue(shouldDropResolvedCard(fresh = listOf(item("q2")), rowId = "q1", decided = decided))
        assertFalse(shouldDropResolvedCard(fresh = listOf(item("q1")), rowId = "q1", decided = decided))
        assertFalse(shouldDropResolvedCard(fresh = emptyList(), rowId = "q1", decided = null))
    }

    @Test fun `a tap on a decided row names where it went`() {
        assertTrue(alreadyTextForTap(AskDecided("approved", "phone")).contains("somewhere else"))
        assertTrue(alreadyTextForTap(AskDecided("approved", "shell")).contains("in a terminal"))
        assertTrue(alreadyTextForTap(AskDecided("denied", "telegram")).contains("Telegram"))
        assertTrue(alreadyTextForTap(null).contains("no longer waiting"))
    }

    private fun item(id: String) = AskItem(
        id = id, digest = "a1b2c3d4e5f60718293a4b5c6d7e8f9", created = 1_000L, expires = 0L,
        pane = "omp", tab = "tab", agent = "omp", host = "h", cwd = "/work",
        command = "npm test", cut = false, summary = "run tests", reason = "",
        undo = Undo.YES, masked = false,
    )

    private fun screen(path: String) = java.io.File("src/test/resources/$path").readText()
    private fun omp(status: Status = Status.NEEDS_YOU) = Pane("p1", "tab", "w1", "omp", status, "", "/work",
        tabLabel = "omp", terminalId = "t1", scrollOffset = 0)
    private fun shown(screen: String, status: Status = Status.NEEDS_YOU) =
        markScreenNeedsYou(listOf(omp(status)), mapOf("p1" to screen)).single()

    private val working = listOf("Running the tests now.", "",
        " \u283C 35s > \u25D1 sample-model > \uD83D\uDCC1 ~/work/demo \u25B6\u2500\u25003%\u2500\u2500128K\u2500", "\u2570\u2500").joinToString("\n")

    @Test fun `omp at work after the answer is shown working and its real status stays`() {
        val p = shown(screen("captures/omp-19.3-other/10-after-enter.txt"))
        assertEquals(Status.WORKING, p.goneOn)
        assertEquals("sends keep herdr's status", Status.NEEDS_YOU, p.status)
        assertFalse("typing into the pane is judged as before", isStaleBlockedStatus("omp", p.status, working))
        assertEquals(Status.WORKING, shown(working).goneOn)
        assertEquals(Status.IDLE, shown(working.replace("\u283C 35s", "\u03C0")).goneOn)
        assertNull("only a blocked pane is judged", shown(working, Status.WORKING).goneOn)
    }

    @Test fun `every omp screen that asks keeps waiting`() {
        val asking = java.io.File("src/test/resources/golden/omp").listFiles()!!.filter { it.name.endsWith(".screen.txt") }
            .map { it.path.removePrefix("src/test/resources/") }
            .filter { p -> Regex("allow-bash|ask|prompt-0129|plan-review|login").containsMatchIn(p) } +
            listOf("07-q2", "08-space-on-other", "09-typed").map { "captures/omp-19.3-other/$it.txt" }
        assertTrue("screens: ${asking.size}", asking.size >= 10)
        for (path in asking) assertNull(path, shown(screen(path)).goneOn)
    }

    @Test fun `a screen that proves nothing keeps waiting`() {
        for (s in listOf("", "  \n ", "Which one do you want?\n  a\n  b",
            working.replace("\u283C 35s", "\u2753 35s"),
            // A half-drawn approval box, and one of which only the keys are on the screen.
            "\u256D\u2500 Allow tool: bash \u2500\u2500\u256E\n\u2502 Command: touch marker.txt \u2502\n" + working,
            "\u2502 \u2191/\u2193 choose \u00B7 \u23CE select \u2502\n" + working,
            // The spinner of an older frame, with something unknown under it.
            working + "\nSomething new\nHow should this go on?\n  first\n  second")) assertNull(s, shown(s).goneOn)
    }

    @Test fun `only the card of the request that ended goes`() {
        fun card(command: String) = Prompt("Allow?", emptyList(), approvalIdentity = "Command: $command")
        val row = AskRow("s", "server", item("q1").copy(command = "npm test --all"), 0L)
        assertTrue(row.shownAs(ShownCard("s", omp(), card("npm test --all"))))
        assertFalse(row.shownAs(ShownCard("s", omp(), card("git push origin main"))))

        val all = ShownCard("s", omp(), Prompt("Allow?", emptyList(), parts = QuestionParts(emptyList(), listOf(QBlock(QKind.COMMAND, "npm test --all")))))
        assertTrue(endsCard(row, emptyList(), all))
        // A shortened command is also the beginning of the one that still waits.
        val start = row.copy(item = row.item.copy(command = "npm test", cut = true))
        assertTrue(start.shownAs(all))
        assertFalse(endsCard(start, emptyList(), all))
        // The same command was asked again and is open.
        assertFalse(endsCard(row, listOf(row.copy(item = row.item.copy(id = "q2"))), all))
    }
}
