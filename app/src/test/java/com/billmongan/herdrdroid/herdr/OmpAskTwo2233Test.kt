package com.billmongan.herdrdroid.herdr

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * A simulated Oh My Pi Ask with several questions, drawn as the captured one: only the question with the highlight shows its
 * options, the others are folded to their answers cut at 20 characters, and while Submit has the highlight all of them are.
 */
internal class OmpTwoSim(val questions: List<Pair<String, List<String>>>, val picks: MutableList<Int?>, val lead: List<String> = emptyList(),
    val notes: List<String> = emptyList(), val height: Int = 18, val inner: Int = 86) {
    /** The question with the highlight ([questions].size: Submit) and its row. */
    var at = questions.lastIndex
    var row = 0
    var top = 0
    var submitted: List<Int?>? = null
    val keys = mutableListOf<String>()

    private fun wrap(s: String, first: String, next: String): List<String> {
        val out = mutableListOf<String>(); var line = first; var bare = true
        for (w in s.split(" ")) {
            if (!bare && line.length + 1 + w.length > inner) { out += line; line = next + w } else line += (if (bare) "" else " ") + w
            bare = false
        }
        return out + line
    }
    private fun cut(s: String) = if (s.length <= 20) s else s.take(19).trimEnd() + "…"

    fun frame(): String {
        val rows = mutableListOf<String>()
        lead.forEach { p -> rows += if (p.startsWith("• ")) wrap(p.drop(2), "• ", "  ") else wrap(p, "", ""); rows += "" }
        var focus = 0..0
        questions.forEachIndexed { q, (text, options) ->
            if (q == at) {
                rows += wrap(text, "", "")
                (options + "Other: type your own").forEachIndexed { i, o ->
                    val r = wrap(o, (if (i == row) "❯ " else "  ") + (if (picks[q] == i) "◉ " else "○ "), "    ")
                    if (i == row) focus = rows.size until rows.size + r.size
                    rows += r
                }
            } else {
                rows += (if (picks[q] == null) "○ " else "✓ ") + text
                rows += options.mapIndexed { i, o -> (if (picks[q] == i) "✓ " else "") + cut(o) }.joinToString("   ", prefix = "   ")
            }
            rows += ""
        }
        notes.forEach { rows += wrap(it, "", ""); rows += "" }
        if (at == questions.size) focus = rows.size..rows.size
        rows += if (at == questions.size) "❯ Submit" else "  Submit"
        top = top.coerceIn((focus.last - height + 2).coerceIn(0, focus.first), focus.first).coerceIn(0, (rows.size - height).coerceAtLeast(0))
        val scrolls = rows.size > height
        val thumb = if (!scrolls) 0..-1 else (top * height / rows.size).let { it..(it + height * height / rows.size).coerceAtMost(height - 1) }
        val head = "Ask · ${picks.count { it != null }} of ${questions.size} answered"
        return "\n╭─ $head " + "─".repeat(inner - head.length) + "──╮\n" +
            rows.drop(top).take(height).withIndex().joinToString("\n") { (i, r) -> "│ " + r.padEnd(inner + 1) + (if (!scrolls) "  " else if (i in thumb) "█ " else "│ ") + "│" } +
            "\n╰" + "─".repeat(inner + 4) + "╯\n\n  ⎋ Choosing\n ❓ 2m > ◑ example__model > 📁 ~/work/apps ▶──────50%───┃────1M─\n╰─\n"
    }

    fun key(k: String): String {
        k.split(" ").filter { it.isNotEmpty() }.forEach {
            keys += it
            val rows = questions.getOrNull(at)?.second?.size
            when (it) {
                "down" -> if (rows != null) { if (row < rows) row++ else { at++; row = 0 } }
                "up" -> if (rows != null && row > 0) row-- else if (at > 0) { at--; row = questions[at].second.size }
                "enter" -> if (rows == null) { submitted = picks.toList(); return OmpTallSim.DONE } else if (row < rows) { picks[at] = row; at++; row = 0 }
            }
        }
        return frame()
    }
}

/** 2.2.33: an Oh My Pi Ask with two questions, answered but not submitted, taller than its box. */
class OmpAskTwo2233Test {
    companion object {
        val scope = "Stage 3 scope: what it must include" to listOf(
            "Colour themes plus screen: stage 3 carries the colour path and the screen.",
            "Screen only: I build the screen and its host state.")
        val id = "Inventory id for the orders screen" to listOf(
            "B4f (next free; B4e stays the MAIL schedule)",
            "Keep the PLAN's B4e and move the MAIL schedule to another id (touches nav.kt, opts.kt, tests.kt inventory count, refresh budget name)")
        val lead = listOf("The colour exists but nothing builds it.", "That task has no colour field today.",
            "• The PLAN names the screen \"B4e Orders\". origin/master already gives B4e to the MAIL digest schedule (screens/nav.kt:136, :267, screens/opts.kt). B4f is the next free B4 id.")
        val notes = listOf("Either answer lets me start; I have not edited anything yet.")
        private fun esc(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;")
        val log: String = JSONObject().put("i", "Choosing").put("html", "<form>" + lead.joinToString("") {
            if (it.startsWith("• ")) "<ul><li>${esc(it.drop(2))}</li></ul>" else "<p>${esc(it)}</p>" } +
            listOf(scope, id).withIndex().joinToString("") { (n, q) -> "<fieldset><legend>${esc(q.first)}</legend>" +
                q.second.mapIndexed { i, o -> "<label><input type=\"radio\" name=\"q$n\" value=\"$i\"${if (i == 0) " checked" else ""}> ${esc(o)}</label>" }.joinToString("") + "</fieldset>" } +
            "<p>${esc(notes[0])}</p></form>").toString()
        internal fun sim(vararg picks: Int?, height: Int = 18) = OmpTwoSim(listOf(scope, id), picks.toMutableList(), lead, notes, height)
    }
    private val captured = checkNotNull(javaClass.getResource("/captures/hd2233-tall/omp/two-answered.txt")).readText()
    private fun card(screen: String) = checkNotNull(detectPrompt(screen, blocked = true, agent = "omp")?.forCard())
    private fun learn() = assertTrue(OmpAskWhole.learn(checkNotNull(OmpAskWhole.ofLog(log)), fromLog = true))

    @Before fun fresh() { OmpAskWhole.clear(); PromptMemo.clear() }
    @After fun after() = fresh()

    @Test fun theCaptureShowsBothAnswersEveryChoiceAndSubmit() {
        learn()
        for (screen in listOf(captured, sim(0, 0).frame())) {
            val p = card(screen)
            assertFalse(p.terminalReview)
            assertEquals(id.second + "Other: type your own" + OmpAsk.SUBMIT_LABEL + OmpAsk.CANCEL_LABEL, p.choices.map { it.label })
            assertEquals("1", p.selected)
            assertEquals(listOf(scope.second[0], id.second[0]), p.ompAsk!!.answers)
            assertTrue(p.parts!!.blocks.toString(), p.parts!!.blocks.any { "✓" in it.text && scope.second[0] in it.text })
        }
    }

    /** The answer on the screen counts, not the one the question came with. */
    @Test fun aChangedAnswerIsReadFromTheFoldedRows() {
        learn()
        assertEquals(scope.second[1], card(sim(1, 0).frame()).ompAsk!!.answers[0])
        assertEquals(id.second[1], card(sim(1, 1).frame()).ompAsk!!.answers[1])
    }

    @Test fun anAnswerOutOfSightIsNotGuessedAndNotSubmitted() {
        learn()
        val p = card(sim(0, 0, height = 6).frame())
        assertTrue(p.choices.none { it.label == OmpAsk.SUBMIT_LABEL })
        assertNull(p.ompAsk!!.answers[0])
        assertTrue(p.parts!!.blocks.any { "out of sight" in it.text })
    }

    @Test fun onSubmitTheFoldedQuestionsAreTheCard() {
        for (known in listOf(true, false)) {
            fresh()
            if (known) learn()
            // Too low for the text over the questions, so the box still scrolls.
            val p = card(sim(0, 1, height = 12).apply { at = 2 }.frame())
            assertEquals("$known", "Submit all answers?", p.question)
            assertTrue(p.ompAsk!!.onSubmit)
            assertEquals(listOf(OmpAsk.SUBMIT_LABEL, OmpAsk.CANCEL_LABEL), p.choices.map { it.label })
            assertEquals(if (known) scope.second[0] else "Colour themes plus…", p.ompAsk!!.answers[0])
        }
    }

    /** A question that is not whole in the box is not one to submit. */
    @Test fun onSubmitWithAQuestionCutOffNothingIsSubmitted() {
        learn()
        val p = card(sim(0, 1, height = 6).apply { at = 2 }.frame())
        assertTrue(p.choices.none { it.label == OmpAsk.SUBMIT_LABEL })
    }

    @Test fun anotherQuestionsFoldIsNotTaken() {
        learn()
        val other = OmpTwoSim(listOf("Stage 4 scope" to scope.second, id), mutableListOf(0, 0), lead, notes)
        assertTrue(card(other.frame()).choices.none { it.label == OmpAsk.SUBMIT_LABEL })
    }
}
