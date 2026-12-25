package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 2.2.33, simulated from omp 19.6.1's own drawing code: an Oh My Pi tool approval that shows only a part of its command. */
class OmpApprovalCut2233Test {
    private val command = "cat > notes.txt <<'EOF'\n" + (1..20).joinToString("\n") { "line $it of the notes" } + "\nEOF\nmake publish"
    private fun box(rows: List<String>, w: Int = 60): String {
        return "\n╭─ Allow tool: bash " + "─".repeat(w - 16) + "╮\n" +
            (rows + "❯ Approve" + "  Approve bash for this session" + "  Deny").joinToString("\n") { "│ " + it.padEnd(w) + " │" } +
            "\n├" + "─".repeat(w + 2) + "┤\n│ " + "↑/↓ choose · ⏎ select · ⎋ deny · type to deny and steer".padEnd(w) + " │\n╰" + "─".repeat(w + 2) + "╯\n\n ❓ 2m > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n"
    }
    private fun scrolled(from: Int) = box(("Command: $command").lines().drop(from).take(8).mapIndexed { i, r -> r.padEnd(59) + if (i == 2) "█" else "│" })
    private fun card(screen: String, vararg calls: String) =
        withOmpLog(checkNotNull(detectPrompt(screen, true, "omp")), calls.mapIndexed { i, c -> PiCall("c$i", c) })!!

    @Test fun theWholeCommandComesFromTheLog() {
        for (screen in listOf(box(listOf("Command: cat > notes.txt <<'EOF' …")), scrolled(0), scrolled(4))) {
            val p = card(screen, command, "ls")
            assertEquals(command, p.parts!!.command)
            assertTrue(p.ompFromLog)
            assertEquals(listOf("Approve", "Approve bash for this session", "Deny"), p.choices.map { it.label }.take(3))
            assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[2]))
            assertNotNull(cardRegion(screen, p))
        }
    }

    @Test fun anotherCommandIsNotShownForIt() {
        for (screen in listOf(box(listOf("Command: cat > notes.txt <<'EOF' …")), scrolled(0), scrolled(4))) {
            for (calls in listOf(emptyList(), listOf(command.replace("line", "row").replace("notes.txt", "other.txt")), listOf(command, "$command\nmore"))) {
                val p = card(screen, *calls.toTypedArray())
                assertFalse(p.ompFromLog)
                assertEquals(OMP_PART_NOTE, p.parts!!.blocks.last().text)
            }
        }
    }

    /** The first line of the command is cut by the width of the box as well (drawn as a live one, 91 wide, with neutral words). */
    @Test fun aFirstLineCutByTheWidthIsMatchedByItsStart() {
        val long = "command cd /home/user/work/reports/monthly/garden-lists/spring && cat > extract.py <<'PY'\n" +
            (1..14).joinToString("\n") { "row $it" } + "\nPY\nfor f in a b; do docker run --rm tool \$f; done"
        val shown = "Command: $long".lines().first().take(86).trimEnd() + "…"
        assertTrue("the width cuts it", "Command: ${long.lines().first()}".length > 86)
        val screen = box(listOf(shown), 87)
        assertEquals(long, card(screen, long, "ls").parts!!.command)
        assertTrue(card(screen, long, "ls").ompFromLog)
        // Two that wait and start the same: not told apart. One that was answered does not count.
        assertFalse(card(screen, long, long.replace("row 9", "row nine")).ompFromLog)
        fun item(id: String, c: String, state: ToolState) =
            ToolItem(id, id, "bash", "bash", "execute", JSONObject().put("command", c).toString(1), null, null, null, state)
        val log = listOf(item("a", long.replace("row 3", "row three"), ToolState.OK), item("b", long, ToolState.RUNNING))
        assertEquals(long, withOmpLog(detectPrompt(screen, true, "omp"), piCalls(log))!!.parts!!.command)
        // A few characters say too little.
        assertFalse(card(box(listOf("Command: command cd /ho…"), 87), long).ompFromLog)
    }

    @Test fun aBoxThatShowsAllIsLeftAlone() {
        val p = checkNotNull(detectPrompt(box(listOf("Command: make test")), true, "omp"))
        assertSame(p, withOmpLog(p, listOf(PiCall("c", "make test\nrm x"))))
    }
}
