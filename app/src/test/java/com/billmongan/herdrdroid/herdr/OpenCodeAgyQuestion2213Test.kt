package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.QState
import com.billmongan.herdrdroid.transcript.QuestionLog
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13 (the user: "[an] OpenCode [pane] has a question and it says wait for a verified read of the terminal when I try
 * to arrow key. It also doesn't render in chat view"; "antigravity doesn't show blocked in herdrdroid when it has a
 * question and the question doesn't render in chat view"). Real screens from throwaway probe tabs (vanilla
 * OpenCode 2.4.3 and Antigravity CLI 1.5.22, 133 x 47, sanitized with same-length replacements):
 * screens/{opencode,agy}/captured-2.2.13-question/.
 */
class OpenCodeAgyQuestion2213Test {
    private fun screen(agent: String, name: String, ext: String = "visible.ansi") =
        checkNotNull(javaClass.getResource("/screens/$agent/captured-2.2.13-question/$name.$ext")).readText()
    private fun herdrStatus(agent: String, name: String) = screen(agent, name, "size").lines()[1].trim()
    private fun pane(agent: String, status: Status) = Pane("pane", "tab", "window", agent, status, "", "/work", terminalId = "terminal")

    private val labels = listOf("Stop and report (Recommended)", "Clean them up")
    private val question = "The release check found 3 stale branches on the build server. What should I do next?"

    @Test fun anUnknownOpenCodeFrameDoesNotTakePlainYesNoKeys() {
        val framed = "┃  Questions\n┃\n┃  Continue? (y/n)\n┃  ↑↓ select  enter confirm  esc dismiss"
        assertNull(detectPrompt(framed, true, "opencode"))
        assertEquals(listOf("y", "n"), detectPrompt("Continue? (y/n)", true, "opencode")?.choices?.map { it.keys })
    }

    @Test fun openCodeQuestionIsAnAnswerableCardWithDigitsAndItsOwnAnswerRow() {
        for (name in listOf("question", "question-down", "question-own")) {
            val p = checkNotNull(detectPrompt(screen("opencode", name), true, "opencode")).forCard()
            assertFalse(name, p.terminalReview)
            assertEquals(name, labels, p.choices.map(Choice::label))
            assertEquals(name, question, p.question.replace(Regex("\\s+"), " "))
            // A digit answers at once whatever has focus (the probe answered "Clean them up" with 2).
            assertEquals(name, listOf("1", "2"), p.choices.map(Choice::keys))
            assertTrue(name, p.numberKeys)
            assertEquals(name, "3", p.openCodeCustom)
            assertNotNull(name, p.openCodeQuestionFrame)
            assertNotNull(name, cardRegion(screen("opencode", name), p))
        }
    }

    @Test fun openCodeQuestionPlainReadIsTheSameCard() {
        val p = checkNotNull(detectPrompt(screen("opencode", "question", "visible.txt"), true, "opencode")).forCard()
        assertFalse(p.terminalReview)
        assertEquals(labels, p.choices.map(Choice::label))
    }

    @Test fun openCodeAnswerRowOpenForTypingIsNotOfferedDigits() {
        // The row just opened (empty): the app may type the answer into it. Text already in it: not empty, so not.
        assertEquals(question, openCodeQuestionEditing(screen("opencode", "question-own-typing"))?.replace(Regex("\\s+"), " "))
        assertNull(openCodeQuestionEditing(screen("opencode", "question-own-typed")))
        for (name in listOf("question-own-typing", "question-own-typed")) {
            val p = detectPrompt(screen("opencode", name), true, "opencode")?.forCard()
            assertTrue(name, p == null || p.choices.isEmpty())
        }
    }

    @Test fun openCodeAnsweredQuestionLeavesNoCard() {
        assertNull(detectPrompt(screen("opencode", "question-answered"), false, "opencode"))
    }

    @Test fun agyQuestionPickerIsAnArrowAnsweredCard() {
        for ((name, focused) in listOf("question" to "1", "question-down" to "2", "question-writein" to "3")) {
            val p = checkNotNull(detectPrompt(screen("agy", name), true, "agy")).forCard()
            assertFalse(name, p.terminalReview)
            assertEquals(name, 3, p.choices.size)
            assertTrue(name, p.choices[0].label.startsWith("Stop and report (Recommended)"))
            assertTrue(name, p.choices[2].label.startsWith("Write-in"))
            assertEquals(name, focused, p.selected)
            for (c in p.choices) assertNotNull("$name ${c.label}", menuKeys(p, c))
            assertEquals(name, listOf("enter"), menuKeys(p, p.choices[focused.toInt() - 1]))
        }
    }

    @Test fun agyWriteInBoxStillNeedsYouThoughHerdrSaysDone() {
        for (name in listOf("question-writein-open", "question-writein-typed")) {
            assertEquals(name, "done", herdrStatus("agy", name))
            val shown = markScreenNeedsYou(listOf(pane("agy", Status.DONE)), mapOf("pane" to screen("agy", name))).single()
            assertEquals(name, Status.NEEDS_YOU, shown.status)
            val p = checkNotNull(agySubagentQuestion(stripAnsi(screen("agy", name))))
            assertTrue(name, p.terminalReview)
            assertEquals(name, question, p.question)
        }
        // The answered screen is not a question.
        assertEquals(Status.DONE, markScreenNeedsYou(listOf(pane("agy", Status.DONE)), mapOf("pane" to screen("agy", "question-answered"))).single().status)
    }

    @Test fun openCodeQuestionToolIsAQuestionInTheChat() {
        val input = """{"questions":[{"question":"$question","header":"Next step","options":[{"label":"Stop and report (Recommended)","description":"Leave it."},{"label":"Clean them up","description":"Tag, then delete."}]}]}"""
        fun tool(state: ToolState, out: String?) = ToolItem(key = "k", id = "call_q", name = "question", title = "question", kind = "other",
            input = input, diff = null, patch = null, out = out, state = state)
        val open = checkNotNull(QuestionLog.fromTool(tool(ToolState.RUNNING, null)))
        assertEquals(QState.OPEN, open.state)
        assertEquals("OpenCode", open.agent)
        assertEquals(question, open.parts.single().question)
        assertEquals("Next step", open.parts.single().title)
        assertEquals(labels, open.parts.single().options)
        val answered = checkNotNull(QuestionLog.fromTool(tool(ToolState.OK,
            "User has answered your questions: \"$question\"=\"Clean them up\". You can now continue with the user's answers in mind.")))
        assertEquals(QState.ANSWERED, answered.state)
        assertEquals("Clean them up", answered.parts.single().answer)
        // Shown in place of the raw tool call.
        val chat = QuestionLog.withQuestions(listOf(tool(ToolState.OK, null)), emptyList())
        assertTrue(chat.none { it is ToolItem })
    }

    /** 2.2.13: agy's ask_question, as the transcript reader hands it over (AskUserQuestion shape), is a chat question with its answer. */
    @Test fun agyQuestionFromItsChatHistoryIsAQuestionInTheChat() {
        val input = """{"questions":[{"question":"$question","header":"","options":[{"label":"Stop and report (Recommended)","description":"Leave it."},{"label":"Clean them up","description":"Tag, then delete."}],"multiSelect":false}]}"""
        val call = ToolItem(key = "ag2.c0", id = "call_1", name = "AskUserQuestion", title = "AskUserQuestion", kind = "other",
            input = input, diff = null, patch = null, out = "User has answered your questions: \"$question\"=\"Clean them up\"", state = ToolState.OK)
        val q = checkNotNull(QuestionLog.fromTool(call))
        assertEquals(QState.ANSWERED, q.state)
        assertEquals(labels, q.parts.single().options)
        assertEquals("Clean them up", q.parts.single().answer)
        assertTrue(QuestionLog.withQuestions(listOf(call), emptyList()).none { it is ToolItem })
    }
}
