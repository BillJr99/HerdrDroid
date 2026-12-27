package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.19 (the user, 2026-12-17: "Question only rendered as text in chat view not as a card"). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class TextQuestion2219Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    /** A message that asks, and what each choice sends. */
    private val asks = mapOf(
        "The tests pass on 2.2.19. Want me to push it?" to listOf("Yes", "No"),
        "Done.\n\n**Should I open the pull request now?**" to listOf("Yes", "No"),
        "What I did:\n\n1. Fixed the parser\n2. Added a test\n\nShall I push it?" to listOf("Yes", "No"),
        "Which fix should I flash first?\n\n1. The **clock** fix\n2. The audio fix\n   It needs a reboot.\n3. Neither" to
            listOf("1. The clock fix", "2. The audio fix", "3. Neither"),
        "Two ways to do it:\n\nA) Keep the branch\nB) Start again\n\nWhich do you prefer?" to listOf("A. Keep the branch", "B. Start again"),
        "Pick one of these options:\n- Merge now\n- Wait for review" to listOf("Merge now", "Wait for review"),
        "It printed hi with no errors. What would you like to work on next?" to emptyList(),
        "Should I push now or wait for the review?" to listOf("Push now", "Wait for the review"),
    )
    /** 2.2.33: other ways to end by asking. */
    private val endsAsking = mapOf(
        "All set. Is it fine to start the paid run once the gate ends?" to listOf("Yes", "No"),
        "Once the paint is dry, should the second load come on Friday?" to listOf("Yes", "No"),
        "Do you approve the plan as it stands?" to listOf("Yes", "No"),
        "Should I push it? (yes/no)" to listOf("Yes", "No"),
        "Should I water the back beds, e.g. the roses and the beans?" to listOf("Yes", "No"),
        "Shall I go on? 🙂" to listOf("Yes", "No"),
        "Can you send the name of the plant?" to emptyList(),
        "What should the timer be set to?" to emptyList(),
        "How long should the pump run?" to emptyList(),
        "Is the gravel for the path or for the drive?" to emptyList(),
    )

    @Test fun everyMessageThatEndsByAskingGetsACard() {
        for ((message, sends) in endsAsking)
            assertEquals(message, sends, checkNotNull(TextQuestion.of("The plan is drawn.\n\n- One\n- Two\n\n$message")) { message }.choices.map { it.send })
        for (message in listOf("What went wrong?", "How come it stopped?", "Should I go on? The pump stopped, so I did."))
            assertNull(message, TextQuestion.of(message))
    }

    /** The end row of Claude's turn and its notices stand between the message and the box; none of them is its text. */
    @Test fun claudesOwnRowsUnderAMessageAreNotItsEnd() {
        val rule = "─".repeat(70)
        val asked = listOf("● The watering plan is written, and nothing has been tried with the pump", "  yet.", "",
            "  The bird bath still waits for you. Do you want to allow the", "  helper-that-counts-the-stones-along-the-north-path-of-the-garden to", "  run and tell only the number?", "")
        val under = listOf(emptyList(), listOf("✻ Baked for 46s"), listOf("✻ Worked for 1m 2s · done 3:05 AM · 4 shells still running"),
            listOf("✻ Baked for 1h 3m 46s", "                                ✔ Update installed · /restart to apply"), listOf("✻ Baked for 46s", "", "※ recap: the plan is written."))
        for (rows in under) for (eol in listOf("\n", "\r\n")) {
            val q = TextQuestion.onScreen((asked + rows + rule + "❯ " + rule + "  ⏵⏵ auto mode on").joinToString(eol), "claude")
            assertEquals("$rows", listOf("Yes", "No"), q?.choices?.map { it.send })
            assertTrue(q!!.question, q.question.startsWith("Do you want to allow the helper-that"))
        }
        // At work again, or answered: not asked any more.
        for (rows in listOf(listOf("✻ Ebbing… (43s · ↓ 6.4k tokens)"), listOf("✻ Baked for 46s", "", "❯ yes"), listOf("✻ Baked for 46s", "", "● Then I'll start.")))
            assertNull("$rows", TextQuestion.onScreen((asked + rows + "" + rule + "❯ " + rule + "  ⏵⏵ auto mode on").joinToString("\n"), "claude"))
    }

    private val silent = listOf(
        "The build is green.",
        "Why did it fail? The cache was stale.",
        "Why did the build fail?",
        "You asked \"Should I push it?\" and I did.",
        "The dialog said:\n\n> Want me to push it?",
        "The prompt is:\n\n```\nWant me to push it?\n```",
        "What changed?\n\n1. The parser\n2. The test",
        "Want me to push it? I went ahead, since you approved it earlier.",
    )

    @Test fun everyQuestionInAMessageGetsItsReplies() {
        for ((message, sends) in asks) {
            val q = TextQuestion.inLog(listOf(UserItem("u", "go"), TextItem("t", message)))
            assertEquals(message, sends, checkNotNull(q) { message }.choices.map { it.send })
        }
        for (message in silent) assertNull(message, TextQuestion.inLog(listOf(TextItem("t", message))))
    }

    /** hd236 B5: pi's own command echo, tool output or a working spinner line is never a question, whatever herdr's status says. */
    @Test fun aCommandEchoOrSpinnerLineIsNeverAQuestion() {
        val echo = "\$ cd /work && python3 - <<'EOF'\nimport re\nprint('ready?')\nEOF"
        assertNull(echo, TextQuestion.of(echo))
        assertNull(echo, TextQuestion.onScreen("  " + echo.replace("\n", "\n  ") + "\n", "pi"))
        assertNull(TextQuestion.of("Shall I wait?\n\n✳ Working… (12s)"))
        assertNull(TextQuestion.onScreen("  Shall I wait?\n\n  ✳ Working… (12s)\n", "pi"))
        assertNull(TextQuestion.of("● Ran ls\nfile1\nfile2"))
    }

    @Test fun anAnsweredQuestionOrOneFollowedByWorkIsNotAsked() {
        val ask = TextItem("t", asks.keys.first())
        assertNull(TextQuestion.inLog(listOf(ask, UserItem("u", "yes"))))
        assertNull(TextQuestion.inLog(listOf(ask, tool("Bash", ToolState.RUNNING))))
    }

    /** Agents without a log: the same messages read from their screen. */
    @Test fun theSameQuestionsAreReadFromEveryAgentsScreen() {
        val failures = mutableListOf<String>()
        var cells = 0
        for (agent in listOf("claude", "codex", "opencode", "pi", "omp", "grok", "copilot", "junie", "muse", "freehand", "kiro", "vibe", "agy"))
            for (message in listOf("The tests pass. Want me to push it?", "It printed hi with no errors. What would you like to work on next?")) {
                cells++
                val screen = "  I ran the tests.\n\n  $message\n"
                val q = TextQuestion.onScreen(screen, agent)
                if (q?.choices?.map { it.send } != TextQuestion.of(message)!!.choices.map { it.send }) failures += "$agent: $message: $q"
            }
        assertTrue("$cells cells\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun aDialogOpenInTheLogIsNeverTextOnly() {
        val open = listOf(TextItem("t", "Let me ask."), tool("AskUserQuestion", ToolState.RUNNING))
        for (status in listOf(Status.NEEDS_YOU, Status.WORKING, Status.UNKNOWN)) {
            assertTrue(TextQuestion.dialogOpenInLog(open, status))
            assertTrue(ChatFallback.shows(blocked = false, prompt = null, promptLike = true, armed = false))
        }
        assertFalse(TextQuestion.dialogOpenInLog(open, Status.IDLE))
        assertFalse(TextQuestion.dialogOpenInLog(listOf(tool("AskUserQuestion", ToolState.OK)), Status.NEEDS_YOU))
        assertFalse(TextQuestion.dialogOpenInLog(listOf(tool("Bash", ToolState.RUNNING)), Status.WORKING))
    }

    @Test fun tapsAndTextSendOrdinaryMessages() {
        val sent = mutableListOf<String>()
        val q = checkNotNull(TextQuestion.of("Which fix should I flash first?\n1. Clock\n2. Audio"))
        rule.setContent { TextQuestionCard(q, onSend = { sent += it }, onDismiss = { sent += "hidden" }) }
        rule.onNodeWithTag("text-question-choice-1").performClick()
        rule.onNodeWithTag("text-question-send").assertIsNotEnabled()
        rule.onNodeWithTag("text-question-text").performTextInput("both please")
        rule.onNodeWithTag("text-question-send").performClick()
        rule.onNodeWithTag("text-question-dismiss").performClick()
        rule.runOnIdle { assertEquals(listOf("2. Audio", "both please", "hidden"), sent) }
    }

    private fun tool(name: String, state: ToolState) =
        ToolItem(key = "k", id = "i", name = name, title = name, kind = "tool", input = "{}", diff = null, patch = null, out = null, state = state)
}
