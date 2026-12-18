package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.Item
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.ToolItem
import com.billmongan.herdrdroid.transcript.ToolState
import com.billmongan.herdrdroid.transcript.UserItem
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/** 2.2.19 (Bill: "Question only rendered as text in chat view not as a card"): the whole Chat screen, both ways. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class TextQuestionChat2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private val box = "──────────────────────────────\n❯ \n──────────────────────────────\n  ⏵⏵ auto mode on"
    private val ask = "The tests pass. Want me to push the branch?"

    @Suppress("UNCHECKED_CAST")
    private fun AppViewModel.set(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as MutableState<Any?>).value = value
    }

    private fun chat(screen: String, status: Status, log: List<Item>, test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.status(status)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            rule.runOnIdle {
                f.reconnected()
                f.vm.transcriptPane = "p1"
                f.vm.set("transcriptItems", log)
                f.vm.set("transcriptState", TranscriptMode.ON)
            }
            rule.waitForIdle()
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun gone(tag: String) = rule.onAllNodesWithTag(tag).assertCountEquals(0)

    private fun replies(expected: String, act: () -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, listOf(UserItem("u", "Run the tests"), TextItem("t", ask))) { f ->
            f.recordPrompts = true
            rule.onNodeWithTag("text-question").assertExists()
            gone("raw-answer-screen")
            rule.onAllNodesWithText(ask, substring = true).assertCountEquals(1)
            act()
            f.drainWithTime { f.sent.isNotEmpty() }
            assertTrue("sent=${f.sent} notice=${f.vm.notice}", f.sent.first().endsWith(expected))
            rule.waitForIdle()
            gone("text-question")
        }

    @Test fun aChoiceUnderAQuestionInAMessageSendsAnOrdinaryMessage() =
        replies("Yes") { rule.onNodeWithTag("text-question-choice-0").performClick() }

    @Test fun aTypedReplyToAQuestionInAMessageSendsAnOrdinaryMessage() = replies("after the review") {
        rule.onNodeWithTag("text-question-text").performTextInput("after the review")
        rule.onNodeWithTag("text-question-send").performClick()
    }

    @Test fun anAnsweredQuestionHasNoReplyCard() =
        chat("● $ask\n\n❯ yes\n\n$box", Status.IDLE, listOf(TextItem("t", ask), UserItem("u", "yes"))) { gone("text-question") }

    private fun openAsk() = listOf(TextItem("t", "Let me ask."), ToolItem("k", "c", "AskUserQuestion", "AskUserQuestion", "other",
        capture("q3.json"), null, null, null, ToolState.RUNNING))

    private fun capture(name: String) = checkNotNull(javaClass.getResource("/captures/hd2219/claude-ask/$name")).readText()

    /** The log has the question, the screen read does not show it: the terminal's keys, never its text alone. */
    @Test fun aDialogOpenInTheLogButNotReadFromTheScreenOffersTheKeys() =
        chat("● Let me ask.\n", Status.WORKING, openAsk()) {
            rule.onNodeWithTag("raw-key-Enter").assertExists()
            gone("text-question")
        }

    /** The log and the screen both have it: one card, and its question is on screen once. */
    @Test fun aDialogOpenInTheLogAndOnTheScreenIsOneCard() =
        chat(capture("q3-t3-60.visible.ansi"), Status.NEEDS_YOU, openAsk()) {
            assertEquals(1, rule.onAllNodesWithText("Three tooling cards need a direction", substring = true).fetchSemanticsNodes().size)
            gone("raw-key-Enter")
            gone("text-question")
        }
}
