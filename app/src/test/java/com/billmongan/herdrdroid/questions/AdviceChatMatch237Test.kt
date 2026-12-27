package com.billmongan.herdrdroid.questions

import com.billmongan.herdrdroid.partlyRead
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PiCall
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.withOmpLog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** hd237: a recommendation asked from Waiting on you must still fit the same card as Chat reads it, and never fit a different one. */
class AdviceChatMatch237Test {
    private val server = "srv"
    private val pane = Pane("p1", "t1", "w1", "omp", Status.NEEDS_YOU, "", "/work")

    private val first = "cd /srv/garden && python3 - <<'PY'"
    private val command = "$first\n" + (1..30).joinToString("\n") { "row $it of the planting plan" } + "\nPY"

    private fun box(rows: List<String>, seconds: String, w: Int = 60): String =
        "\n╭─ Allow tool: bash " + "─".repeat(w - 16) + "╮\n" +
            (rows + "❯ Approve" + "  Approve bash for this session" + "  Deny").joinToString("\n") { "│ " + it.padEnd(w) + " │" } +
            "\n├" + "─".repeat(w + 2) + "┤\n│ " + "↑/↓ choose · ⏎ select · ⎋ deny · type to deny and steer".padEnd(w) + " │\n╰" + "─".repeat(w + 2) + "╯\n\n ❓ $seconds > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n"

    private fun cut(seconds: String, command: String = this.command, from: Int = 0) =
        box((("Command: $command").lines().drop(from).take(8)).mapIndexed { i, r -> r.padEnd(59) + if (i == 2) "█" else "│" }, seconds)

    private fun card(screen: String, calls: List<PiCall> = emptyList()): Prompt {
        val prompt = checkNotNull(detectPrompt(screen, true, "omp"))
        return if (calls.isEmpty()) prompt else checkNotNull(withOmpLog(prompt, calls))
    }

    private fun adviceFile(q: AdviceQuestion): String =
        "coordinator/${q.id} " + JSONObject().put("v", 1).put("id", q.id).put("digest", q.digest)
            .put("answer", "Approve").put("reason", "It fits the plan.").put("by", "lead")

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
    @Test fun cutAdviceCannotAuthorizeTheWholeCommandThatArrivesLater() {
        val asked = ask(card(cut("2m")))
        val whole = adviceForPrompt(server, pane, card(cut("2m"), listOf(PiCall("call-1", command)))).single()
        assertFalse("cut and whole requests have different identities", asked.fits(whole))
    }

    /** (c) the reverse: asked on the whole card, Chat reads the cut box. */
    @Test fun wholeCommandAdviceCannotAuthorizeACutReading() {
        val asked = ask(card(cut("2m"), listOf(PiCall("call-1", command))))
        val cut = adviceForPrompt(server, pane, card(cut("2m"))).single()
        assertFalse("the cut box does not identify the whole command", asked.fits(cut))
    }

    /** H1: only the box's decoration comes out of the comparison; a sign is part of the command. */
    @Test fun aSignInTheCommandIsNotDecoration() {
        assertEquals("rm-rf/~", cardNorm("rm -rf /~"))
        assertFalse(cardNorm("a > b") == cardNorm("a | b"))
        assertFalse(cardNorm("x -v") == cardNorm("x v"))
        assertEquals("abc", cardNorm("a\u2500b\u2502c"))
    }

    /** H2: an unread cut card fits nothing. */
    @Test fun aBlankCutFitsNothing() {
        val whole = ask(card(cut("2m"), listOf(PiCall("call-1", command))))
        val blank = card(cut("2m")).copy(question = "", parts = null)
        assertFalse("a cut with no command visible must not fit any command", whole.fitsPromptCard(blank))
    }

    /** M1: the same words in a new terminal of the same pane are a new question, with no old answer. */
    @Test fun theSameWordsInANewTerminalGetTheirOwnRequestAndNoOldAnswer() {
        val asked = ask(card(cut("2m")))
        val other = adviceForPrompt(server, pane.copy(terminalId = "term2"), card(cut("2m"))).single()
        assertNotEquals(asked.id, other.id)
        val got = readQuestionHints(adviceFile(asked), listOf(other), "lead")
        assertTrue("a new terminal must not take the old answer", got.isEmpty())
    }

    /** (d) two different commands that show the same start must never share advice. */
    @Test fun adviceForOneCommandNeverFitsAnotherWithTheSameVisibleStart() {
        val other = "$first\n" + (1..30).joinToString("\n") { "row $it of a different plan" } + "\nPY"
        val asked = ask(card(cut("2m"), listOf(PiCall("call-A", command))))
        val otherCard = card(cut("2m", other), listOf(PiCall("call-B", other)))
        assertFalse("advice for one call must never fit another: " + why(asked, otherCard), asked.matches(server, "p1", otherCard))
    }

    /** (e) the coordinator answered the id the list saw; the chat reads the same waiting prompt again. */
    @Test fun aCutAnswerNeverFollowsAnAlias() {
        val askedCard = card(cut("2m"))
        val asked = ask(askedCard)
        val variants = listOf(
            "the whole command arrives from the log" to ask(card(cut("2m"), listOf(PiCall("call-1", command)))),
            "another instance" to adviceForPrompt(server, pane, askedCard, emptyList(), "inst-B").single(),
            "the terminal id fills in" to adviceForPrompt(server, pane.copy(terminalId = "term2"), askedCard).single(),
            "the session fills in" to adviceForPrompt(server, pane.copy(sessionId = "sess2"), askedCard).single(),
        )
        val bad = mutableListOf<String>()
        variants.forEach { (name, q) ->
            val aliases = mapOf("coordinator/${asked.id}" to (asked to q))
            val got = readQuestionHints(adviceFile(asked), listOf(q), "lead", aliases)
            if (got.containsKey(q)) bad += "$name (asked=${asked.id.take(10)} chat=${q.id.take(10)})"
        }
        assertTrue("an alias accepted a cut answer: " + bad.joinToString("; "), bad.isEmpty())
    }

    @Test fun aliasesRequireTheOriginalIdAndDigest() {
        val asked = ask(card(cut("2m")))
        val whole = ask(card(cut("2m"), listOf(PiCall("call-1", command))))
        val aliases = mapOf("coordinator/${asked.id}" to (asked to whole))
        val file = adviceFile(asked)
        for (bad in listOf(file.replace(asked.digest, whole.digest), file.replaceAfter(" ", file.substringAfter(" ").replace(asked.id, whole.id))))
            assertTrue(readQuestionHints(bad, listOf(whole), "lead", aliases).isEmpty())
    }

    @Test fun oneFileDoesNotHideTheNextOnTheSecondPoll() {
        val first = adviceForPrompt(server, pane.copy(terminalId = "term"),
            card(cut("2m"), listOf(PiCall("call-1", command)))).single()
        assertTrue(first.boundPermission)
        val next = first.copy(id = "another")
        val files = listOf(first, first, next).joinToString("\n", transform = ::adviceFile)
        repeat(2) { assertEquals(setOf(first, next), readQuestionHints(files, listOf(first, next), "lead").keys) }
    }

    @Test fun aServerFileWithOnlyTheVisibleWordsCannotIdentifyAShortCommand() {
        val q = ask(card(cut("2m")))
        val id = "P-" + q.digest.take(16)
        val row = JSONObject().put("v", 2).put("id", id).put("digest", q.digest).put("pane", q.pane.id)
            .put("question", q.question).put("answer", "Approve").put("reason", "Looks fine").put("by", "lead")
        assertTrue(readQuestionHints("coordinator/$id $row", listOf(q), "lead").isEmpty())
    }

    internal fun shortenedBox(seconds: String) = cut(seconds)
}
