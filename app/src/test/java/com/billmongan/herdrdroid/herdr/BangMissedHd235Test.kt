package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * hd235: a card the log proves is there must appear.
 *
 * Two facts were needed, and neither moves what counts as the newest turn:
 *  - herdr can still call the pane `working` while a Claude background shell runs, so a `finished=false` read hid the
 *    newest turn's requests even though the assistant's own entry ends it ([TextItem.ends]). The ended agent text is its
 *    own proof, used beside the newest-user-turn boundary.
 *  - a turn started by itself (`<task-notification>`) is not the user's line, so it does not begin a turn.
 */
class BangMissedHd235Test {
    /** The shape from the user's log: text, then a fenced block with no language holding the bare "! command". */
    private val reply = "Run this now:\n\n```\n! bash ~/Documents/workspace/outputs/oracle-arm-check/stage-ssh.sh\n```\n\nThen I will watch it."
    private val command = "bash ~/Documents/workspace/outputs/oracle-arm-check/stage-ssh.sh"

    private fun tool(name: String = "bash") = ToolItem("t", "t", name, name, "execute",
        JSONObject().put("command", "echo fixture").toString(1), null, null, null,
        com.billmongan.herdrdroid.transcript.ToolState.RUNNING)

    /**
     * The boundary never moves (hd235 point 1): with a newer user turn present, an ended earlier reply does not open a
     * card, because that request is in a turn before the newest one. Only the newest turn's request is read.
     */
    @Test fun anEndedEarlierReplyDoesNotOpenItsOlderTurnWhenANewerTurnCame() {
        val items = listOf(
            UserItem("u1", "first thing"),
            TextItem("a1", reply, ends = true),
            UserItem("u2", "second thing"),
            TextItem("a2", "Try this:\n\n```\n! make test\n```"),
        )
        assertEquals(listOf("make test"), BangCommands.requests(items, finished = false).map { it.command })
    }

    /** The reported case is the newest turn: no newer user line exists, so its ended reply is the proof that it is over. */
    @Test fun theNewestTurnsEndedReplyOpensItsCardEvenWhileHerdrSaysWorking() {
        val items = listOf(UserItem("u", "go on"), TextItem("a", reply, ends = true))
        assertEquals(listOf(command), BangCommands.requests(items, finished = false).map { it.command })
    }

    /** The reported case: the reply ended, herdr still says working, so a finished=false read must still open the card. */
    @Test fun anEndedTurnIsItsOwnProofWhenHerdrStillSaysWorking() {
        val items = listOf(UserItem("u", "go on"), TextItem("a", reply, ends = true))
        assertEquals(listOf(command), BangCommands.requests(items, finished = false).map { it.command })
    }

    /** Without an ended reply, finished=false hides the newest turn exactly as before. */
    @Test fun aTurnStillRunningHidesItsNewestRequest() {
        val items = listOf(UserItem("u", "go on"), TextItem("a", reply, ends = false))
        assertEquals(emptyList<String>(), BangCommands.requests(items, finished = false).map { it.command })
    }

    /** The rule that stays: text before a tool call in the same turn is no request. */
    @Test fun textBeforeAToolCallInTheSameTurnIsNoRequest() {
        val items = listOf(TextItem("r", "! echo already ran"), ToolItem("t", "t", "bash", "bash", "execute",
            JSONObject().put("command", "echo already ran").toString(1), null, null, null,
            com.billmongan.herdrdroid.transcript.ToolState.OK))
        assertEquals(emptyList<String>(), BangCommands.requests(items).map { it.command })
    }

    /** A task's end note alone is automatic, whether or not it carries the tag. */
    @Test fun aTaskNotificationIsReadAsAutomatic() {
        assertTrue(BangCommands.cameByItself("<task-notification> done </task-notification>"))
        assertTrue(BangCommands.cameByItself("[SYSTEM NOTIFICATION] a background task finished"))
    }
}
