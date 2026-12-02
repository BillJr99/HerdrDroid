package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.json.JSONArray
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 2.2.13 (Bill, 2026-12-02: "Claude herdrdroid still doesn't parse some questions in chat view"). The 15 real
 * AskUserQuestion inputs the claude pane sent that day (claudecorpus-inputs/q6-recent-1202.json, sanitized with
 * same-length replacements) were replayed byte for byte in a probe tab on Claude Code 2.1.334; the screens are
 * claudecorpus/q6-recent-1202/qNN-wide.* (133 x 47, cancelled with Esc). Every one must parse in both places the
 * app shows a Claude question: the chat view (the log's tool input, [QuestionLog.fromTool]) and the live card
 * ([detectPrompt] on the screen), with every question's text, header and options whole.
 */
@RunWith(RobolectricTestRunner::class)
class QuestionParseMore2213Test {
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
