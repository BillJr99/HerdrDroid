package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.partlyRead
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PiCall
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.withOmpLog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd237: a recommendation asked from Waiting on you must still fit the same card as Chat reads it, and never fit a different one. */
class AdviceChatMatch237Test {
    private val server = "srv"
    private val pane = Pane("p1", "t1", "w1", "omp", Status.NEEDS_YOU, "", "/work", terminalId = "term1", sessionId = "sess1")

    private val first = "cd /srv/garden && python3 - <<'PY'"
    private val command = "$first\n" + (1..30).joinToString("\n") { "row $it of the planting plan" } + "\nPY"

    private fun box(rows: List<String>, seconds: String, w: Int = 60): String =
        "\n╭─ Allow tool: bash " + "─".repeat(w - 16) + "╮\n" +
            (rows + "❯ Approve" + "  Approve bash for this session" + "  Deny").joinToString("\n") { "│ " + it.padEnd(w) + " │" } +
            "\n├" + "─".repeat(w + 2) + "┤\n│ " + "↑/↓ choose · ⏎ select · ⎋ deny · type to deny and steer".padEnd(w) + " │\n╰" + "─".repeat(w + 2) + "╯\n\n ❓ $seconds > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n"

    private fun cut(seconds: String, command: String = this.command, from: Int = 0) =
        box((("Command: $command").lines().drop(from).take(8)).mapIndexed { i, r -> r.padEnd(59) + if (i == 2) "█" else "│" }, seconds)

    private fun card(screen: String, calls: List<PiCall> = emptyList()): com.billmongan.herdrdroid.herdr.Prompt {
        val prompt = checkNotNull(detectPrompt(screen, true, "omp"))
        return if (calls.isEmpty()) prompt else checkNotNull(withOmpLog(prompt, calls))
    }

    private fun ask(prompt: com.billmongan.herdrdroid.herdr.Prompt): AdviceQuestion {
        val list = adviceForPrompt(server, pane, prompt)
        assertTrue("the card is asked of the coordinator, not dropped", list.isNotEmpty())
        return list.single()
    }

    private fun why(candidate: AdviceQuestion, prompt: com.billmongan.herdrdroid.herdr.Prompt): String =
        "asked on ${candidate.question.take(24)} chat partlyRead=${partlyRead(prompt)}"

    /** (a) asked from the list on a cut card, then Chat reads the same box again with another spinner. */
    @Test fun aCutCardAskedFromTheListStillFitsTheChatReading() {
        val asked = ask(card(cut("2m")))
        val chat = card(cut("9m"))
        assertTrue("the list advice must highlight in Chat: " + why(asked, chat), asked.matches(server, "p1", chat))
    }

    /** (b) asked while the card is cut, the whole command arrives from omp's log afterwards. */
    @Test fun adviceAskedWhileCutFitsTheWholeCommandThatArrivesLater() {
        val asked = ask(card(cut("2m")))
        val whole = card(cut("2m"), listOf(PiCall("call-1", command)))
        assertTrue("the cut advice must fit the whole card: " + why(asked, whole), asked.matches(server, "p1", whole))
    }

    /** (c) the reverse: asked on the whole card, Chat reads the cut box. */
    @Test fun adviceAskedOnTheWholeCardFitsTheCutReading() {
        val asked = ask(card(cut("2m"), listOf(PiCall("call-1", command))))
        val cut = card(cut("2m"))
        assertTrue("the whole-card advice must fit the cut reading: " + why(asked, cut), asked.matches(server, "p1", cut))
    }

    /** (d) two different commands that show the same start must never share advice. */
    @Test fun adviceForOneCommandNeverFitsAnotherWithTheSameVisibleStart() {
        val other = "$first\n" + (1..30).joinToString("\n") { "row $it of a different plan" } + "\nPY"
        val asked = ask(card(cut("2m"), listOf(PiCall("call-A", command))))
        val otherCard = card(cut("2m", other), listOf(PiCall("call-B", other)))
        assertFalse("advice for one call must never fit another: " + why(asked, otherCard), asked.matches(server, "p1", otherCard))
    }
}
