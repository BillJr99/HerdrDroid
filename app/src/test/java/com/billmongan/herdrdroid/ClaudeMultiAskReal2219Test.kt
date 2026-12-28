package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.claudeReviewAnswers
import com.billmongan.herdrdroid.herdr.claudeSubmitReceipt
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isClaudeTypeSomethingLabel
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 2.2.19 (the user, 2026-12-17): "The last multi question card didn't render fully in chat view and didn't respond to
 * arrow keys in terminal view and didn't show my answers in chat history afterward but I wanted everything. Please
 * fix in 2.2.19, really test and make robust". Cards hd2219-multi-ask-submit, hd2219-answer-highlight and
 * hd2219-multiselect-render.
 *
 * Every screen here was captured from Claude Code 2.1.351 asking the same shapes as the user's two menus (a 3-question
 * one whose last question is a multi-select, and a 4-question one whose last question is a multi-select left
 * unanswered), at 60 and 134 columns, at every step: single-select, the multi-select with its boxes, Next and
 * its write-in, a typed "Other" answer, the Submit review and the transcript after Submit. [ClaudeAskSim] models
 * that dialog; [rendererMatchesEveryCapture] proves its screens are the captured ones, and the random runs then
 * drive the app's parser and key relay through the whole dialog for many answer combinations.
 */
class ClaudeMultiAskReal2219Test {
    private fun raw(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2219/claude-ask/$name")?.readText()) { name }

    private fun questions(json: String): List<SimQ> {
        val a = JSONObject(raw(json)).getJSONArray("questions")
        return (0 until a.length()).map { i ->
            val q = a.getJSONObject(i)
            val o = q.getJSONArray("options")
            SimQ(q.getString("header"), q.getString("question"), q.getBoolean("multiSelect"),
                (0 until o.length()).map { o.getJSONObject(it).let { x -> x.getString("label") to x.getString("description") } })
        }
    }

    private val q3 by lazy { questions("q3.json") }
    private val q4 by lazy { questions("q4.json") }
    // Claude Code 2.1.352, 94 columns (hd2219-opencode-perm, the user: "and multi-question claude questions with a submit
    // card at the end, and cards with multiple choices to check off"): four questions, two of them multi-select.
    private val q6 by lazy { questions("q6.json") }

    private class Cap(val name: String, val qs: List<SimQ>, val width: Int, val keys: List<String>, val questionBar: Boolean = true)

    private val caps by lazy {
        val all3 = listOf("1", "1", "down", "space", "1", "3")
        val q4Other = listOf("down", "enter", "3")
        val q3bTyped = listOf("right", "right", "down", "down", "down", "down", "up", "Only phase one")
        listOf(
            Cap("q3-t1-60", q3, 60, emptyList()),
            Cap("q3-t1-down-60", q3, 60, listOf("down")),
            Cap("q3-t2-60", q3, 60, listOf("1")),
            Cap("q3-t3-60", q3, 60, listOf("1", "1")),
            Cap("q3-t3-down-60", q3, 60, listOf("1", "1", "down")),
            Cap("q3-t3-space2-60", q3, 60, listOf("1", "1", "down", "space")),
            Cap("q3-t3-digit1-60", q3, 60, listOf("1", "1", "down", "space", "1")),
            Cap("q3-t3-all-60", q3, 60, all3),
            Cap("q3-submit-60", q3, 60, all3 + "right"),
            Cap("q3-submit-134", q3, 134, all3 + "right"),
            Cap("q3-t3-all-134", q3, 134, all3 + listOf("right", "left")),
            Cap("q3-t3-all-60x21", q3, 60, all3 + listOf("right", "left")),
            Cap("q3-submit-60x21", q3, 60, all3 + listOf("right", "left", "right")),
            Cap("q4-t1-60", q4, 60, emptyList()),
            Cap("q4-t2-60", q4, 60, listOf("down", "enter")),
            Cap("q4-t2-other-60", q4, 60, q4Other),
            Cap("q4-t2-other-typed-60", q4, 60, q4Other + "Only s3 and s4"),
            Cap("q4-t3-60", q4, 60, q4Other + listOf("Only s3 and s4", "enter")),
            Cap("q4-t4-60", q4, 60, q4Other + listOf("Only s3 and s4", "enter", "1")),
            Cap("q4-submit-60", q4, 60, q4Other + listOf("Only s3 and s4", "enter", "1", "right")),
            Cap("q4-submit-134", q4, 134, q4Other + listOf("Only s3 and s4", "enter", "1", "right")),
            Cap("q3b-t1-134", q3, 134, emptyList()),
            Cap("q3b-t3-134", q3, 134, listOf("right", "right")),
            Cap("q3b-t3-unanswered-60", q3, 60, listOf("right", "right")),
            Cap("q3b-t3-next-60", q3, 60, listOf("right", "right", "down", "down", "down", "down")),
            Cap("q3b-t3-typefocus-60", q3, 60, listOf("right", "right", "down", "down", "down", "down", "up")),
            Cap("q3b-t3-typed-60", q3, 60, q3bTyped),
            Cap("q3b-t3-typed-next-60", q3, 60, q3bTyped + "down"),
            Cap("q3b-submit-60", q3, 60, q3bTyped + listOf("down", "enter")),
            Cap("q3b-submit-cancel-60", q3, 60, q3bTyped + listOf("down", "enter", "down")),
        ) + q6Caps
    }

    private val q6Caps by lazy {
        val t2 = listOf("down", "enter")
        val checked13 = t2 + listOf("space", "down", "down", "space")
        val t4 = checked13 + listOf("down", "down", "down", "enter", "enter")
        val t4checked13 = t4 + listOf("space", "down", "space", "down", "space", "up", "space")
        listOf(
            Cap("q6-t1-94", q6, 94, emptyList(), questionBar = false),
            Cap("q6-t1-down-94", q6, 94, listOf("down"), questionBar = false),
            Cap("q6-t2-94", q6, 94, t2, questionBar = false),
            Cap("q6-t2-space1-94", q6, 94, t2 + "space", questionBar = false),
            Cap("q6-t2-checked13-94", q6, 94, checked13, questionBar = false),
            Cap("q6-t2-next-94", q6, 94, checked13 + listOf("down", "down", "down"), questionBar = false),
            Cap("q6-t3-94", q6, 94, checked13 + listOf("down", "down", "down", "enter"), questionBar = false),
            Cap("q6-t4-94", q6, 94, t4, questionBar = false),
            Cap("q6-t4-checked12-94", q6, 94, t4 + listOf("space", "down", "space"), questionBar = false),
            Cap("q6-t4-checked13-94", q6, 94, t4checked13, questionBar = false),
            Cap("q6-submit-94", q6, 94, t4checked13 + listOf("down", "down", "down", "enter"), questionBar = false),
        )
    }

    private fun sim(c: Cap) = ClaudeAskSim(c.qs, c.width, c.questionBar).also { s -> c.keys.forEach(s::press) }

    /** The captured dialog: from the last full-width rule down to the last row with text, ends trimmed. */
    private fun capturedDialog(screen: String, width: Int): List<String> {
        val rows = stripAnsi(screen).lines().map { it.trimEnd() }
        val top = rows.indexOfLast { it == "─".repeat(width) }
        check(top >= 0) { "no dialog rule" }
        return rows.drop(top).dropLastWhile { it.isBlank() }
    }

    private fun card(screen: String, what: String): Prompt =
        checkNotNull(detectPrompt(screen, blocked = true, agent = "claude")) { "$what: no card\n$screen" }

    private fun bare(label: String) = label.replace(Regex("""^\[[ xX✓✔]]\s+"""), "").trim()
    private fun folded(s: String?) = s.orEmpty().replace(Regex("""\s+"""), " ").trim()
    /** The "Type something else" row: numbered right after the question's own options, whatever it holds now. */
    private fun isField(c: Choice, q: SimQ?) = q != null && c.keys == (q.options.size + 1).toString() ||
        bare(c.label).let { isClaudeTypeSomethingLabel(it) || it.startsWith("Type something") }

    @Test fun rendererMatchesEveryCapture() {
        for (c in caps) {
            val s = sim(c)
            assertEquals("${c.name}: the model's screen is the captured one",
                capturedDialog(raw("${c.name}.visible.txt"), c.width).joinToString("\n"),
                s.dialog(ansi = false).map { it.trimEnd() }.joinToString("\n"))
            // The styled capture marks the same current tab the model does.
            val styledBar = raw("${c.name}.visible.ansi").lines().filter { "\u001B[" in it && "Ask" in stripAnsi(it) || stripAnsi(it).trim() == "Submit" }
            assertTrue("${c.name}: reverse video on the current tab", styledBar.any { Regex("\u001B\\[(?:[0-9]+;)*7(?:;[0-9]+)*m").containsMatchIn(it) })
        }
    }

    /** Every captured step is a card in Chat: its tabs, current tab, question, options, descriptions and focus. */
    @Test fun everyCapturedStepIsAFullCard() {
        for (c in caps) for (ext in listOf("visible.txt", "visible.ansi")) {
            val what = "${c.name}.$ext"
            val s = sim(c)
            val p = card(raw("${c.name}.$ext"), what)
            assertTrue("$what claudeAsk", p.claudeAsk)
            assertFalse("$what is answerable in Chat, not Terminal only", p.terminalReview)
            assertTrue("$what has options", p.choices.isNotEmpty())
            val tabs = p.shownParts().tabs
            assertEquals("$what tabs", c.qs.map { it.header } + "Submit", tabs.map { it.title })
            assertEquals("$what answered tabs", c.qs.indices.map { s.answered(it) } + false, tabs.map { it.done })
            if (ext == "visible.ansi" || s.tab == c.qs.size) assertEquals("$what current tab", s.tab, tabs.indexOfFirst { it.current })
            if (s.tab == c.qs.size) {
                assertEquals("$what review choices", listOf("Submit answers", "Cancel"), p.choices.map { it.label })
                assertEquals("$what review focus", (s.focus + 1).toString(), p.selected)
                assertEquals("$what review rows", c.qs.mapIndexed { i, q -> "${q.header}: ${s.answer(i) ?: "Not answered"}" },
                    p.shownParts().details.map(::folded))
                continue
            }
            val q = c.qs[s.tab]
            assertEquals("$what question", folded(q.question), folded(p.question))
            assertEquals("$what multi", q.multi, p.multi)
            val rows = p.choices.filter { !isField(it, q) && it.label != "Chat about this" }
            assertEquals("$what options", q.labels, rows.map { bare(it.label) })
            assertEquals("$what descriptions", q.options.map { folded(it.second) }, rows.map { folded(it.description) })
            if (q.multi) {
                assertEquals("$what boxes", q.labels.map { it in s.checked[s.tab] }, rows.map { it.label.startsWith("[✔]") || it.label.startsWith("[x]") })
                assertEquals("$what Next", "Next", p.claudeCheckboxAction?.label)
            }
            val focused = when {
                q.multi && s.focus == q.options.size + 1 -> com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
                else -> (s.focus + 1).toString()
            }
            assertEquals("$what focus", focused, p.selected)
        }
    }

    /** The review's answers match the transcript Claude prints after Submit (the app's own receipt check). */
    @Test fun submitReviewMatchesTheReceiptAfterSubmit() {
        for ((review, after) in listOf("q3-submit-60" to "q3-after-60", "q3b-submit-60" to "q3b-after-60", "q4-submit-60" to "q4-after-60",
                "q6-submit-94" to "q6-after-94")) {
            val p = card(raw("$review.visible.txt"), review)
            assertNotNull("$review answers", claudeReviewAnswers(p))
            assertTrue("$review receipt", claudeSubmitReceipt(p, raw("$after.visible.txt")))
            assertFalse("$review receipt is not another dialog's", claudeSubmitReceipt(p, raw("q3b-after-60.visible.txt").takeIf { review != "q3b-submit-60" }
                ?: raw("q3-after-60.visible.txt")))
        }
    }

    /** Each card choice's keys, applied to the model from the captured state, do exactly what the choice says. */
    @Test fun everyChoiceOfEveryCapturedStepSendsKeysThatDoIt() {
        for (c in caps) {
            val p = card(raw("${c.name}.visible.ansi"), c.name)
            for (choice in p.answerRows()) {
                val s = sim(c)
                if (isField(choice, c.qs.getOrNull(s.tab)) || choice.label == "Chat about this") continue
                if (s.editing) continue
                val keys = checkNotNull(menuKeys(p, choice)) { "${c.name}: no keys for ${choice.label}" }
                keys.forEach(s::press)
                val before = sim(c)
                when {
                    before.tab == c.qs.size && choice.label == "Submit answers" ->
                        assertEquals("${c.name} submit", c.qs.indices.map { before.answer(it) }, s.submitted)
                    before.tab == c.qs.size -> assertTrue("${c.name} cancel", s.cancelled)
                    choice == p.claudeCheckboxAction -> assertEquals("${c.name} Next", before.tab + 1, s.tab)
                    c.qs[before.tab].multi -> {
                        val label = bare(choice.label)
                        assertEquals("${c.name} toggles $label", label !in before.checked[before.tab], label in s.checked[before.tab])
                        assertEquals("${c.name} toggles only $label", (before.checked[before.tab] - label).toSet(), (s.checked[before.tab] - label).toSet())
                    }
                    else -> {
                        assertEquals("${c.name} picks ${choice.label}", bare(choice.label), s.single[before.tab])
                        assertEquals("${c.name} moves on", before.tab + 1, s.tab)
                    }
                }
            }
        }
    }

    private sealed class Want {
        data class Pick(val label: String) : Want()
        data class Typed(val text: String) : Want()
        data class Boxes(val labels: List<String>) : Want()
    }

    /** Answer the whole dialog through the parser and the key relay only, as the Chat card does. */
    private fun answerThroughCards(s: ClaudeAskSim, wants: List<Want>, seed: String) {
        var steps = 0
        while (s.submitted == null) {
            check(steps++ < 80) { "$seed: no progress, keys ${s.log}" }
            val screen = s.screen()
            val p = card(screen, "$seed step $steps")
            assertFalse("$seed step $steps answerable", p.terminalReview)
            val tabs = p.shownParts().tabs
            assertEquals("$seed step $steps current tab\n$screen", s.tab, tabs.indexOfFirst { it.current })
            if (s.tab == s.qs.size) {
                menuKeys(p, p.choices.single { it.label == "Submit answers" })!!.forEach(s::press)
                continue
            }
            val q = s.qs[s.tab]
            val choices = p.answerRows()
            fun option(label: String) = choices.single { !isField(it, q) && bare(it.label) == label }
            when (val w = wants[s.tab]) {
                is Want.Pick -> menuKeys(p, option(w.label))!!.forEach(s::press)
                is Want.Typed -> {
                    if (!s.editing) checkNotNull(moveKeys(p, choices.single { isField(it, q) })) { "$seed: no keys to the field" }.forEach(s::press)
                    else { s.press(w.text); s.press("enter") }
                }
                is Want.Boxes -> {
                    val change = q.labels.firstOrNull { (it in w.labels) != (it in s.checked[s.tab]) }
                    val choice = change?.let(::option) ?: checkNotNull(p.claudeCheckboxAction) { "$seed: no Next" }
                    checkNotNull(menuKeys(p, choice)) { "$seed: no keys for ${choice.label}" }.forEach(s::press)
                }
            }
        }
    }

    /** Random dialogs (1 to 4 questions, any mix of single and multi-select, 2 to 4 options) answered every way. */
    @Test fun randomAnswersRelayExactlyThroughChatCards() {
        val rnd = Random(2219)
        val words = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet",
            "kilo", "lima", "mike", "november", "oscar", "papa", "quebec", "romeo")
        fun phrase(n: Int) = (1..n).joinToString(" ") { words[rnd.nextInt(words.size)] }.replaceFirstChar { it.uppercase() }
        repeat(150) { run ->
            val width = if (rnd.nextInt(3) == 0) 134 else 60
            val qs = (1..rnd.nextInt(1, 5)).map { i ->
                val labels = mutableListOf<String>()
                while (labels.size < rnd.nextInt(2, 5)) phrase(rnd.nextInt(1, 4)).let { if (it !in labels) labels += it }
                SimQ("Step $i" + if (rnd.nextBoolean()) " ${words[rnd.nextInt(words.size)]}" else "",
                    phrase(rnd.nextInt(4, 24)) + "?", rnd.nextInt(3) == 0,
                    labels.map { it to if (rnd.nextInt(4) == 0) "" else phrase(rnd.nextInt(3, 30)) + "." })
            }
            val wants = qs.map { q ->
                when {
                    q.multi -> Want.Boxes(q.labels.filter { rnd.nextBoolean() })
                    rnd.nextInt(5) == 0 -> Want.Typed("Typed " + phrase(rnd.nextInt(1, 5)).lowercase())
                    else -> Want.Pick(q.labels[rnd.nextInt(q.labels.size)])
                }
            }
            // Half the runs draw the question as Claude Code 2.1.352 does, with no bar before it.
            val s = ClaudeAskSim(qs, width, questionBar = run % 2 == 0)
            val seed = "run $run (${qs.size} questions, width $width)"
            answerThroughCards(s, wants, seed)
            val expected = wants.map { w ->
                when (w) {
                    is Want.Pick -> w.label
                    is Want.Typed -> w.text
                    // Boxes are ticked top to bottom, so Claude lists them in that order.
                    is Want.Boxes -> w.labels.joinToString(", ").ifEmpty { null }
                }
            }
            assertEquals("$seed answers", expected, s.submitted)
            // The history reads every answer back from Claude's log, and highlights each picked option.
            val input = JSONObject().put("questions", org.json.JSONArray(qs.map { q ->
                JSONObject().put("question", q.question).put("header", q.header).put("multiSelect", q.multi)
                    .put("options", org.json.JSONArray(q.options.map { (l, d) -> JSONObject().put("label", l).put("description", d) }))
            })).toString()
            val item = checkNotNull(com.billmongan.herdrdroid.transcript.QuestionLog.fromTool(
                com.billmongan.herdrdroid.transcript.ToolItem("t$run", "c$run", "AskUserQuestion", "AskUserQuestion", "other",
                    input, null, null, s.toolResult(), com.billmongan.herdrdroid.transcript.ToolState.OK)))
            assertEquals("$seed history answers", expected, item.parts.map { it.answer })
            item.parts.forEachIndexed { i, part ->
                val want = when (val w = wants[i]) { is Want.Pick -> setOf(w.label); is Want.Boxes -> w.labels.toSet(); is Want.Typed -> emptySet() }
                assertEquals("$seed highlighted options of step ${i + 1}", want, com.billmongan.herdrdroid.transcript.QuestionLog.picks(part))
            }
        }
    }

    /** Boxes ticked from the app's card are all recorded for the history, in order; a second tap unticks. */
    @Test fun boxesTickedFromTheAppAreAllRecorded() {
        val p = card(raw("q3-t3-60.visible.ansi"), "q3-t3-60")
        val box = { l: String -> p.choices.single { bare(it.label) == l }.label }
        var log = com.billmongan.herdrdroid.transcript.QuestionLog.seen(emptyList(), p, "Claude", null, 1L)
        for (l in listOf("Stage approvals follow-ups", "Start protect-tooling phase 1", "Stage rm-wrapper lane check"))
            log = com.billmongan.herdrdroid.transcript.QuestionLog.answered(log, p, box(l))
        fun tooling() = log.last().parts.single { it.title == "Tooling" }.answer
        assertEquals("Stage approvals follow-ups, Start protect-tooling phase 1, Stage rm-wrapper lane check", tooling())
        log = com.billmongan.herdrdroid.transcript.QuestionLog.answered(log, p, box("Start protect-tooling phase 1"))
        assertEquals("Stage approvals follow-ups, Stage rm-wrapper lane check", tooling())
    }

    /** The user's two menus, replayed: all three tooling boxes ticked, and the 4-question one with Q4 left empty. */
    @Test fun billsMenusReplayed() {
        val a = ClaudeAskSim(q3, 60)
        answerThroughCards(a, listOf(Want.Pick(q3[0].labels[0]), Want.Pick(q3[1].labels[0]), Want.Boxes(q3[2].labels)), "q3")
        assertEquals(listOf(q3[0].labels[0], q3[1].labels[0], q3[2].labels.joinToString(", ")), a.submitted)
        val b = ClaudeAskSim(q4, 60)
        answerThroughCards(b, listOf(Want.Pick(q4[0].labels[1]), Want.Typed("Only s3 and s4"), Want.Pick(q4[2].labels[0]), Want.Boxes(emptyList())), "q4")
        assertEquals(listOf(q4[0].labels[1], "Only s3 and s4", q4[2].labels[0], null), b.submitted)
    }

    /** The 2.1.352 dialog answered from cards: two boxes on each multi-select, one unticked again, then Submit. */
    @Test fun fourQuestionsWithTwoMultiSelectsReplayed() {
        val s = ClaudeAskSim(q6, 94, questionBar = false)
        answerThroughCards(s, listOf(Want.Pick("Build host B"), Want.Boxes(listOf("Unit tests", "UI tests")), Want.Pick("Now (Recommended)"),
            Want.Boxes(listOf("The author", "The release owner"))), "q6")
        assertEquals(listOf("Build host B", "Unit tests, UI tests", "Now (Recommended)", "The author, The release owner"), s.submitted)
        // The review screen Claude drew shows the same answers the cards gave.
        val review = card(raw("q6-submit-94.visible.ansi"), "q6-submit-94")
        assertEquals(listOf("Host: Build host B", "Checks: Unit tests, UI tests", "Start: Now (Recommended)", "Notify: The author, The release owner"),
            review.shownParts().details.map(::folded))
    }
}
