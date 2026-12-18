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
import com.billmongan.herdrdroid.ui.TextQuestion
import com.billmongan.herdrdroid.ui.replyToTextQuestion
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

    /** The reply is judged again after a fresh read of the log: [change] is what that read brings. */
    private fun staleReply(change: (SuccessiveCardAnswerTest.Fixture) -> Unit) =
        chat("● $ask\n\n$box", Status.IDLE, listOf(TextItem("t", ask))) { f ->
            f.recordPrompts = true
            val took = mutableListOf<Boolean>()
            val q = checkNotNull(TextQuestion.of(ask))
            rule.runOnUiThread {
                f.vm.setComposerDraft("p1", "half typed")
                f.vm.replyToTextQuestion(checkNotNull(f.vm.pane("p1")), q, "Yes", log = true, refresh = { change(f) }) { took += it }
            }
            f.drainWithTime { took.isNotEmpty() }
            rule.runOnUiThread { f.locked(false) }
            assertEquals(listOf(false), took)
            assertEquals(emptyList<String>(), f.sent)
            assertEquals("half typed\nYes", f.vm.composerDraft("p1"))
        }

    @Test fun aQuestionAnsweredAtTheComputerTakesNoSecondReply() =
        staleReply { f -> f.vm.set("transcriptItems", listOf(TextItem("t", ask), UserItem("u", "no"))) }

    @Test fun aLockedAppSendsNoReply() = staleReply { f -> f.locked(true) }

    /** The app can lock, or the question be answered, at any step before the write: nothing is typed then. */
    @Test fun aReplyIsCheckedUpToItsWrite() {
        for (allowed in 0..2) chatDirect { f ->
            var checks = 0
            rule.runOnUiThread {
                val pane = checkNotNull(f.vm.pane("p1"))
                f.vm.sendMessage(pane, "Yes", bound = AppViewModel.BoundSend(pane, "Yes", admitted = { checks++ < allowed }, refusedNote = "changed"))
            }
            f.drainWithTime { f.vm.notice == "changed" || f.sent.isNotEmpty() }
            assertEquals("after $allowed checks", emptyList<String>(), f.sent)
            assertEquals("Yes", f.vm.composerDraft("p1"))
        }
    }

    private fun chatDirect(test: (SuccessiveCardAnswerTest.Fixture) -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture("claude", "● $ask\n\n$box")
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread { f.status(Status.IDLE); f.vm.holdReconnectForTest() }
            f.recordPrompts = true
            test(f)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
