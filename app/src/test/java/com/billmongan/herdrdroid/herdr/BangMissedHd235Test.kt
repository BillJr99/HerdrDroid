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
 * hd235: a card the log proves is there must appear. Two ways it was missed on Claude Code:
 *
 *  - herdr keeps the pane `working` while a background shell runs, so [BangCommands.requests] with finished=false
 *    dropped the newest turn. The assistant's own entry ends the turn ([TextItem.ends]); that, not herdr's status,
 *    says the request is answered.
 *  - a turn started by itself (a task's end note, `<task-notification>`) is kept in the log as the user's line. If it
 *    is not read as automatic, it becomes the turn's key and the request after it counts as the agent's own note.
 */
class BangMissedHd235Test {
    /** The shape from the user's log: text, then a fenced block with no language holding the bare "! command". */
    private val reply = "Run this now:\n\n```\n! bash ~/Documents/workspace/outputs/oracle-arm-check/stage-ssh.sh\n```\n\nThen I will watch it."
    private const val COMMAND = "bash ~/Documents/workspace/outputs/oracle-arm-check/stage-ssh.sh"

    private fun tool(name: String = "bash") = ToolItem("t", "t", name, name, "execute",
        JSONObject().put("command", "echo fixture").toString(1), null, null, null,
        com.billmongan.herdrdroid.transcript.ToolState.RUNNING)

    /** Suspect 1: the reply ended its turn, but herdr still calls the pane working. */
    @Test fun anEndedTurnOpensTheCardEvenWhenHerdrStillSaysWorking() {
        val items = listOf(UserItem("u", "check the ssh stage"),
            TextItem("r", reply, ends = true), tool())
        // finished=false is what a pane held at WORKING sends today.
        assertEquals(listOf(COMMAND), BangCommands.requests(items, finished = false).map { it.command })
    }

    /** Suspect 2: the next turn began by itself, so no human line stands between the reply and the tool call. */
    @Test fun anAutomaticTurnStartDoesNotMakeTheReplyItsOwnNote() {
        val items = listOf(
            UserItem("u", "check the ssh stage"),
            TextItem("r", reply, ends = true),
            UserItem("n", "<task-notification> the background shell finished </task-notification>"),
            TextItem("m", "I will look at it now."),
            tool(),
        )
        val found = BangCommands.requests(items, finished = false)
        assertTrue("the command must open a card: " + found.map { it.command }, found.any { it.command == COMMAND })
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
