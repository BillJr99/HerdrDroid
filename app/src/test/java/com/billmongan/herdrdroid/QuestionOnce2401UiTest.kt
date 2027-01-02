package com.billmongan.herdrdroid

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.LoggedAsk
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.StructuredOption
import com.billmongan.herdrdroid.herdr.StructuredQuestion
import com.billmongan.herdrdroid.herdr.StructuredQuestions
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.drawsWholeQuestion
import com.billmongan.herdrdroid.herdr.loggedAskOf
import com.billmongan.herdrdroid.questions.AskItem
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.Undo
import com.billmongan.herdrdroid.ui.QuestionsList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** hd-question-twice-0101: a question the card already draws whole is not drawn again under it, and a lone card with its own
 *  "Send recommended" does not get the recommendation bar under it (the last tap's line stays). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class QuestionOnce2401UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val now = 10_000_000L
    private val full = "Should I publish the next release after all checks pass?"
    private val screen = """
        |• Queued follow-up inputs
        |
        |  1 of 2
        |  Should I publish the next
        |  release after all checks pass?
        |
        |  › 1. Publish
        |    2. Hold
        |    3. Other
        |
        |  enter submit   ^] skip   shift+→ main prompt   shift+← next question
    """.trimMargin()

    private fun ask(): LoggedAsk {
        val input = JSONObject().put("questions", JSONArray().put(JSONObject()
            .put("title", full)
            .put("options", JSONArray().put("Publish").put("Hold"))))
        return loggedAskOf(input.toString())!!
    }

    private fun pane(id: String) = Pane(id, "tab-$id", "w1", "codex", Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")

    private fun entry(prompt: Prompt?): QuestionEntry {
        val source = QuestionSource("laptop", "Laptop", true, pane("codex-1"))
        return QuestionEntry(source, EntryState.READY, now - 60_000, prompt = prompt, target = Any())
    }

    /** A card that carries the log's own words, as the structured resolve leaves it. */
    private fun fullCard(): Prompt {
        val live = checkNotNull(detectPrompt(screen, false, "codex"))
        val q = StructuredQuestion("call", full,
            listOf(StructuredOption("Publish"), StructuredOption("Hold")), false, true)
        return StructuredQuestions.applyOpen(live, q, "codex")
    }

    /** The top of the question has scrolled off the pane: only its last line is on the card. */
    private fun clippedCard(): Prompt = Prompt("release after all checks pass?",
        listOf(Choice("Publish", "1", false), Choice("Hold", "2", false)), selected = "1", clipped = true)

    @Test fun aFullCardShowsTheQuestionOnceAndNoWholeBox() {
        val card = fullCard()
        assertTrue(card.drawsWholeQuestion(ask().questions.single()))
        val logged = ask().questions.single()
        rule.setContent { list(listOf(entry(card)), whole = { e -> wholeOrNone(e.prompt, logged) }) }
        rule.onAllNodesWithText(full).assertCountEquals(1)
        rule.onNodeWithTag("whole-question").assertDoesNotExist()
    }

    @Test fun aClippedCardShowsTheFullQuestionOnce() {
        val card = clippedCard()
        val logged = ask().questions.single()
        assertFalse(card.drawsWholeQuestion(logged))
        rule.setContent { list(listOf(entry(card)), whole = { e -> wholeOrNone(e.prompt, logged) }) }
        rule.onNodeWithTag("whole-question").assertDoesNotExist()
        rule.onAllNodesWithText(full).assertCountEquals(1)
        rule.onNodeWithText(card.question).assertDoesNotExist()
    }

    @Test fun aMissingDescriptionGoesInsideTheCard() {
        val card = Prompt(full, listOf(Choice("Publish", "1", false), Choice("Hold", "2", false)), selected = "1")
        val logged = ask().questions.single().copy(descriptions = listOf("Ships the tagged build.", "Waits for the morning."))
        assertFalse(card.drawsWholeQuestion(logged))
        rule.setContent { list(listOf(entry(card)), whole = { e -> wholeOrNone(e.prompt, logged) }) }
        rule.onNodeWithTag("whole-question").assertDoesNotExist()
        rule.onNodeWithText("Ships the tagged build.", substring = true, useUnmergedTree = true).assertExists()
    }

    @Test fun oneEntryWithItsOwnSendRecommendedHasNoBarButKeepsTheResultLine() {
        val card = fullCard()
        rule.setContent {
            list(listOf(entry(card)), top = { Text("BAR") }, resultLine = "Sent Publish", sendsRecommended = { true })
        }
        rule.onNodeWithText("BAR").assertDoesNotExist()
        rule.onNodeWithText("Sent Publish").assertExists()
    }

    @Test fun twoEntriesKeepTheBar() {
        val card = fullCard()
        rule.setContent {
            list(listOf(entry(card), entry(card).let { it.copy(source = it.source.copy(pane = pane("codex-2"))) }),
                top = { Text("BAR") },
                resultLine = "Sent Publish", sendsRecommended = { true })
        }
        rule.onNodeWithText("BAR").assertExists()
    }

    @Test fun anApprovalAloneStillGetsTheBarAndKeepsItsCommand() {
        val item = AskItem("a1", "0".repeat(32), now / 1000, now / 1000 + 60, "p1", "tab", "claude", "host", "/work",
            "rm -rf build", cut = false, summary = "Run the command", reason = "It cleans", undo = Undo.NO)
        val row = AskRow("laptop", "Laptop", item, skew = 0)
        rule.setContent {
            Column {
                QuestionsList(
                    entries = emptyList(), now = now, sending = { false }, onOpen = {}, onPress = { _, _ -> },
                    onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
                    asks = listOf(row), askCard = { Text("APPROVAL ${it.item.command}") },
                    top = { Text("BAR") }, resultLine = "Approved", sendsRecommended = { true },
                )
            }
        }
        rule.onNodeWithText("BAR").assertExists()
        rule.onNodeWithText("APPROVAL rm -rf build").assertExists()
        rule.onNodeWithText("Approved").assertDoesNotExist()
    }

    @Test fun aMissingOptionIsNotHiddenByAWordInsideTheQuestion() {
        // The logged pair is Yes / No; the card has only Yes, and its question holds "know" (which contains "no").
        val logged = LoggedAsk(listOf(com.billmongan.herdrdroid.herdr.LoggedQuestion(null,
            "Do you know the release plan?", false, listOf("Yes", "No"), listOf("", "")))).questions.single()
        val card = Prompt("Do you know the release plan?", listOf(Choice("Yes", "1", false)), selected = "1")
        assertFalse(card.drawsWholeQuestion(logged))
        rule.setContent { list(listOf(entry(card)), whole = { e -> wholeOrNone(e.prompt, logged) }) }
        rule.onNodeWithTag("whole-question").assertDoesNotExist()
        rule.onNodeWithText("Open pane").assertExists()
    }

    @Test fun theComparatorMatchesEachLabelToAChoice() {
        val logged = ask().questions.single().copy(labels = listOf("Publish", "Hold"))
        assertTrue(fullCard().drawsWholeQuestion(logged))
        assertFalse(clippedCard().drawsWholeQuestion(logged))
    }

    private fun wholeOrNone(p: Prompt?, q: com.billmongan.herdrdroid.herdr.LoggedQuestion) =
        q.takeUnless { p?.drawsWholeQuestion(q) == true }

    @Composable
    private fun list(entries: List<QuestionEntry>,
        whole: (QuestionEntry) -> com.billmongan.herdrdroid.herdr.LoggedQuestion? = { null },
        top: (@Composable () -> Unit)? = null, resultLine: String? = null,
        sendsRecommended: (QuestionEntry) -> Boolean = { false }) = Column {
        QuestionsList(
            entries = entries, now = now, sending = { false }, onOpen = {}, onPress = { _, _ -> },
            onChoice = { _, _, _ -> }, onKey = { _, _, _ -> }, onType = { _, _, _ -> },
            whole = whole, top = top, resultLine = resultLine, sendsRecommended = sendsRecommended,
        )
    }
}
