package com.billmongan.herdrdroid.questions

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.isStaleBlockedStatus
import com.billmongan.herdrdroid.herdr.markScreenNeedsYou
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.6 (hd236-gone-elsewhere): a question answered elsewhere leaves Chat and Waiting on you at once. */
@RunWith(AndroidJUnit4::class)
class GoneElsewhere236Test {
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

    // One foreground list round (WaitingOnYou.OPEN_MS) and one background round
    // (WaitingOnYou.QUIET_MS): literals, so the test stays green without opening
    // the production constants.
    private val onePollMs = 5_000L
    private val backgroundPollMs = 60_000L

    @Test fun `answered elsewhere leaves within one poll`() {
        // The queue read that first shows the row gone drops its card in the same
        // round: zero extra rounds after the server stops listing it.
        val decided = AskDecided("approved", "shell")
        assertTrue(shouldDropResolvedCard(fresh = emptyList(), rowId = "q1", decided = decided))
        // The screen path keeps the open card on the first no-question read, then
        // drops it on the next consecutive one: removal costs one quick second read.
        assertFalse(confirm.confirm("s|p1"))
        now += onePollMs
        assertTrue(confirm.confirm("s|p1"))
    }

    @Test fun `the confirm window covers a background poll gap`() {
        // Two consecutive background rounds still confirm, so the card goes on
        // the next background read.
        assertFalse(confirm.confirm("s|p1"))
        now += backgroundPollMs
        assertTrue(confirm.confirm("s|p1"))
    }

    @Test fun `a tap on a decided row names where it went`() {
        assertTrue(alreadyTextForTap(AskDecided("approved", "phone")).contains("somewhere else"))
        assertTrue(alreadyTextForTap(AskDecided("approved", "shell")).contains("in a terminal"))
        assertTrue(alreadyTextForTap(AskDecided("denied", "telegram")).contains("Telegram"))
        assertTrue(alreadyTextForTap(null).contains("no longer waiting"))
    }

    private fun item(id: String) = AskItem(
        id = id, digest = "a1b2c3d4e5f60718293a4b5c6d7e8f9", created = 1_000L, expires = 0L,
        pane = "omp", tab = "p1", agent = "omp", host = "h", cwd = "/work",
        command = "npm test", cut = false, summary = "run tests", reason = "",
        undo = Undo.YES, masked = false,
    )

    // An omp tool at work, no approval box: stale while herdr says blocked.
    private val working = listOf(
        "running: npm test",
        "├─ Output ─┤",
        "│ PASS src/a.test │",
        "╰─ test ⏱ 1.2s ╯",
    ).joinToString("\n")

    // The approval box whole, as OmpApproval reads it.
    private val approval = listOf(
        "╭─ Allow tool: bash ─────────────╮",
        "│ Command: touch marker.txt      │",
        "│ ❯ Approve                      │",
        "│   Deny                         │",
        "├────────────────────────────────┤",
        "│ ↑/↓ choose · ⏎ select · … · type to deny and steer │",
        "╰────────────────────────────────╯",
    ).joinToString("\n")

    // The same box half-drawn: top without its bottom edge.
    private val half = listOf(
        "╭─ Allow tool: bash ─────────────╮",
        "│ Command: touch marker.txt      │",
        "│ ❯ Approve                      │",
    ).joinToString("\n")

    @Test fun `omp running tool with herdr blocked is stale`() {
        assertTrue(isStaleBlockedStatus("omp", Status.NEEDS_YOU, working))
    }

    @Test fun `omp approval box is not stale`() {
        assertFalse(isStaleBlockedStatus("omp", Status.NEEDS_YOU, approval))
    }

    @Test fun `omp half-drawn box is not stale`() {
        assertFalse(isStaleBlockedStatus("omp", Status.NEEDS_YOU, half))
    }

    @Test fun `omp stale needs a question-free settled screen`() {
        assertFalse(isStaleBlockedStatus("omp", Status.NEEDS_YOU, ""))
        assertFalse(isStaleBlockedStatus("omp", Status.NEEDS_YOU, "   \n  "))
        assertFalse(isStaleBlockedStatus("omp", Status.WORKING, working))
        assertFalse(isStaleBlockedStatus("omp", Status.IDLE, working))
        assertFalse(isStaleBlockedStatus("omp", null, working))
    }

    private fun ompPane() = Pane(
        "p1", "tab", "w1", "omp", Status.NEEDS_YOU, "", "/work",
        tabLabel = "omp", terminalId = "t1", scrollOffset = 0,
    )

    @Test fun `omp settled screen demotes the stale block`() {
        val out = markScreenNeedsYou(listOf(ompPane()), mapOf("p1" to working))
        assertTrue(out.single().staleBlocked)
    }

    @Test fun `omp approval box keeps the block`() {
        val out = markScreenNeedsYou(listOf(ompPane()), mapOf("p1" to approval))
        assertFalse(out.single().staleBlocked)
    }
}
