package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.15 (the user: "That last question didn't render in chat view"): long Claude questions, from the two real asks of
 * that night (captures/hd2215-long, asklog/long-hermes47.json and long-preauth.json) and from a synthetic call of
 * several thousand characters with 2 to 4 questions, 4 options with long descriptions and multiSelect.
 */
class LongAsk2215Test {
    private fun alnum(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun bigAsk(questions: Int, multi: Boolean): String {
        val qs = JSONArray()
        repeat(questions) { n ->
            val text = (0 until 40).joinToString(" ") { "Finding $n.$it (see ! bash .../capture-backup.sh, \"quoted\", 30% done): it drops." } +
                " Which do you want for part $n?"
            val opts = JSONArray()
            repeat(4) { o -> opts.put(JSONObject().put("label", "Choice $n.$o" + if (o == 0) " (Recommended)" else "")
                .put("description", "Because " + "it matters, really. ".repeat(25))) }
            qs.put(JSONObject().put("header", "Part $n").put("question", text).put("multiSelect", multi).put("options", opts))
        }
        return JSONObject().put("questions", qs).toString()
    }

    @Test fun aLongLoggedCallParsesWhole() {
        for (n in 1..4) for (multi in listOf(false, true)) {
            val input = bigAsk(n, multi)
            assertTrue(input.length > 4000 * n)
            val ask = checkNotNull(LoggedAsk.parse(input)) { "$n/$multi" }
            assertEquals(n, ask.questions.size)
            ask.questions.forEach { q ->
                assertEquals(4, q.labels.size); assertEquals(multi, q.multi)
                assertTrue(q.question.endsWith("?")); assertTrue(q.descriptions.all { it.length > 400 })
            }
        }
    }

    @Test fun aLongCallInTheChatLogIsAnOpenQuestionWithEveryPartAndOption() {
        for (n in 1..4) {
            val input = bigAsk(n, n % 2 == 0)
            val tool = ToolItem("k$n", "ask-$n", "AskUserQuestion", "AskUserQuestion", "other", input, null, null, null, ToolState.RUNNING)
            val q = checkNotNull(QuestionLog.fromTool(tool))
            assertEquals(QState.OPEN, q.state)
            assertEquals(n, q.parts.size)
            q.parts.forEach { p -> assertEquals(4, p.options.size); assertTrue(p.question.length > 3000); assertTrue(p.descriptions.all { (it?.length ?: 0) > 400 }) }
        }
    }

    @Test fun aCallCutShortIsNotAQuestion() {
        // What the host reader did before 2.2.15 to any call over 4000 characters: the cut JSON is no question at all.
        val cut = bigAsk(2, false).take(4000) + "…"
        assertEquals(null, LoggedAsk.parse(cut))
        assertEquals(null, QuestionLog.fromTool(ToolItem("c", "c", "AskUserQuestion", "AskUserQuestion", "other", cut, null, null, null, ToolState.RUNNING)))
    }

    @Test fun theTwoRealLongAsksGiveTheirWholeAnswerableCardAtEverySize() = runBlocking {
        val caps = QuestionCaptures.all().filter { it.id.startsWith("captures/hd2215-long/claude/") }
        assertEquals(9, caps.size)
        for (c in caps) {
            val ask = checkNotNull(LoggedAsk.parse(c.ask)) { c.id }.questions.single()
            val card = checkNotNull(QuestionCaptures.card(c)) { c.id }
            assertFalse(c.id, card.terminalReview)
            assertEquals(c.id, alnum(ask.question), alnum(card.question))
            assertEquals(c.id, ask.labels, card.choices.map { it.label }.take(ask.labels.size))
            ask.descriptions.forEachIndexed { i, d -> assertEquals("${c.id} option $i", alnum(d), alnum(card.choices[i].description.orEmpty())) }
        }
    }

    @Test fun phoneWidthLabelsDoNotSwallowTheirDescription() = runBlocking {
        // At 44 columns the first option's description row used to be read as part of its label.
        val caps = QuestionCaptures.all().filter { it.id.endsWith("-44x21") && it.id.startsWith("captures/hd2215-long/") }
        assertEquals(2, caps.size)
        for (c in caps) {
            val p = checkNotNull(QuestionCaptures.card(c, useLog = false)) { c.id }
            p.choices.forEach { assertFalse("${c.id}: ${it.label}", it.label.contains("Hold the cutover") || it.label.contains("When the port is sealed")) }
        }
    }
}
