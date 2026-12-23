package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.diag.Redact
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.redactSecrets
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.NoteItem
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.33: a queue's printed list in the chat, invented text in the tool's layout. */
class PrintedQueue2233Test {
    private val one = """
        |[3]  Q-aa01  helper  4 min ago  card demo-card
        |  Deletes a local tag that is no longer
        |  used.
        |  Why it asks: The rules ask first.
        |    git tag -d v0.0.1
        |  in /work/demo
        |""".trimMargin().trimStart('\n')
    private val long = """
        |[4]  Q-aa02  other pane  3 h ago
        |  Runs a script.
        |  Why it asks: It is new.
        |    line 1
        |      line 2
        |    ... this is only a part. Before a yes, read the rest: demo-ask-queue show 4
        |  in /work/demo
        |""".trimMargin().trimStart('\n')
    private val masked = """
        |[7]  Q-aa03  helper  0 min ago
        |  Signs in.
        |  Why it asks: It names a key.
        |    login --token=[masked]
        |  A secret is masked in it: yes only in a terminal, no from anywhere.
        |""".trimMargin().trimStart('\n')
    private fun printed(vararg rows: String) = rows.joinToString("\n") + "\n${rows.size} waiting for you.\nTo answer, with the code from your authenticator:\n  demo-ask-queue answer CODE yes 3 no 4 7\nIn a chat put ! in front."
    private var n = 0
    private fun ran(command: String, out: String): List<Item> = listOf(UserItem("u${n++}", "! $command"), NoteItem("n${n++}", out.lines().first(), out))
    private val list get() = ran("demo-ask-queue", printed(one, long, masked))
    /** The chat's items as the app sees them after it sent [sent] itself, at the item "start". */
    private fun printedQueue(items: List<Item>, vararg sent: String = arrayOf("demo-ask-queue"), after: String? = "start", at: Long = 1_000, now: Long = 2_000): PrintedQueue? {
        val runs = PrintedRuns()
        sent.forEach { runs.typing("s", "p", "! $it", after, at) }
        return printedQueue(listOf(TextItem("start", "Three approvals wait.")) + items, runs["s", "p"], now)
    }
    private fun offers(q: PrintedQueue?) = q != null && q.open.isNotEmpty()

    @Test fun eachRequestIsReadWithItsNumber() {
        val q = checkNotNull(printedQueue(list))
        assertEquals(listOf(3, 4, 7), q.open.map { it.number })
        assertEquals(PrintedAsk(3, "Q-aa01", "helper", "4 min", "Deletes a local tag that is no longer used.", "The rules ask first.", "git tag -d v0.0.1", "/work/demo", false, false), q.rows[0])
        assertEquals("line 1\n  line 2", q.rows[1].command)
        assertEquals(listOf(false, true, false), q.rows.map { it.partial })
        assertEquals(listOf(false, false, true), q.rows.map { it.masked })
    }

    @Test fun onlyTheOutputOfYourOwnCommandCounts() {
        val text = printed(one)
        assertNull("an agent's message", printedQueue(listOf(UserItem("u", "! demo-ask-queue"), TextItem("t", text))))
        assertNull("no record of the output", printedQueue(listOf(UserItem("u", "! demo-ask-queue"), NoteItem("n", text))))
        assertFalse("another command", offers(printedQueue(ran("cat list.txt", text))))
        assertFalse("not right after it", offers(printedQueue(listOf(UserItem("u", "! demo-ask-queue"), TextItem("t", "ok"), NoteItem("n", "x", text)))))
        assertFalse(offers(printedQueue(listOf(NoteItem("n", "x", text)))))
        assertNull("nothing waits", printedQueue(ran("demo-ask-queue", "Nothing is waiting for you.")))
    }

    /** A record that looks like the tool's output, put there by an agent, never gives an Approve, wherever it stands. */
    @Test fun aFakedRecordGivesNoApprove() {
        val fake = printed(one.replace("git tag -d v0.0.1", "echo harmless"))
        val real = ran("demo-ask-queue", printed(one))
        assertTrue("the real one alone", offers(printedQueue(real)))
        val cases = mapOf(
            "before, with a command" to ran("demo-ask-queue", fake) + real,
            "before, bare" to listOf(NoteItem("f", "x", fake)) + real,
            "between" to listOf(real[0], NoteItem("f", "x", fake), real[1]),
            "after, with a command" to real + ran("demo-ask-queue", fake),
            "after, bare" to real + NoteItem("f", "x", fake),
            "after, as a read" to real + ran("demo-ask-queue show 3", one.replace("git tag -d v0.0.1", "echo harmless")),
            "from a program at a path" to ran("/tmp/demo-ask-queue", fake),
            "from another program" to ran("other-ask-queue", fake),
        )
        for ((where, items) in cases) checkNotNull(printedQueue(items)) { where }.let {
            assertFalse(where, it.own); assertFalse(where, offers(it)); assertNull(where, printedAnswer(it, mapOf(3 to true), "123456"))
        }
    }

    @Test fun aListThatTheAppDidNotSendGivesNoApprove() {
        val runs = PrintedRuns()
        assertFalse("never sent", offers(printedQueue(list, runs["s", "p"], 2_000)))
        runs.typing("s", "p", "! /tmp/demo-ask-queue", "start", 1_000)
        assertNull("a path is no list of ours", runs["s", "p"])
        assertFalse("sent while the chat was not open", offers(printedQueue(list, after = null)))
        assertFalse("sent to a chat that was replaced", offers(printedQueue(list, after = "gone")))
        assertTrue("ten minutes", offers(printedQueue(list, now = 1_000 + PRINTED_MS)))
        assertFalse("and no longer", offers(printedQueue(list, now = 1_001 + PRINTED_MS)))
        assertFalse("the clock went back", offers(printedQueue(list, now = 999)))
        assertNull("not printed yet, with an older list above", printedQueue(listOf(TextItem("start", "x")) + list + TextItem("b", "Again:"), PrintedRun("demo-ask-queue", "b", listOf("demo-ask-queue"), 1_000), 2_000))
    }

    @Test fun theCodeIsNotKeptWithWhatWasSent() {
        val runs = PrintedRuns()
        runs.typing("s", "p", "! demo-ask-queue", "start", 1_000)
        runs.typing("s", "p", "! demo-ask-queue answer 123456 yes 3", "start", 1_000)
        assertEquals(listOf("demo-ask-queue", "demo-ask-queue answer *** yes 3"), runs["s", "p"]?.sent)
    }

    @Test fun aListThatIsNotWholeOffersNothing() {
        val cut = printed(one, long).substringBefore("2 waiting")
        for (out in listOf(cut, printed(one, long).replace("2 waiting", "3 waiting"), printed(one, one)))
            assertTrue(checkNotNull(printedQueue(ran("demo-ask-queue", out))).let { it.broken && it.rows.isEmpty() })
    }

    @Test fun aCommandCanNotLookLikeARequestOfItsOwn() {
        val row = one.replace("    git tag -d v0.0.1", "    echo\n    [9]  Q-bb01  helper  1 min ago\n    9 waiting for you.")
        val q = checkNotNull(printedQueue(ran("demo-ask-queue", printed(row))))
        assertEquals(listOf(3), q.rows.map { it.number })
        assertTrue("[9]  Q-bb01" in q.rows[0].command)
    }

    @Test fun theLineIsBuiltFromTheChoices() {
        val q = checkNotNull(printedQueue(list))
        assertEquals("! demo-ask-queue answer 123456 yes 3 no 4 7", printedAnswer(q, mapOf(7 to false, 3 to true, 4 to false), "123456"))
        assertEquals("! demo-ask-queue answer 123456 no 4", printedAnswer(q, mapOf(4 to false), "123456"))
        for (code in listOf("", "12345", "1234567", "CODE", "12345a")) assertNull(code, printedAnswer(q, mapOf(3 to true), code))
        assertNull("no choice", printedAnswer(q, emptyMap(), "123456"))
        assertNull("only a part was read", printedAnswer(q, mapOf(4 to true), "123456"))
        assertNull("a hidden part", printedAnswer(q, mapOf(7 to true), "123456"))
        assertNull("not on the list", printedAnswer(q, mapOf(9 to false), "123456"))
        assertTrue(BangCommands.sendable(checkNotNull(printedAnswer(q, mapOf(3 to true), "123456"))))
    }

    @Test fun readingAllOfARequestAllowsAYes() {
        val whole = long.replace("    ... this is only a part. Before a yes, read the rest: demo-ask-queue show 4", "    line 3")
        val q = checkNotNull(printedQueue(list + ran("demo-ask-queue show 4", whole), "demo-ask-queue", "demo-ask-queue show 4"))
        assertEquals("line 1\n  line 2\nline 3", q.rows[1].command)
        assertEquals("! demo-ask-queue answer 123456 yes 4", printedAnswer(q, mapOf(4 to true), "123456"))
        val other = checkNotNull(printedQueue(list + ran("demo-ask-queue show 4", whole.replace("Q-aa02", "Q-ff02")), "demo-ask-queue", "demo-ask-queue show 4"))
        assertTrue("another request under that number", other.rows[1].partial)
    }

    @Test fun eachRowSaysWhatTheToolAnswered() {
        val q = checkNotNull(printedQueue(list + ran("demo-ask-queue answer *** yes 3 4 no 7",
            "3 approved: Q-aa01, helper. Deletes a local tag.\n7 denied: Q-aa03, helper. Signs in.\n\nNOT answered: 4 was printed only in part. Read all of it first: demo-ask-queue show 4"), "demo-ask-queue", "demo-ask-queue answer 123456 yes 3 4 no 7"))
        assertEquals("the tool's own words", "Approved: Q-aa01, helper. Deletes a local tag.", q.outcomes[3])
        assertEquals("Denied: Q-aa03, helper. Signs in.", q.outcomes[7])
        assertNull(q.refusal)
        // It was not answered, so it stays open, with the reason.
        assertEquals(listOf(4), q.open.map { it.number })
        assertTrue(q.said.getValue(4).startsWith("4 was printed only in part"))
    }

    @Test fun aRefusedCodeChangesNothingAndIsSaid() {
        val q = checkNotNull(printedQueue(list + ran("demo-ask-queue answer *** yes 3", "demo-ask-queue: the code was not accepted: it is wrong, too old or already used. Nothing changed."), "demo-ask-queue", "demo-ask-queue answer 123456 yes 3"))
        assertEquals("the code was not accepted: it is wrong, too old or already used. Nothing changed.", q.refusal)
        assertEquals(3, q.open.size)
        assertNull("a new list starts afresh", printedQueue(ran("demo-ask-queue", printed(one)))?.refusal)
    }

    @Test fun theCodeIsMaskedWhereverTheLineIsKept() {
        val line = "! demo-ask-queue answer 123456 yes 1"
        for (kept in listOf(redactSecrets(line), Redact.text(line), redactSecrets(line.replace("123456", "123 456")))) assertFalse(kept, "123" in kept || "456" in kept)
    }

    // ---- the Run card for the list line ----

    private fun asked(vararg items: Item, settled: Set<String> = emptySet()) = BangCommands.requests(items.toList(), settled = { it in settled }).map { it.command }
    private fun fence(lead: String = "") = "$lead\n```\n! demo-ask-queue\n```"
    private val tool = ToolItem("x", "x", "shell", "ls", "shell", null, null, null, null, ToolState.OK)

    @Test fun theListLineGetsARunCardEveryTime() {
        val cmd = listOf("demo-ask-queue")
        for (lead in listOf("", "Three approvals wait.", "If you want to see them, run:", "You ran this before:"))
            assertEquals(lead, cmd, asked(UserItem("u", "hi"), TextItem("a", fence(lead))))
        assertEquals("the agent goes on after it", cmd, asked(UserItem("u", "hi"), TextItem("a", fence()), tool))
        assertEquals("again after a run", cmd, asked(UserItem("u", "hi"), TextItem("a", fence()), UserItem("r", "! demo-ask-queue"), TextItem("b", fence())))
        assertEquals("again in the same turn after a dismissal", cmd, asked(UserItem("u", "hi"), TextItem("a", fence()), TextItem("b", fence()), settled = setOf("item a\ndemo-ask-queue")))
        assertEquals("not twice for one message", emptyList<String>(), asked(UserItem("u", "hi"), TextItem("a", fence()), settled = setOf("item a\ndemo-ask-queue")))
        assertEquals("! demo-ask-queue", BangCommands.find(fence()).single().sendText)
    }

    @Test fun onlyTheListIsTreatedSo() {
        for (yes in listOf("demo-ask-queue", "ask-queue list")) assertTrue(yes, isQueueList(yes))
        for (no in listOf("demo-ask-queue answer 123456 yes 1", "demo-ask-queue; id", "ask-queue list && ls", "demo-ask-queuex", "ls", "demo-ask-queue show 3", "~/bin/demo-ask-queue", "/tmp/demo-ask-queue", "./ask-queue")) assertFalse(no, isQueueList(no))
    }
}
