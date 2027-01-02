package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QTab
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UNANSWERED_SUBMIT_REASON
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.16 ADD10: multi-question Back/Next/Go-to-unanswered controls, Questions pills, and single-question Passage 2 cards. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class MultiQuestionBacktrack2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun twoQuestionScreen(tabIndex: Int, q1Done: Boolean, q2Done: Boolean, clippedSubmit: Boolean = false): String {
        fun pill(title: String, done: Boolean, active: Boolean, submit: Boolean = false): String {
            val mark = when {
                submit -> "✔"
                done -> "☒"
                else -> "☐"
            }
            val label = "$mark $title"
            return if (active) "\u001B[38;2;0;0;0m\u001B[48;2;177;185;249m $label \u001B[0m" else label
        }

        val tabs = "\u001B[0m←  ${pill("Storage", q1Done, tabIndex == 0)}  " +
            "${pill("Rollout", q2Done, tabIndex == 1)}  " +
            "${pill("Submit", false, tabIndex == 2, submit = true)}  →"

        val rule = "─".repeat(60)
        return when (tabIndex) {
            1 -> listOf(
                rule,
                tabs,
                "",
                "How should the rollout run?",
                "",
                "❯ 1. Staged",
                "     Canary first then full fleet",
                "  2. All at once",
                "     Single batch across all hosts",
                "  3. Type something.",
                "──────────────────────────────",
                "  4. Chat about this",
                "",
                "Enter to select · ↑/↓ to navigate · Esc to cancel",
            ).joinToString("\n")

            else -> buildList {
                if (!clippedSubmit) {
                    add(rule)
                    add(tabs)
                    add("")
                    add("Review your answers")
                    add("")
                } else {
                    add(" ● Storage")
                    add("   → SQLite")
                }
                if (!(q1Done && q2Done)) add("⚠ Some questions are unanswered")
                if (!clippedSubmit) {
                    add("")
                    add("Ready to submit your answers?")
                    add("")
                } else {
                    add("↑ 2 more lines")
                }
                add("❯ 1. Submit answers")
                add("  2. Cancel")
            }.joinToString("\n")
        }
    }

    @Test fun unansweredSubmitShowsBlockedSubmitAndBacktrackButtons() {
        val raw = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false)
        val prompt = checkNotNull(detectPrompt(stripAnsi(raw), blocked = true, agent = "claude"))
        val stepped = mutableListOf<Pair<Int, String>>()

        rule.setContent {
            PromptCard(
                prompt,
                agent = "Claude",
                onChoice = {},
                onKey = {},
                onTypeAnswer = {},
                onStep = { i, t -> stepped += i to t.title },
            )
        }

        rule.onNodeWithTag("choice-blocked").assertIsDisplayed()
        rule.onNodeWithText("Submit answers").assertIsDisplayed()
        rule.onNodeWithText(UNANSWERED_SUBMIT_REASON).assertIsDisplayed()
        // Cancel (non-primary) or nothing is focused; Submit answers must never render as choice-label-focused.
        rule.onAllNodesWithTag("choice-label-focused").assertCountEquals(0)

        rule.onNodeWithTag("card-goto-unanswered").performClick()
        rule.onNodeWithTag("card-step-back").performClick()
        assertEquals(listOf(1 to "Rollout", 1 to "Rollout"), stepped)
    }

    @Test fun q2CardBackAndNextStepBetweenQuestionsAndSubmit() {
        val raw = twoQuestionScreen(tabIndex = 1, q1Done = true, q2Done = false)
        val prompt = checkNotNull(detectPrompt(stripAnsi(raw), blocked = true, agent = "claude"))
        val stepped = mutableListOf<Pair<Int, QTab>>()

        rule.setContent {
            PromptCard(
                prompt,
                agent = "Claude",
                onChoice = {},
                onKey = {},
                onTypeAnswer = {},
                onStep = { i, t -> stepped += i to t },
            )
        }

        rule.onNodeWithTag("card-step-back").performClick()
        rule.onNodeWithTag("card-step-next").performClick()
        assertEquals(listOf(0 to "Storage", 2 to "Submit"), stepped.map { it.first to it.second.title })
    }

    @Test fun clippedUnansweredSubmitOffersPreviousQuestionButton() {
        val raw = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false, clippedSubmit = true)
        val prompt = checkNotNull(detectPrompt(stripAnsi(raw), blocked = true, agent = "claude"))
        var backed = 0

        rule.setContent {
            PromptCard(
                prompt,
                agent = "Claude",
                onChoice = {},
                onKey = {},
                onTypeAnswer = {},
                onBack = { backed++ },
            )
        }

        rule.onNodeWithTag("choice-blocked").assertIsDisplayed()
        rule.onNodeWithText(UNANSWERED_SUBMIT_REASON).assertIsDisplayed()
        rule.onNodeWithTag("card-step-back").performClick()
        assertEquals(1, backed)
    }

    @Test fun previewPillUsesCurrentQuestionsTarget() = previewStep { it }
    @Test fun previewNextUsesCurrentQuestionsTarget() = previewStep(next = true) { it }
    @Test fun previewCannotFollowAnotherOccupant() = previewStep { it.copy(pane = it.pane.copy(terminalId = "other")) }
    @Test fun previewCannotFollowAnotherPane() = previewStep { it.copy(pane = it.pane.copy(id = "other")) }
    @Test fun previewCannotFollowAnotherServer() = previewStep { it.copy(serverId = "other") }
    @Test fun previewCannotFollowAnotherConnection() = previewStep { it.copy(connection = Any()) }

    private fun previewStep(next: Boolean = false, change: (QuestionSource) -> QuestionSource) {
        val raw = twoQuestionScreen(tabIndex = 1, q1Done = true, q2Done = false)
        val f = SuccessiveCardAnswerTest.Fixture("claude", raw)
        try {
            f.vm.screen = Screen.Questions
            val target = checkNotNull(f.vm.questionsCardTarget("p1"))
            val source = QuestionSource("fixture", "Server", true, target.pane, connection = target.connection)
            val prompt = checkNotNull(detectPrompt(stripAnsi(raw), blocked = true, agent = "claude"))
            val entry = QuestionEntry(change(source), EntryState.READY, 10_000L, prompt, readAt = 15_000L)
            val visits = mutableListOf<Pair<Any?, Int>>()
            rule.setContent {
                QuestionsList(listOf(entry), 20_000L, sending = { false }, vm = f.vm, onOpen = {},
                    onPress = { _, _ -> }, onChoice = { _, _, _ -> }, onKey = { _, _, _ -> },
                    onType = { _, _, _ -> }, onStep = { e, i, _ -> visits += e.target to i })
            }
            if (entry.source == source) {
                rule.onAllNodesWithTag("question-why").assertCountEquals(0)
                if (next) rule.onNodeWithTag("card-step-next").performClick()
                else rule.onNodeWithText("✓ Storage").performClick()
                assertEquals(listOf(target to if (next) 2 else 0), visits)
            } else {
                rule.onAllNodesWithTag("question-pill-tappable").assertCountEquals(0)
                rule.onAllNodesWithTag("card-step-next").assertCountEquals(0)
                rule.onNodeWithTag("question-why").assertIsDisplayed()
                assertEquals(0, visits.size)
            }
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun questionsListTapsQuestionPillToStep() {
        val raw = twoQuestionScreen(tabIndex = 2, q1Done = true, q2Done = false)
        val prompt = checkNotNull(detectPrompt(stripAnsi(raw), blocked = true, agent = "claude"))
        val entry = QuestionEntry(
            source = QuestionSource(
                "s1",
                "Server 1",
                true,
                Pane("p1", "tab-1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1"),
            ),
            state = EntryState.READY,
            since = 10_000L,
            prompt = prompt,
            target = Any(),
        )
        val stepped = mutableListOf<Pair<Int, String>>()

        rule.setContent {
            Column {
                QuestionsList(
                    entries = listOf(entry),
                    now = 20_000L,
                    sending = { false },
                    onOpen = {},
                    onPress = { _, _ -> },
                    onChoice = { _, _, _ -> },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                    onStep = { _, i, t -> stepped += i to t.title },
                )
            }
        }

        rule.onAllNodesWithTag("question-pill-tappable").assertCountEquals(2)
        rule.onNodeWithText("✓ Storage").performClick()
        assertEquals(listOf(0 to "Storage"), stepped)
    }

    @Test fun singleQuestionPassage2RendersAsAnswerableCardWithDescriptionsAndTypedOption() {
        val raw = checkNotNull(javaClass.getResource("/captures/hd2216/claude/passage2-single-question-capture-1207.txt"))
            .readText()
        val prompt = checkNotNull(detectPrompt(raw, blocked = true, agent = "claude"))
        assertFalse(prompt.terminalReview)

        rule.setContent {
            Column {
                PromptQuestion(prompt, agent = "Claude")
                PromptCard(
                    prompt,
                    agent = "Claude",
                    onChoice = {},
                    onKey = {},
                    onTypeAnswer = {},
                )
            }
        }

        rule.onNodeWithText("Passage 2").assertIsDisplayed()
        rule.onNodeWithText("Keep it, marked unverified").assertIsDisplayed()
        rule.onNodeWithText("Leave the sentence on the handout with the 'Reader locator not verified' mark.").assertIsDisplayed()
        rule.onNodeWithText("Cut it").assertIsDisplayed()
        rule.onNodeWithText("End Passage 2 one sentence earlier on the handout and in the brief's appendix.").assertIsDisplayed()
        rule.onNodeWithText("Type something else").assertIsDisplayed()
    }
}
