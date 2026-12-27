package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 2.2.33: pi's permission prompt taller than its pane (two live captures of pi 1.10.0, with neutral words) and the command in its log. */
class PiGate2233Test {
    private fun cap(n: String) = checkNotNull(javaClass.getResource("/captures/hd2233-tall/pi/$n")) { n }.readText()
    private fun call(command: String, id: String = "c1", state: ToolState = ToolState.RUNNING, out: String? = null) =
        ToolItem(id, id, "bash", "bash", "execute", JSONObject().put("command", command).toString(1), null, null, out, state)
    private fun card(screen: String, vararg commands: String) =
        withPiLog(activePiQuestion(screen, "1.10.0"), piCalls(commands.mapIndexed { i, c -> call(c, "c$i") }))!!
    private fun assertDenyOnly(p: Prompt) {
        assertEquals(listOf("Deny (Esc)"), p.choices.map { it.label })
        assertEquals(listOf("esc"), menuKeys(p, p.choices.single()))
        assertTrue(p.parts!!.blocks.last().text.contains("terminal"))
    }

    @Test fun bothCapturesGiveTheWholeCommandWithYesAndNo() {
        for (n in 1..2) {
            val command = cap("confirm-$n.command")
            val p = card(cap("confirm-$n.txt"), command)
            assertEquals("$n", command, p.parts!!.command)
            assertTrue(p.parts!!.heading!!, p.parts!!.heading!!.startsWith("Run this shell command? (needs a person: ") && p.parts!!.heading!!.endsWith("is not rm))"))
            assertEquals(listOf("Yes", "No"), p.choices.map { it.label })
            assertFalse(p.terminalReview)
            assertEquals(listOf("up", "enter"), menuKeys(p, p.choices[0]))
            assertEquals(listOf("esc"), menuKeys(p, p.choices[1]))
            assertNull("never by voice", com.billmongan.herdrdroid.voice.voiceCardKeys(p, p.choices[0]))
        }
    }

    @Test fun withoutTheCommandOnlyDenyIsOffered() {
        for (n in 1..2) {
            val p = card(cap("confirm-$n.txt"))
            assertDenyOnly(p)
            assertEquals(PI_BELOW_NOTE, p.parts!!.blocks.last().text)
        }
    }

    @Test fun anyDifferenceInTheVisiblePartMeansNoYes() {
        val command = cap("confirm-1.command")
        val screen = cap("confirm-1.txt")
        assertDenyOnly(card(screen, cap("confirm-2.command")))
        assertDenyOnly(card(screen, command.replace("tray 24", "tray 25")))
        assertDenyOnly(card(screen, command.replace("jar 13 =.\ncrate 14", "crate 14")))
        assertDenyOnly(card(screen, "x=1; $command"))
        assertDenyOnly(card(screen, command.substringBefore("cat > /tmp/ex-birds")))
        // Rows joined that pi would not have wrapped.
        assertDenyOnly(card(cap("confirm-2.txt"), cap("confirm-2.command").replace("three) and j\n", "three) and j ")))
    }

    @Test fun twoOpenCommandsThatBothFitAreNotTold() {
        val command = cap("confirm-1.command")
        assertDenyOnly(card(cap("confirm-1.txt"), command, "$command\ntrue"))
        assertEquals("c0", card(cap("confirm-1.txt"), command, cap("confirm-2.command")).piCall)
    }

    @Test fun aCommandThatCannotBeReadWholeIsNeverApproved() {
        val command = cap("confirm-1.command")
        val screen = activePiQuestion(cap("confirm-1.txt"), "1.10.0")
        val clipped = call(command).let { it.copy(input = it.input!!.dropLast(9) + "\n… (9 more characters)") }
        assertDenyOnly(withPiLog(screen, piCalls(listOf(clipped)))!!)
        assertDenyOnly(withPiLog(screen, piCalls(listOf(call(command), clipped.copy(id = "c2"))))!!)
        for (odd in listOf("\u001b[2K", "\u0008", "\u202e", "\u200b")) assertDenyOnly(card(cap("confirm-1.txt"), "$command$odd"))
        assertDenyOnly(withPiLog(screen, piCalls(listOf(call(command, state = ToolState.OK))))!!)
    }

    /** Simulated from a capture: the pane is just tall enough for the first choice. */
    @Test fun theFirstChoiceOnTheScreenEndsTheCommand() {
        val rows = cap("confirm-1.txt").trimEnd().lines()
        for (yes in listOf(" → Yes", "   Yes")) {
            val screen = (rows.dropLast(1) + "" + yes + rows.last()).joinToString("\n")
            val seen = cap("confirm-1.command").substringBefore("\ncat > /tmp/ex-tree")
            assertEquals(yes, seen, card(screen, seen).parts!!.command)
            assertDenyOnly(card(screen, cap("confirm-1.command")))
        }
    }

    /** Simulated: pi's other screen mode keeps the choices in view and loses the start. */
    @Test fun aPromptCutAtTheTopIsMatchedToTheEndOfTheCommand() {
        val command = "cd /work/project\n" + (1..30).joinToString("\n") { "echo step number $it" }
        val tail = command.lines().takeLast(12).joinToString("\n") { " $it" }
        for (options in listOf(" → Yes\n   No", "   Yes\n → No")) {
            val screen = "$tail\n\n$options\n~/work/app (branch)\n"
            val p = card(screen, command)
            assertEquals(command, p.parts!!.command)
            assertEquals(listOf("up", "enter"), menuKeys(p, p.choices[0]))
            assertDenyOnly(card(screen, "$command\necho more"))
            assertDenyOnly(card(screen))
        }
        assertDenyOnly(card(" ls\n\n → Yes\n   No\n~/work/app (branch)\n", "rm -r x; ls"))
    }

    @Test fun otherPiCardsAreLeftAlone() {
        assertNull(withPiLog(null, emptyList()))
        val whole = checkNotNull(activePiQuestion(checkNotNull(javaClass.getResource("/screens/pi/hd2232/done-gate-94.txt")).readText(), "1.10.0"))
        assertSame(whole, withPiLog(whole, emptyList()))
    }

    @Test fun theLogTellsWhichAnswerPiTook() {
        fun took(state: ToolState, yes: Boolean, out: String? = null) = piTook(listOf(call("ls", state = state, out = out)), "c1", yes)
        assertNull(took(ToolState.OK, true))
        assertNull(took(ToolState.ERROR, true, "x\n\nCommand exited with code 2"))
        assertTrue(took(ToolState.ERROR, true, "Ask first")!!.contains("did not run"))
        assertNull(took(ToolState.ERROR, false, "Ask first"))
        assertTrue(took(ToolState.OK, false)!!.contains("ran"))
        assertEquals(PI_WAITS, took(ToolState.RUNNING, true))
    }
}
