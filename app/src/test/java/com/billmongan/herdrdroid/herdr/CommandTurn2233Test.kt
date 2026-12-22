package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.2.33: a command card needs a finished turn whose last message asks for the command; an agent's notes to itself open none. */
class CommandTurn2233Test {
    private val go = UserItem("u0", "Fix the build.")
    private fun tool(key: String = "t1") = ToolItem(key, key, "bash", "make", "bash", "make", null, null, null, ToolState.DONE)
    private fun commands(vararg items: Item, finished: Boolean = true, open: (String) -> Boolean = { false }) =
        BangCommands.requests(items.toList(), open = open, finished = finished).map { it.command }

    /** Made up, in the shape of what an agent writes just before it runs the command itself. */
    private val notes = listOf(
        "Step 1: run `make check -p parser` once. Using the build host.",
        "The image isn't there. Build it from the recipe (allowed), then run `make image --locked` on the export.",
        "Instead run the same steps once more. Other fast path: the small target (`make check -p app`)",
        "Try `BUILD_WHERE=remote`.",
        "Run `make all` next.\n\n```sh\nmake all\n```",
    )

    @Test fun aNoteBeforeAToolCallOpensNoCard() {
        for (note in notes) {
            assertEquals(note, emptyList<String>(), commands(go, TextItem("a1", note), tool()))
            assertEquals("a card shown too early goes: $note", emptyList<String>(), commands(go, TextItem("a1", note), tool(), open = { true }))
            assertEquals(note, emptyList<String>(), commands(go, TextItem("a1", note), tool(), TextItem("a2", "All green.")))
        }
    }

    @Test fun noCardWhileTheTurnStillRuns() {
        val ask = TextItem("a1", "Please run `! make install` yourself.")
        assertEquals(emptyList<String>(), commands(go, ask, finished = false))
        assertEquals(listOf("make install"), commands(go, ask))
        assertEquals("shown before, it stays", listOf("make install"), commands(go, ask, finished = false, open = { true }))
        assertEquals(emptyList<String>(), commands(go, ask, tool()))
        assertEquals("said again at the end", listOf("make install"),
            commands(go, ask, tool(), TextItem("a2", "Done. Now please run `! make install`.")))
    }

    /** The turn that asked is over once a later message came in, whatever the agent does with that one. */
    @Test fun aLaterTurnLeavesTheRequestOfAFinishedOneAlone() {
        val ask = TextItem("a1", "Please run `! make install` yourself.")
        val auto = UserItem("u1", "[FROM:helper] The other part is done.")
        assertEquals(listOf("make install"), commands(go, tool(), ask, NoteItem("n1", "note"), auto, tool("t2"), TextItem("a2", "Noted."), finished = false))
        assertEquals("a note in the new turn is none", listOf("make install"),
            commands(go, ask, auto, TextItem("a2", "Then run `make lint`."), finished = false))
    }

    /** Some agents end a turn on a plan for themselves and go on when the next message comes. */
    @Test fun aPlanForTheAgentItselfIsNoRequestEvenAtTheEnd() {
        assertEquals(emptyList<String>(), commands(go, TextItem("a1",
            "Let me find the file with `make check` on a small part.\n\nInstead, run `make format --check` on the folder: it names the file.")))
        assertEquals(emptyList<String>(), commands(go, TextItem("a1", "Let's keep it small. Next, run:\n\n```sh\nmake lint\n```")))
        for (ask in listOf("Let me know how it goes. Run `make lint`.", "Let me explain. You need to run `make lint`.", "Let me stop here: `! make lint`"))
            assertEquals(ask, listOf("make lint"), commands(go, TextItem("a1", ask)))
    }
}
