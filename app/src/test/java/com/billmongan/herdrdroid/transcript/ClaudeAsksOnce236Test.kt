package com.billmongan.herdrdroid.transcript

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.3.6 (the user: a Claude chat "shows questions and answers twice"): nine questions from one real chat, every word
 * replaced by made-up letters of the same length. Each goes the app's own way: its screen is read as a card, the card
 * is recorded, the answer is noted, and the log's call arrives. It must end as one row with one answer.
 */
class ClaudeAsksOnce236Test {
    private val t0 = 1_800_000_000_000L
    private fun res(name: String) = checkNotNull(javaClass.getResource("/captures/hd236-claude-dupes/$name")).readText()
    private val asks = JSONArray(res("asks.json")).let { a -> (0 until a.length()).map(a::getJSONObject) }

    private fun wrap(s: String, w: Int): List<String> {
        val out = mutableListOf<String>()
        var row = ""
        for (word in s.split(" ")) {
            if (row.isNotEmpty() && row.length + 1 + word.length > w) { out += row; row = word } else row = if (row.isEmpty()) word else "$row $word"
        }
        return out + row
    }

    /** Claude Code 2.1.358's one-question dialog, simulated from ask-last.ansi. */
    private fun screen(ask: JSONObject, width: Int = 94): String {
        val rows = mutableListOf("● Bonu te rila.", "", "─".repeat(width), "  Ask · " + ask.getString("header"), "")
        wrap(ask.getString("question"), width - 6).forEach { rows += "  │ $it" }
        val options = ask.getJSONArray("options")
        for (i in 0 until options.length()) {
            val o = options.getJSONObject(i)
            rows += (if (i == 0) "  ❯ " else "    ") + "${i + 1}. " + o.getString("label")
            wrap(o.getString("description"), width - 8).forEach { rows += "       $it" }
        }
        rows += "    ${options.length() + 1}. Type something else"
        rows += ""
        rows += "  ↑/↓ to navigate · enter to select · esc to cancel"
        return rows.joinToString("\n")
    }

    private fun items(ask: JSONObject, n: Int, answered: Boolean): List<Item> {
        val input = JSONObject().put("questions", JSONArray().put(JSONObject(ask.toString()).apply { remove("answer") }))
        val out = "Your questions have been answered: \"${ask.getString("question")}\"=\"${ask.getString("answer")}\". You can now continue with these answers in mind."
        val call = checkNotNull(Transcript.toItem(JSONObject().put("k", "a$n").put("t", "tool").put("id", "i$n").put("name", "AskUserQuestion")
            .put("state", "run").put("title", "AskUserQuestion").put("kind", "other").put("input", input.toString()).put("ts", t0 + n * 60_000L))) as ToolItem
        return listOf(if (answered) call.copy(out = out, state = ToolState.OK) else call)
    }

    private fun lifecycle(ask: JSONObject, n: Int, p: Prompt, before: List<QuestionItem>): List<QuestionItem> {
        val at = t0 + n * 60_000L
        var log = QuestionLog.seen(before, p, "claude", "m$n", at + 1_000)
        log = QuestionLog.seen(log, p, "claude", "a$n", at + 3_000)
        log = QuestionLog.answered(log, p, ask.getString("answer"))
        // A late read of the old screen, after the answer and after the log's newest item changed.
        log = QuestionLog.seen(log, p, "claude", "r$n", at + 5_000)
        return QuestionLog.gone(log, working = true, at + 6_000)
    }

    @Test fun theRealScreenOfTheLastQuestionIsOneRow() {
        val p = checkNotNull(detectPrompt(res("ask-last.ansi"), true, "claude"))
        val ask = asks.last()
        val log = lifecycle(ask, 0, p, emptyList())
        assertEquals("records " + log.map { it.parts }, 1, log.size)
        val shown = QuestionLog.withQuestions(items(ask, 0, true), log, mapOf("a0" to t0))
        assertEquals("rows " + shown, 1, shown.size)
    }

    @Test fun everySingleChoiceQuestionIsOneRowAtEachWidth() {
        val wrong = mutableListOf<String>()
        for (width in listOf(60, 80, 94, 133)) asks.forEachIndexed { n, ask ->
            if (ask.getBoolean("multiSelect")) return@forEachIndexed
            val p = detectPrompt(screen(ask, width), true, "claude")
            if (p == null || p.choices.isEmpty()) { wrong += "$width/$n no card"; return@forEachIndexed }
            val log = lifecycle(ask, n, p, emptyList())
            for (done in listOf(false, true)) {
                val rows = QuestionLog.withQuestions(items(ask, n, done), log, mapOf("a$n" to t0 + n * 60_000L))
                if (rows.size != 1) wrong += "$width/$n done=$done rows=${rows.size} records=${log.size} q=${log.map { it.parts.map { q -> q.question.take(60) to q.options } }}"
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test fun theWholeChatHasEachQuestionOnce() {
        var log = emptyList<QuestionItem>()
        val all = mutableListOf<Item>()
        val times = HashMap<String, Long>()
        asks.forEachIndexed { n, ask ->
            if (!ask.getBoolean("multiSelect")) log = lifecycle(ask, n, checkNotNull(detectPrompt(screen(ask), true, "claude")), log)
            all += items(ask, n, true)
            times["a$n"] = t0 + n * 60_000L
        }
        val rows = QuestionLog.withQuestions(all, log, times)
        assertEquals("" + rows.map { it.key }, asks.size, rows.size)
    }

    /** The checkbox card, ticked and typed into: one record and one row, whatever is ticked. */
    @Test fun theCheckboxQuestionIsOneRowWhateverIsTickedOrTyped() {
        val ask = asks.single { it.getBoolean("multiSelect") }
        val labels = ask.getJSONArray("options").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("label") } }
        fun card(ticks: Set<Int>, typed: String?) = Prompt(ask.getString("question"),
            (labels.mapIndexed { i, l -> (if (i in ticks) "[✔] " else "[ ] ") + l } + (typed?.let { "[✔] $it" } ?: "[ ] Type something else"))
                .mapIndexed { i, l -> Choice(l, "${i + 1}", false) },
            selected = "1", multi = true, claudeAsk = true, claudeCheckboxAction = Choice("Submit", "submit", false))
        val cards = listOf(card(emptySet(), null), card(setOf(0), null), card(setOf(0, 2), null), card(setOf(0, 2), "Bonu te rila"))
        cards.forEach { last ->
            var log = emptyList<QuestionItem>()
            cards.takeWhile { it != last }.plus(last).forEachIndexed { i, c -> log = QuestionLog.seen(log, c, "claude", "m0", t0 + 1_000 + i) }
            assertEquals("records " + log.map { it.sig }, 1, log.size)
            log = QuestionLog.gone(log, working = true, t0 + 9_000)
            val rows = QuestionLog.withQuestions(items(ask, 0, true), log, mapOf("a0" to t0))
            assertEquals("rows " + rows, 1, rows.size)
        }
    }

    @Test fun anotherQuestionWithTheSameWordsAndOneMoreOptionStaysApart() {
        val ask = asks.first()
        val more = JSONObject(ask.toString()).apply { getJSONArray("options").put(JSONObject().put("label", "Rovu").put("description", "Tebo.")) }
        val log = lifecycle(more, 0, checkNotNull(detectPrompt(screen(more), true, "claude")), emptyList())
        assertEquals(2, QuestionLog.withQuestions(items(ask, 0, true), log, mapOf("a0" to t0)).size)
    }
}
