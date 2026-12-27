package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * Keep the answer visible but disabled until verification finishes in Chat and Questions.
 * A second tap must never send twice or approve a command on a replacement pane.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class AnswerQueue2222UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()
    private val before = (1..12).joinToString("") { "● Looked at part $it of the folder.\r\n" }
    /** A Bash command asking to run: the command request and its approval in one card. */
    private val approval get() = before + res("reverify-2219/perm-before.visible.ansi")

    private fun run(frame: String = approval, agent: String = "claude", test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            f.test()
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    private fun SuccessiveCardAnswerTest.Fixture.chat() {
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { reconnected() }
    }

    private fun SuccessiveCardAnswerTest.Fixture.questions() {
        rule.runOnUiThread { vm.screen = Screen.Questions }
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow(); vm.questionsFeed.refreshNow() }
        rule.setContent { com.billmongan.herdrdroid.ui.QuestionsScreen(vm) }
        rule.waitForIdle()
    }

    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())
    private fun shown(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The card's answer rows: the focused one and the rest. */
    private fun answerRows() = rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true).fetchSemanticsNodes() +
        rule.onAllNodesWithTag("choice-label", useUnmergedTree = true).fetchSemanticsNodes()

    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }
        rule.waitForIdle()
    }

    @Test fun maximizeTerminalThenRestoreKeyEntry() = run {
        lateinit var back: androidx.activity.OnBackPressedDispatcher
        rule.setContent {
            back = checkNotNull(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            AgentScreen(vm, "p1", readScreen = {})
        }
        rule.runOnIdle { reconnected() }
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        assertTrue(shown("key-space"))
        rule.onNodeWithText("Maximize").performClick()
        assertTrue(!shown("key-space") && !shown("terminal-entry"))
        rule.onNodeWithText("Key entry").performClick()
        assertTrue(shown("key-space") && shown("terminal-entry"))
        rule.onNodeWithText("Maximize").performClick()
        rule.runOnIdle { back.onBackPressed() }
        assertTrue(shown("key-space") && shown("terminal-entry"))
        assertTrue(sent.isEmpty())
    }

    // ---- Chat ----

    @Test fun aTappedCardStaysVisibleInChat() = run {
        chat()
        assertTrue("the card is on screen first", answerRows().isNotEmpty())
        delayKeysMs = 5_000
        option("Yes").performClick()
        rule.waitForIdle()
        option("Yes").assertIsNotEnabled()
        assertTrue("the card stays visible", answerRows().isNotEmpty())
    }

    @Test fun aTappedCardStaysVisibleWhileItsAnswerIsBeingVerified() = run {
        chat()
        // The keys' acknowledgement is held, so the fresh read has not confirmed anything yet.
        delayKeysMs = 5_000
        option("Yes").performClick()
        rule.waitForIdle()
        option("Yes").assertIsNotEnabled()
        assertTrue("the card stays visible while unconfirmed", answerRows().isNotEmpty())
        drainWithTime { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        assertEquals(listOf("enter"), sent)
    }

    @Test fun aCardComesBackWhenItsAnswerCannotBeDelivered() = run {
        chat()
        failAfterSend = true
        option("Yes").performClick()
        drainWithTime { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        settle()
        assertTrue("the question is still there, so its card is restored", answerRows().isNotEmpty())
    }

    @Test fun aSecondTapWhileTheAnswerIsOnItsWaySendsNothing() = run {
        chat()
        val card = shown()
        val target = checkNotNull(vm.cardTarget("p1"))
        vm.answerChoice("p1", card, card.choices.first(), target = target)
        vm.answerChoice("p1", card, card.choices.single { it.label == "No" }, target = target)
        drainWithTime { sent.isNotEmpty() }
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals("one tap, one key", listOf("enter"), sent)
    }

    @Test fun anApprovalThatWaitsOnAVerificationGoesToNoOtherAgent() = run {
        chat()
        beforeCheck = { liveAgent = "codex" }
        option("Yes").performClick()
        settle()
        assertEquals("another agent has the pane: nothing is sent", emptyList<String>(), sent)
        assertNotNull("the refusal is said out loud", vm.lastToast ?: vm.notice)
    }

    // ---- Questions ----

    @Test fun aTappedCommandRequestStaysVisibleInQuestions() = run {
        questions()
        val entry = vm.questionsFeed.entries.single { it.state == EntryState.READY }
        assertTrue("the entry is the command request", entry.prompt?.choices?.isNotEmpty() == true)
        assertTrue("the entry's answers are on screen", answerRows().isNotEmpty())
        delayKeysMs = 5_000
        option("Yes").performClick()
        rule.waitForIdle()
        option("Yes").assertIsNotEnabled()
        assertTrue("choices stay visible", answerRows().isNotEmpty())
    }

    @Test fun aQuestionComesBackWhenItsAnswerFailsInQuestions() = run {
        questions()
        failAfterSend = true
        option("Yes").performClick()
        drainWithTime { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        settle()
        assertTrue("the question is still there, so its card is restored", answerRows().isNotEmpty())
    }

    @Test fun aSecondTapOnAQuestionEntrySendsNothing() = run {
        questions()
        val card = shown()
        val pane = checkNotNull(vm.pane("p1"))
        val choice = card.choices.first()
        val first = HeldAnswer(vm.current!!.id, pane, card, AnswerAct.Pick(choice), choice.label, fromQuestions = true)
        val second = HeldAnswer(vm.current!!.id, pane, card, AnswerAct.Pick(choice), choice.label, fromQuestions = true)
        rule.runOnUiThread {
            vm.giveAnswer(first)
            vm.giveAnswer(second)
        }
        drainWithTime { sent.isNotEmpty() }
        drainUntil { !vm.answerInFlight("p1") }
        assertEquals("one tap, one key", listOf("enter"), sent)
    }

    @Test fun anApprovalInQuestionsGoesToNoOtherAgent() = run {
        questions()
        beforeCheck = { liveAgent = "codex" }
        option("Yes").performClick()
        settle()
        assertEquals("another agent has the pane: nothing is sent", emptyList<String>(), sent)
        assertNotNull("the refusal is said out loud", vm.lastToast ?: vm.notice)
    }
}
