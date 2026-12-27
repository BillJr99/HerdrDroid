package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd235: the whole command from the log when many calls begin with the same first line. */
class OmpWholeCommandHd235Test {
    private val first = "cd /srv/garden && python3 - <<'PY'"
    private val command = "$first\n" + (1..40).joinToString("\n") { "row $it of the planting plan" } + "\nPY"

    private fun box(rows: List<String>, w: Int = 60): String =
        "\n╭─ Allow tool: bash " + "─".repeat(w - 16) + "╮\n" +
            (rows + "❯ Approve" + "  Approve bash for this session" + "  Deny").joinToString("\n") { "│ " + it.padEnd(w) + " │" } +
            "\n├" + "─".repeat(w + 2) + "┤\n│ " + "↑/↓ choose · ⏎ select · ⎋ deny · type to deny and steer".padEnd(w) + " │\n╰" + "─".repeat(w + 2) + "╯\n\n ❓ 2m > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n"

    private fun scrolled(from: Int, command: String = this.command) =
        box((("Command: $command").lines().drop(from).take(8)).mapIndexed { i, r -> r.padEnd(59) + if (i == 2) "█" else "│" })

    private fun item(id: String, c: String, state: ToolState) = ToolItem(id, id, "bash", "bash", "execute",
        JSONObject().put("command", c).toString(1), null, null, null, state)

    @Test fun tenFinishedCallsWithTheSameFirstLineDoNotHideTheWaitingOne() {
        // The bug: the finished calls share the command's first line, so the match alone cannot tell them apart.
        val screen = scrolled(0)
        val waiting = item("w", command, ToolState.RUNNING)
        val finished = (1..10).map { item("f$it", command.replace("row 40", "row forty"), ToolState.OK) }
        val p = withOmpLog(checkNotNull(detectPrompt(screen, true, "omp")), piCalls(finished + listOf(waiting)))!!
        assertEquals(command, p.parts!!.command)
        assertTrue(p.ompFromLog)
    }

    @Test fun aThreeHundredLineCommandIsShownWhole() {
        val long = "cd /srv/garden && python3 - <<'PY'\n" + (1..300).joinToString("\n") { "value $it" } + "\nPY"
        val screen = scrolled(0, long)
        val p = withOmpLog(checkNotNull(detectPrompt(screen, true, "omp")), listOf(PiCall("c", long)))!!
        assertEquals(long, p.parts!!.command)
    }

    @Test fun aFileEditShowsItsArguments() {
        val edit = "replace /srv/garden/plan.txt\n-old-\nspring peas\n+new+\nwinter wheat"
        val screen = box(listOf("Command: replace /srv/garden/plan.txt …"), 60)
        val p = withOmpLog(checkNotNull(detectPrompt(screen, true, "omp")), listOf(PiCall("e", edit)))
        assertTrue(checkNotNull(p).ompFromLog)
        assertEquals(edit, p.parts!!.command)
    }

    @Test fun twoWaitingCallsThatBothFitAreNotAnsweredForOneOfThem() {
        val other = command.replace("row 40", "row forty")
        val screen = scrolled(0)
        val p = withOmpLog(checkNotNull(detectPrompt(screen, true, "omp")),
            listOf(PiCall("a", command), PiCall("b", other)))
        // Ambiguous: no answer may be sent for either, so the card keeps only what the box shows.
        assertFalse(checkNotNull(p).ompFromLog)
        assertEquals(OMP_PART_NOTE, p.parts!!.blocks.last().text)
    }

    private val source = QuestionSource("s", "Server", true, Pane("p", "t", "w", "omp", Status.NEEDS_YOU, "", "/work"))
    private val list = QuestionsAggregator().apply { update(listOf(source)) }
    private fun approval(id: String?, text: String = command) =
        withOmpLog(ompToolApproval(box(listOf("Command: $first…"))), listOfNotNull(id?.let { PiCall(it, text) }))!!
    private fun read(prompt: Prompt) = list.run {
        applyRead(source, com.billmongan.herdrdroid.questions.QuestionRead(prompt, null))
        entries().single()
    }

    @Test fun lateLogFillsTheSameCard() {
        val before = read(approval(null))
        val after = read(approval("one"))
        assertEquals(command, after.prompt!!.parts!!.command)
        assertEquals(before.generation, after.generation)
    }

    @Test fun missingLogKeepsTheCommandAndItsSendGuard() {
        val before = read(approval("one"))
        val after = read(approval(null))
        assertEquals(before.prompt, after.prompt)
        assertEquals(before.generation, after.generation)
        assertFalse(cardAnswerStillFits(after.prompt!!, approval(null)))
    }

    @Test fun anotherCallEvenWithIdenticalTextNeedsItsOwnAnswer() {
        val one = approval("one")
        val two = approval("two")
        assertFalse(read(one).generation == read(two).generation)
        assertFalse(cardAnswerStillFits(one, two))
        assertFalse(cardAnswerStillFits(one, approval("three", command.replace("row 40", "other"))))
    }

    @Test fun theBoxConfirmsAcrossLogReadsButNotAcrossCalls() {
        val gate = QuestionConfirm()
        fun offer(p: Prompt) = gate.offer("p", QuestionRead(p, topped = true, complete = true))
        val cut = approval(null)
        val full = approval("one")
        assertEquals(cut.question, full.reminderQuestion())
        assertFalse(offer(cut))
        assertTrue(offer(full))
        assertTrue(offer(cut))
        assertFalse(offer(approval("two")))
        assertTrue(offer(approval("two")))
        gate.forget("p")
        assertFalse(offer(cut))
    }
}
