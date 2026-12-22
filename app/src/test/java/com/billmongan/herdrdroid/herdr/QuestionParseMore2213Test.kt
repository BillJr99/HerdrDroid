package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.transcript.QPart
import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionItem
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 2.2.13 (the user, 2026-12-02: "Claude herdrdroid still doesn't parse some questions in chat view"). The 15 real
 * AskUserQuestion inputs the claude pane sent that day (claudecorpus-inputs/q6-recent-1202.json, sanitized with
 * same-length replacements) were replayed byte for byte in a probe tab on Claude Code 2.1.334; the screens are
 * claudecorpus/q6-recent-1202/qNN-wide.* (133 x 47, cancelled with Esc). Every one must parse in both places the
 * app shows a Claude question: the chat view (the log's tool input, [QuestionLog.fromTool]) and the live card
 * ([detectPrompt] on the screen), with every question's text, header and options whole.
 */
@RunWith(RobolectricTestRunner::class)
class QuestionParseMore2213Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val inputs = JSONArray(checkNotNull(javaClass.getResource("/claudecorpus-inputs/q6-recent-1202.json")).readText())
    private val root = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())
    private fun norm(s: String?) = (s ?: "").replace(Regex("\\s+"), " ").trim()

    @Test fun chatViewParsesEveryQuestionWhole() {
        val bad = mutableListOf<String>()
        for (i in 0 until inputs.length()) {
            val input = inputs.getJSONObject(i)
            val tool = ToolItem(key = "k$i", id = "ask-$i", name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
                input = input.toString(), diff = null, patch = null, out = null, state = ToolState.RUNNING)
            val q = QuestionLog.fromTool(tool)
            if (q == null) { bad += "q$i: no question item"; continue }
            val qs = input.getJSONArray("questions")
            if (q.parts.size != qs.length()) { bad += "q$i: ${q.parts.size} parts != ${qs.length()}"; continue }
            for (j in 0 until qs.length()) {
                val src = qs.getJSONObject(j)
                val p = q.parts[j]
                val opts = src.getJSONArray("options").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("label") } }
                if (p.question != src.getString("question")) bad += "q$i.$j: question text changed"
                if (p.title != src.getString("header")) bad += "q$i.$j: header '${p.title}'"
                if (p.options != opts) bad += "q$i.$j: options ${p.options} != $opts"
            }
        }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }

    /**
     * The chat view: the card the app saw on screen ([QuestionLog.seen]) and the log's tool call must become one
     * question item ([QuestionLog.withQuestions]), not two, and keep the log's whole text.
     */
    @Test fun chatViewMergesTheSeenCardWithTheLogQuestion() {
        val bad = mutableListOf<String>()
        for (i in 0 until inputs.length()) {
            val base = File(root, "q6-recent-1202/q%02d-wide".format(i)).path
            val card = detectPrompt(File("$base.visible.ansi").readText(), true, "claude")?.forCard()
            if (card == null) { bad += "q$i: no card"; continue }
            val seen = QuestionLog.seen(emptyList(), card, "claude", null, now = 1_000L)
            val tool = ToolItem(key = "k$i", id = "ask-$i", name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
                input = inputs.getJSONObject(i).toString(), diff = null, patch = null, out = null, state = ToolState.RUNNING)
            val chat = QuestionLog.withQuestions(listOf(tool), seen)
            val qs = chat.filterIsInstance<QuestionItem>()
            val tools = chat.count { it is ToolItem }
            when {
                qs.size != 1 -> bad += "q$i: ${qs.size} question items in the chat (seen card not merged with the log question)"
                qs.single().parts.size != inputs.getJSONObject(i).getJSONArray("questions").length() -> bad += "q$i: ${qs.single().parts.size} parts"
            }
            if (tools != 0) bad += "q$i: the raw tool call is shown too"
        }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }

    /** The looser 2.2.13 match still keeps different questions apart. */
    @Test fun differentQuestionsStayApart() {
        fun item(vararg parts: QPart) = QuestionItem(key = "x", parts = parts.toList())
        // Same step titles, a step whose text differs on both sides.
        assertFalse(QuestionLog.sameQuestion(
            item(QPart("Backup", "Copy the backup to the share?"), QPart("Guide", "")),
            item(QPart("Backup", "Delete the backup now?"), QPart("Guide", "Keep the guide?"))))
        // A short text that is only the start of the other's first line is not the same question.
        assertFalse(QuestionLog.sameQuestion(item(QPart(question = "Deploy")), item(QPart(question = "Deploy the site now?\n\nDetails."))))
        // Same first line, both sides whole and different: two questions.
        assertFalse(QuestionLog.sameQuestion(
            item(QPart(question = "Run it?\n\nCommand A.")), item(QPart(question = "Run it?\n\nCommand B."))))
        // A short heading alone ("Run it?") is generic: without options on both sides it never joins (codex review 7e0d3ba9).
        assertFalse(QuestionLog.sameQuestion(item(QPart(question = "Run it?")), item(QPart(question = "Run it?\n\nCommand A."))))
        // The same short heading with the same options is the same question.
        assertTrue(QuestionLog.sameQuestion(item(QPart(question = "Run it?", options = listOf("Yes", "No", "Type something."))),
            item(QPart(question = "Run it?\n\nCommand A.", options = listOf("Yes", "No")))))
        // The same short heading with different options is not.
        assertFalse(QuestionLog.sameQuestion(item(QPart(question = "Run it?", options = listOf("Yes", "No"))),
            item(QPart(question = "Run it?\n\nCommand A.", options = listOf("Run", "Skip")))))
    }

    /**
     * Codex review 7e0d3ba9: two calls competing for one partial record. Two calls open with the same short heading
     * and the same options; the app saw one card, answered. Neither call may take that answer, since the record could
     * be either. Each call keeps its own text and no answer; the record stays as its own item.
     */
    @Test fun anAmbiguousSeenCardIsNotMergedIntoEitherCall() {
        fun call(key: String, body: String) = ToolItem(key = key, id = key, name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
            input = """{"questions":[{"question":"$body","header":"Run","options":[{"label":"Yes","description":""},{"label":"No","description":""}]}]}""",
            diff = null, patch = null, out = null, state = ToolState.OK)
        val a = call("a", "Run it?\\n\\nCommand A.")
        val b = call("b", "Run it?\\n\\nCommand B.")
        val seen = QuestionItem(key = "q:1", parts = listOf(QPart(question = "Run it?", options = listOf("Yes", "No", "Type something."), answer = "Yes")),
            state = QState.ANSWERED, at = 1L)
        val chat = QuestionLog.withQuestions(listOf(a, b), listOf(seen))
        val asked = chat.filterIsInstance<QuestionItem>()
        assertEquals(3, asked.size)
        val fromCalls = asked.filter { it.key.startsWith("ask:") }
        assertEquals(2, fromCalls.size)
        assertTrue(fromCalls.all { it.parts.single().answer == null })
        assertEquals("Yes", asked.single { it.key == "q:1" }.parts.single().answer)
    }

    /**
     * Codex rereview 2f3312e9, its exact case: call A asks the whole text "Run it?" with Yes/No; call B asks "Run it?"
     * then "Command B." with Run/Skip. The card seen for B has "Run it?", Run/Skip and the answer Skip. The same text is
     * not enough: its options are B's, so B takes the answer and A gets none.
     */
    @Test fun aCardWithTheSameTextButAnotherCallsOptionsGoesToThatCall() {
        fun call(key: String, body: String, labels: List<String>) = ToolItem(key = key, id = key, name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
            input = """{"questions":[{"question":"$body","header":"Run","options":[${labels.joinToString(",") { """{"label":"$it","description":""}""" }}]}]}""",
            diff = null, patch = null, out = null, state = ToolState.OK)
        val a = call("a", "Run it?", listOf("Yes", "No"))
        val b = call("b", "Run it?\\n\\nCommand B.", listOf("Run", "Skip"))
        val seen = QuestionItem(key = "q:1", parts = listOf(QPart(question = "Run it?", options = listOf("Run", "Skip", "Type something."), answer = "Skip")),
            state = QState.ANSWERED, at = 1L)
        assertFalse(QuestionLog.exactQuestion(QuestionLog.fromTool(a)!!, seen))
        val asked = QuestionLog.withQuestions(listOf(a, b), listOf(seen)).filterIsInstance<QuestionItem>()
        assertEquals(2, asked.size)
        assertEquals(null, asked.single { it.key == "ask:a" }.parts.single().answer)
        assertEquals("Skip", asked.single { it.key == "ask:b" }.parts.single().answer)
    }

    /** Codex rereview 1e499d33: options compare exactly, never by prefix. */
    private fun askCall(key: String, body: String, opts: List<Pair<String, String>>) = ToolItem(key = key, id = key, name = "AskUserQuestion",
        title = "AskUserQuestion", kind = "other",
        input = """{"questions":[{"question":"$body","header":"Run","options":[${opts.joinToString(",") { """{"label":"${it.first}","description":"${it.second}"}""" }}]}]}""",
        diff = null, patch = null, out = null, state = ToolState.OK)
    private fun seenCard(text: String, rows: List<String>, answer: String) =
        QuestionItem(key = "q:1", parts = listOf(QPart(question = text, options = rows + "Type something.", answer = answer)), state = QState.ANSWERED, at = 1L)

    /** "Run"/"Skip" is not "Runner"/"Skipper": the card for B (Runner/Skipper) never goes to A (Run/Skip) with the same text. */
    @Test fun optionLabelsThatOnlyShareAPrefixAreDifferentOptions() {
        val a = askCall("a", "Run it?", listOf("Run" to "", "Skip" to ""))
        val b = askCall("b", "Run it?\\n\\nCommand B.", listOf("Runner" to "", "Skipper" to ""))
        val seen = seenCard("Run it?", listOf("Runner", "Skipper"), "Skipper")
        assertFalse(QuestionLog.exactQuestion(QuestionLog.fromTool(a)!!, seen))
        val asked = QuestionLog.withQuestions(listOf(a, b), listOf(seen)).filterIsInstance<QuestionItem>()
        assertEquals(2, asked.size)
        assertEquals(null, asked.single { it.key == "ask:a" }.parts.single().answer)
        assertEquals("Skipper", asked.single { it.key == "ask:b" }.parts.single().answer)
    }

    /** "Run"/"Run once" is the same as "Run"/"Run once": one label the start of another is no obstacle. */
    @Test fun identicalOptionsWhereOneLabelStartsAnotherStillMatch() {
        val a = askCall("a", "Run it?", listOf("Run" to "", "Run once" to ""))
        val seen = seenCard("Run it?", listOf("Run", "Run once"), "Run once")
        assertTrue(QuestionLog.exactQuestion(QuestionLog.fromTool(a)!!, seen))
        val asked = QuestionLog.withQuestions(listOf(a), listOf(seen)).filterIsInstance<QuestionItem>()
        assertEquals("Run once", asked.single().parts.single().answer)
    }

    @Test fun aRealLabelCannotAlsoMatchAnotherOptionsDescription() {
        val call = askCall("a", "Run it?", listOf("Run once" to "", "Run" to "once", "Skip" to ""))
        val seen = seenCard("Run it?", listOf("Run once", "Run", "Skip"), "Skip")
        val result = QuestionLog.withQuestions(listOf(call), listOf(seen)).filterIsInstance<QuestionItem>()
        assertEquals("Skip", result.single { it.key == "ask:a" }.parts.single().answer)
        assertEquals(1, result.size)
    }

    @Test fun runOnceAndSkipCannotResolveTwoExactCalls() {
        val alias = askCall("a", "Run it?", listOf("Run" to "once", "Skip" to ""))
        val literal = askCall("b", "Run it?", listOf("Run once" to "", "Skip" to ""))
        val seen = seenCard("Run it?", listOf("Run once", "Skip"), "Skip")
        for (calls in listOf(listOf(alias, literal), listOf(literal, alias))) {
            val result = QuestionLog.withQuestions(calls, listOf(seen)).filterIsInstance<QuestionItem>()
            assertEquals(3, result.size)
            assertEquals("Skip", result.single { it.key == seen.key }.parts.single().answer)
            assertTrue(result.filter { it.key != seen.key }.all { it.parts.single().answer == null })
        }
    }

    @Test fun exactAliasAndPartialLiteralLeaveTheAnswerUnassigned() {
        val alias = askCall("a", "Run it?", listOf("Run" to "once", "Skip" to ""))
        val literal = askCall("b", "Run it?\\n\\nCommand B.", listOf("Run once" to "", "Skip" to ""))
        val seen = seenCard("Run it?", listOf("Run once", "Skip"), "Skip")
        for (calls in listOf(listOf(alias, literal), listOf(literal, alias))) {
            val result = QuestionLog.withQuestions(calls, listOf(seen)).filterIsInstance<QuestionItem>()
            assertEquals(3, result.size)
            assertEquals("Skip", result.single { it.key == seen.key }.parts.single().answer)
            assertTrue(result.filter { it.key != seen.key }.all { it.parts.single().answer == null })
        }
    }

    @Test fun unresolvedExactCallStillCompetesForAnotherSavedAnswer() {
        val a = askCall("a", "Prompt context.\\n\\nRun it?", listOf("Run" to "once", "Skip" to ""))
        val b = askCall("b", "Prompt context. Run it?\\n\\nMore B.", listOf("Run once" to "", "Skip" to ""))
        val c = askCall("c", "Run it? Command C.", listOf("Run" to "", "Skip" to ""))
        val first = seenCard("Run it?", listOf("Run", "Skip"), "Run")
        val second = seenCard("Prompt context. Run it?", listOf("Run once", "Skip"), "Skip").copy(key = "q:2")
        for (records in listOf(listOf(first, second), listOf(second, first))) {
            val result = QuestionLog.withQuestions(listOf(a, b, c), records).filterIsInstance<QuestionItem>()
            assertEquals(mapOf("ask:a" to null, "ask:b" to null, "ask:c" to null, "q:1" to "Run", "q:2" to "Skip"),
                result.associate { it.key to it.parts.single().answer })
        }
    }

    /** A screen row is the label followed by its own description from the tool call: matched exactly, not by prefix. */
    @Test fun aScreenRowWithItsDescriptionMatchesItsOptionExactly() {
        val a = askCall("a", "Which database?", listOf("SQLite" to "file", "Postgres" to "server"))
        val tool = QuestionLog.fromTool(a)!!
        assertEquals(listOf("file", "server"), tool.parts.single().descriptions)
        assertTrue(QuestionLog.exactQuestion(tool, seenCard("Which database?", listOf("SQLite file", "Postgres server"), "SQLite")))
        // Another description is another option.
        assertFalse(QuestionLog.exactQuestion(tool, seenCard("Which database?", listOf("SQLite memory", "Postgres server"), "SQLite")))
        // A longer label that starts with this one is another option.
        assertFalse(QuestionLog.exactQuestion(tool, seenCard("Which database?", listOf("SQLite3", "Postgres"), "SQLite3")))
    }

    /** The single matching call takes the seen card's answer (the regular case, still merged). */
    @Test fun aUniqueSeenCardKeepsItsAnswerWithItsCall() {
        fun call(key: String, body: String, labels: List<String>) = ToolItem(key = key, id = key, name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
            input = """{"questions":[{"question":"$body","header":"Run","options":[${labels.joinToString(",") { """{"label":"$it","description":""}""" }}]}]}""",
            diff = null, patch = null, out = null, state = ToolState.OK)
        val a = call("a", "Run it?\\n\\nCommand A.", listOf("Yes", "No"))
        val b = call("b", "Run it?\\n\\nCommand B.", listOf("Run", "Skip"))
        val seen = QuestionItem(key = "q:1", parts = listOf(QPart(question = "Run it?", options = listOf("Run", "Skip", "Type something."), answer = "Skip")),
            state = QState.ANSWERED, at = 1L)
        val asked = QuestionLog.withQuestions(listOf(a, b), listOf(seen)).filterIsInstance<QuestionItem>()
        assertEquals(2, asked.size)
        assertEquals(null, asked.single { it.key == "ask:a" }.parts.single().answer)
        assertEquals("Skip", asked.single { it.key == "ask:b" }.parts.single().answer)
    }

    @Test fun liveCardKeepsTheWholeFirstQuestion() {
        val bad = mutableListOf<String>()
        for (i in 0 until inputs.length()) {
            val base = File(root, "q6-recent-1202/q%02d-wide".format(i)).path
            val screen = File("$base.visible.ansi").readText()
            val c = detectPrompt(screen, true, "claude")?.forCard()
            if (c == null || c.terminalReview || c.choices.isEmpty()) { bad += "q$i: no answerable card"; continue }
            val want = norm(inputs.getJSONObject(i).getJSONArray("questions").getJSONObject(0).getString("question"))
            val shown = norm((listOf(c.question) + c.shownParts().blocks.map { it.text }).joinToString(" "))
            // The card may split the question into blocks, so compare its words in order, not its spacing.
            val words = want.split(' ').filter { it.isNotEmpty() }
            var at = 0
            val missing = words.firstOrNull { w -> val k = shown.indexOf(w, at); if (k < 0) true else { at = k + w.length; false } }
            if (missing != null) bad += "q$i: question text lost at '$missing'"
        }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }
}
