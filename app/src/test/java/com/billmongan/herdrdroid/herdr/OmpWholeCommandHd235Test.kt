package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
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
}
