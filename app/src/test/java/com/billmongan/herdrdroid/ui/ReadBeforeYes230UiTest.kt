package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.SuccessiveCardAnswerTest
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.QBlock
import com.billmongan.herdrdroid.herdr.QKind
import com.billmongan.herdrdroid.herdr.QuestionParts
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.3.0: a card opens at its end, next to its answers, so the start of a long approval may never have been on the screen.
 * Then the first Yes sends nothing and goes to that start; the second one sends. Everything else stays one tap.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // The text is measured, so that it wraps.
@Config(qualifiers = "w360dp-h640dp")
class ReadBeforeYes230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val yesNo = listOf(Choice("Yes", "1", false), Choice("No", "2", false))
    private val long = (1..60).joinToString(" ") { "Part $it says what will change in the garden plan." }
    private fun approval(details: String, command: String = "make plan", choices: List<Choice> = yesNo) = Prompt("Do you want to proceed?", choices,
        selected = "1", parts = QuestionParts(emptyList(), listOf(QBlock(QKind.HEADING, "Do you want to proceed?"),
            QBlock(QKind.TEXT, details), QBlock(QKind.COMMAND, command))))

    private val picked = mutableListOf<String>()

    private fun show(p: Prompt) {
        rule.setContent {
            QuestionsList(entries = listOf(QuestionEntry(QuestionSource("laptop", "Laptop", current = true,
                pane = Pane("p1", "tab-p1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "claude", terminalId = "t1")),
                EntryState.READY, 9_900_000L, prompt = p, target = "t")), now = 10_000_000L, sending = { false }, scanningTallAsk = { false },
                onScanTallAsk = { }, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, c -> picked += c.keys }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
        }
        rule.waitForIdle()
    }

    private fun answer(label: String): SemanticsNodeInteraction = rule.onNode(hasText(label, substring = true) and hasClickAction())
    private fun tap(label: String) { answer(label).performScrollTo().performClick(); rule.waitForIdle() }
    private fun range() = rule.onNodeWithTag("card-body-scroll").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    private fun told() = rule.onAllNodesWithText(READ_FIRST, substring = true).fetchSemanticsNodes().size
    private fun sent(vararg keys: String) = rule.runOnIdle { assertEquals(keys.toList(), picked) }

    @Test fun theFirstYesToALongApprovalGoesToItsStart() {
        show(approval(long))
        assertTrue("it is longer than its room", range().maxValue() > 0f)
        assertEquals("it opens at its end", range().maxValue(), range().value())
        tap("Yes")
        sent()
        assertEquals("at its start", 0f, range().value())
        rule.onNode(hasText(READ_FIRST, substring = true)).assertIsDisplayed()
        tap("Yes")
        sent("1")
    }

    @Test fun aNoGoesWithOneTap() {
        show(approval(long))
        tap("No")
        sent("2")
        assertEquals(0, told())
    }

    @Test fun aShortApprovalGoesWithOneTap() {
        show(approval("It changes one file."))
        tap("Yes")
        sent("1")
        assertEquals(0, told())
    }

    @Test fun aLongQuestionThatApprovesNothingGoesWithOneTap() {
        show(approval(long, choices = listOf(Choice("River", "1", false), Choice("Hill", "2", false))).let {
            it.copy(parts = it.parts!!.copy(blocks = it.parts.blocks.filter { b -> b.kind != QKind.COMMAND }))
        })
        tap("River")
        sent("1")
    }

    @Test fun oneThatWasReadToItsEndGoesWithOneTap() {
        show(approval(long))
        rule.onNodeWithTag("card-body-more").performScrollTo().performClick() // to its start
        rule.waitForIdle()
        rule.onNodeWithText("Claude asks").performScrollTo() // and the list, which opens at its end too
        rule.onNodeWithTag("card-headline").assertIsDisplayed()
        rule.waitForIdle()
        repeat(30) {
            if (range().value() < range().maxValue()) { rule.onNodeWithTag("card-body-more").performScrollTo().performClick(); rule.waitForIdle() }
        }
        assertEquals(range().maxValue(), range().value())
        tap("Yes")
        sent("1")
        assertEquals(0, told())
    }

    @Test @Config(qualifiers = "w360dp-h1000dp") fun aScriptThatScrollsInItsOwnBoxCountsToo() {
        show(approval("It runs a script.", command = (1..40).joinToString("\n") { "echo step $it" }))
        assertEquals("the body itself fits", 0f, range().maxValue())
        tap("Yes")
        sent()
        assertEquals(1, told())
        tap("Yes")
        sent("1")
    }

    @Test @Config(qualifiers = "w360dp-h1000dp") fun aScriptReadToItsEndGoesWithOneTap() {
        show(approval("It runs a script.", command = (1..40).joinToString("\n") { "echo step $it" }))
        repeat(8) {
            rule.onNodeWithTag("card-code").performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.3f, durationMillis = 400) }
            rule.waitForIdle()
        }
        tap("Yes")
        sent("1")
    }

    @Test fun aSwipeToAllowWaitsForTheStartAsWell() {
        show(approval(long))
        fun swipe() {
            rule.onNodeWithTag("question-entry").performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f, durationMillis = 150) }
            rule.waitForIdle()
        }
        swipe()
        sent()
        assertEquals(0f, range().value())
        swipe()
        sent("1")
    }

    @Test fun anotherShortApprovalInItsPlaceGoesWithOneTapToo() {
        var p by mutableStateOf(approval("It changes one file.", command = "make plan-a"))
        lateinit var read: BodyRead
        rule.setContent { read = rememberBodyRead("p1", p); PromptQuestion(p, "Claude", read = read) }
        rule.waitForIdle()
        val first = read
        p = approval("It changes one file.", command = "make plan-b")
        rule.waitForIdle()
        rule.runOnIdle { assertTrue("a new one", read !== first); assertTrue("seen", read.allows(yesNo[0])) }
    }

    /** The real chat, over a permission prompt of Claude Code whose command is made long. */
    @Test fun theChatDoesTheSame() {
        val frame = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.ansi")).readText().split("\n")
            .flatMap { row -> if (row.trim() == "ls -1") (1..30).map { row.replace("ls -1", "ls -1 part$it") } else listOf(row) }.joinToString("\n")
        val f = SuccessiveCardAnswerTest.Fixture("claude", frame)
        try {
            f.reconnected()
            f.foreground(true)
            f.readSelectedPane()
            f.readSelectedPane()
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
            rule.waitForIdle()
            tap("Yes")
            assertEquals(1, told())
            assertEquals("nothing was sent", emptyList<String>(), f.sent)
            assertEquals(0f, range().value())
            tap("Yes")
            val end = System.nanoTime() + 10_000_000_000L
            f.drainWithTime { f.sent.isNotEmpty() || System.nanoTime() > end }
            assertTrue("the second tap sends", f.sent.isNotEmpty())
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
