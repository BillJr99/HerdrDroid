package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.QuestionReads
import com.billmongan.herdrdroid.herdr.QuestionState
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTrace
import java.time.Duration

/**
 * 2.2.20, from review: the card under the terminal follows the question, an answer that may have gone is not called "not
 * sent", and a working agent or the next question does not get the fallback of a question that could not be read.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class AnswersDelta2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    @Before fun plainSeal() { ShadowTrace.setEnabled(false); DraftSeal.seal = { it }; DraftSeal.open = { it } }

    private fun res(p: String) = checkNotNull(javaClass.getResource("/$p")) { p }.readText()
    private val approval get() = (1..12).joinToString("") { "● Looked at part $it of the folder.\r\n" } + res("reverify-2219/perm-before.visible.ansi")
    private val other get() = approval.replace("ls -1", "rm -r old")
    private var chatReads = 0

    private fun run(frame: String, agent: String = "claude", test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        try {
            f.reconnected(); f.foreground(true)
            rule.runOnUiThread {
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest(); f.vm.openPane("p1")
            }
            f.readSelectedPane(); f.readSelectedPane()
            f.test()
        } finally { rule.runOnUiThread { f.vm.clearForTest() } }
    }
    private fun SuccessiveCardAnswerTest.Fixture.terminal() {
        rule.setContent { AgentScreen(vm, "p1", readScreen = { chatReads++; vm.readPane(it) }) }
        rule.waitForIdle(); rule.runOnIdle { reconnected() }
        rule.onNodeWithText("Show terminal").performScrollTo().performClick()
        rule.waitForIdle()
    }
    /** The app's own loops for [ms], on the compose clock and the main looper. */
    private fun SuccessiveCardAnswerTest.Fixture.live(ms: Long = 12_000) {
        repeat((ms / 250).toInt()) { rule.mainClock.advanceTimeBy(250)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250)); Thread.sleep(2) }
        rule.waitForIdle()
    }
    private fun SuccessiveCardAnswerTest.Fixture.settle(ms: Long = 2_500) {
        val end = System.nanoTime() + ms * 1_000_000
        drainWithTime { System.nanoTime() > end }; rule.waitForIdle()
    }
    private fun cards() = rule.onAllNodesWithTag("card-title", useUnmergedTree = true).fetchSemanticsNodes().size
    private fun has(s: String) = rule.onAllNodes(hasText(s, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun yes() = rule.onNode(hasText("Yes", substring = true) and hasClickAction())

    @Test fun cardGoesWhenAnsweredAtTheComputer() = run(approval) {
        terminal(); assertEquals("no card in Terminal view", 0, cards())
        val was = chatReads
        frame = "● Done.\n\n❯ "; status(Status.IDLE)
        live()
        assertTrue("the terminal itself moved on", vm.terminalFrame("p1")?.text?.contains("Done") == true)
        assertEquals("chatReads=${chatReads - was} cards", 0, cards())
    }
    @Test fun aNewQuestionReplacesTheOldCard() = run(approval) {
        terminal(); frame = other; live()
        assertTrue(vm.terminalFrame("p1")?.text?.contains("rm -r old") == true)
        assertTrue("the card follows the terminal", vm.paneText.contains("rm -r old"))
    }
    @Test fun aTapOnTheStaleCardTypesNothing() = run(approval) {
        // No clock runs between the new frame and the tap, so the card still shows the old question
        // while the check reads the new one: a stale tap within seconds must be refused, not answered.
        chat(); frame = other
        yes().performScrollTo().performClick(); settle()
        assertEquals(emptyList<String>(), sent)
    }
    @Test fun aQuestionThatComesUpInTerminalViewGetsItsCardInChat() = run(approval) {
        terminal()
        rule.runOnUiThread { frame = "● Working on it.\n\n❯ "; status(Status.WORKING) }
        readSelectedPane(); rule.waitForIdle(); assertEquals(0, cards())
        frame = other; status(Status.NEEDS_YOU); live()
        assertEquals("terminalShows=${vm.terminalFrame("p1")?.text?.contains("rm -r old")} cards", 0, cards())
        rule.onNodeWithText("Back to chat").performScrollTo().performClick(); rule.waitForIdle()
        assertEquals("its card is in Chat", 1, cards())
    }
    @Test fun keysThatMayHaveGoneAreNotCalledNotSent() = run(approval) {
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle(); rule.runOnIdle { reconnected() }
        failAfterSend = true
        rule.onNode(hasText("Yes", substring = true) and hasClickAction()).performScrollTo().performClick()
        drainWithTime { sent.isNotEmpty() }; settle()
        assertTrue(sent.isNotEmpty())
        assertTrue("sent=$sent note=${vm.heldAnswer("fixture", "p1")?.note} title=${vm.heldTitle(vm.heldAnswer("fixture", "p1"))} shown=${has("Not sent")}", vm.heldTitle(vm.heldAnswer("fixture", "p1")) != "Not sent")
    }
    @Test fun aWorkingAgentIsNotAFailedQuestion() {
        val r = QuestionReads(); val w = listOf("red", "green", "blue", "white", "black", "grey")
        val s = (0..29).map { r.onRead("p", "● Reading the ${w[it % 6]} ${w[it % 5]} file\n  wrote ${w[(it + 2) % 6]}\n⣾ Generating...\n────────────\n>\n────────────\nesc to cancel                    Gemini", "agy", null, confirmed = false, waits = false) }
        assertTrue(s.none { it == QuestionState.FAILED })
    }
    @Test fun theNextQuestionIsReadAfresh() {
        fun ask(q: String, a: String) = "────────────\n $q\n\n   <$a>\n\n Enter to select · Esc to cancel"
        val w = listOf("red", "green", "blue", "white", "black", "grey"); val r = QuestionReads()
        fun read(s: String) = r.onRead("p", s, "claude", null, confirmed = false, waits = true)
        repeat(20) { read("● Built ${w[it % 6]} ${w[it % 5]}\n" + ask("Choose how it folds", "inward")) }
        val next = read("● Moved on to the branch\n● Checked the remote\n● Read the log\n" + ask("Delete the old branch", "later"))
        assertEquals(QuestionState.READING, next)
    }

    private fun agy(n: Int, words: Boolean): String {
        val rule = "─".repeat(60); val w = listOf("red", "green", "blue", "white", "black", "grey")
        return listOf("● Explored 2 files (a.kt, b.kt)", if (words) "● Reading the ${w[n % 6]} ${w[n % 5]} file" else "● Reading the file",
            "⠋ Thinking… (${n}s · esc to cancel)", rule, ">", rule, "? for shortcuts" + " ".repeat(60) + "Gemini 4 Argon").joinToString("\n")
    }
    private fun working(words: Boolean) = run(agy(1, words), "agy") {
        status(Status.WORKING)
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle(); rule.runOnIdle { reconnected() }
        val states = (2..31).map { frame = agy(it, words); status(Status.WORKING); readSelectedPane(); vm.openQuestion?.state }
        rule.waitForIdle()
        val panel = has("Answer from the terminal")
        assertEquals("states=${states.distinct()} firstFailed=${states.indexOf(QuestionState.FAILED)} panel", false, panel)
    }
    @Test fun workingAgyStillRowsHasNoFallback() = working(false)
    @Test fun workingAgyMovingRowsHasNoFallback() = working(true)

    /** The same command asked a second time, with the agent's work since the first above it. */
    private val askedAgain: String get() {
        val rows = approval.split("\n"); val at = rows.indexOfFirst { "────────" in it }
        return (rows.take(at) + listOf("    a.txt\r", "    b.txt\r", "\r", "● The list looks short, so once more.\r", "\r") + rows.drop(at)).joinToString("\n")
    }
    private fun SuccessiveCardAnswerTest.Fixture.chat() {
        rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
        rule.waitForIdle(); rule.runOnIdle { reconnected() }
    }
    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())

    /** Nothing has read the pane for a while, and the question was answered and asked again meanwhile. */
    @Test fun aFreshTapOnAnOldCardApprovesIdenticalDetailsOnce() = run(approval) {
        chat()
        frame = askedAgain
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        option("Yes").performScrollTo().performClick(); settle()
        assertEquals(listOf("enter"), sent)
    }
    @Test fun aStaleCardStillAnswersItsOwnQuestion() = run(approval) {
        chat()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        afterSend = "● Done.\n\n❯ "
        option("Yes").performScrollTo().performClick(); drainWithTime { sent.isNotEmpty() }; settle()
        assertEquals(listOf("enter"), sent)
    }
    @Test fun theOptionSaysThatItMayHaveBeenSentToo() = run(approval) {
        chat(); failAfterSend = true
        option("Yes").performScrollTo().performClick(); drainWithTime { sent.isNotEmpty() }; settle()
        rule.onNodeWithText("May have been sent").assertExists()
        option("Yes").assertTextContains("may have been sent", substring = true)
        assertEquals(false, has("not sent"))
    }
    @Test fun oneTapInWaitingGoesOnceWhenTheSameQuestionReconnects() = run(approval) {
        rule.runOnUiThread { vm.screen = Screen.Questions }
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow() }
        rule.setContent { com.billmongan.herdrdroid.ui.QuestionsScreen(vm) }
        rule.waitForIdle()
        rule.runOnUiThread { put("link", Link.RECONNECTING) }
        option("Yes").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), sent)
        assertEquals(AnswerPhase.HELD, vm.heldAnswer("fixture", "p1")?.phase)
        afterSend = "● Done.\n\n❯ "
        rule.runOnUiThread { swapConnection(); reconnected() }
        drainWithTime { sent.isNotEmpty() && !vm.answerInFlight("p1") }
        settle()
        assertEquals(listOf("enter"), sent)
    }

    /** Without enough history the tap can expire before the live check, so the card must not promise delivery. */
    @Test fun theQuestionsViewPromisesOnlyWhatItKeeps() = offlineInQuestions(res("reverify-2219/perm-before.visible.ansi"), promised = false)
    @Test fun andSaysWhenAnAnswerWaits() = offlineInQuestions(approval, promised = true)
    private fun offlineInQuestions(frame: String, promised: Boolean) = run(frame) {
        rule.runOnUiThread { vm.screen = Screen.Questions }
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow(); vm.questionsFeed.refreshNow() }
        rule.runOnUiThread { put("link", Link.RECONNECTING) }
        kotlinx.coroutines.runBlocking { vm.questionsFeed.refreshNow() }
        rule.setContent { com.billmongan.herdrdroid.ui.QuestionsScreen(vm) }
        rule.waitForIdle()
        rule.onNodeWithTag("question-why", useUnmergedTree = true).assertExists()
        assertEquals(promised, has("waits here and goes when it is"))
        if (!promised) assertEquals(true, has("You may need to tap again"))
    }
    private fun <T> SuccessiveCardAnswerTest.Fixture.put(name: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<T>).value = value
    }
}
