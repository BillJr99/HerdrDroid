package com.billmongan.herdrdroid.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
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
 * 2.3.1 (the user: no "read it first" warning): a card opens at its end, next to its answers, so the start of a long
 * approval may never have been on the screen. One tap on Yes sends all the same.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // The text is measured, so that it wraps.
@Config(qualifiers = "w360dp-h640dp")
class OneTapYes231UiTest {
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
    private fun told() = rule.onAllNodesWithText("Read from the start", substring = true).fetchSemanticsNodes().size
    private fun sent(vararg keys: String) = rule.runOnIdle { assertEquals(keys.toList(), picked) }

    @Test fun oneYesSendsALongApprovalWhoseStartWasNeverSeen() {
        show(approval(long))
        // 2.3.6: the cut shows the question's END next to the answers, and the card has no scroll
        // box of its own.
        val axis = rule.onNodeWithTag("card-body").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("the card body has no vertical scroll range: $axis", axis == null)
        fun checkFold() {
            val preview = rule.onNodeWithTag("card-body").getUnclippedBoundsInRoot()
            val content = rule.onNodeWithTag("card-body-content").getUnclippedBoundsInRoot()
            assertTrue("the question is longer than its preview", content.top < preview.top)
            assertEquals("the end stays beside the answers", preview.bottom, content.bottom)
            rule.onNodeWithTag("card-body-more").assertExists()
        }
        checkFold()
        tap("Yes")
        sent("1")
        checkFold()
        assertEquals(0, told())
    }

    @Test fun oneYesSendsACommandThatRemovesThings() {
        show(approval(long, command = "rm -rf build"))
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

    @Test @Config(qualifiers = "w360dp-h1000dp") fun aScriptThatIsCutInItsBoxGoesWithOneTapUnread() {
        show(approval("It runs a script.", command = (1..40).joinToString("\n") { "echo step $it" }))
        // 2.3.6: a long script is cut with one line, not scrolled in its own box.
        rule.onNodeWithTag("card-code-more").assertExists()
        tap("Yes")
        sent("1")
        assertEquals(0, told())
    }

    @Test fun aDragToEitherSideSendsNothing() {
        show(approval(long))
        rule.onNodeWithTag("question-entry").performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f, durationMillis = 150) }
        rule.onNodeWithTag("question-entry").performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f, durationMillis = 150) }
        rule.waitForIdle()
        sent()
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
            assertEquals(0, told())
            val end = System.nanoTime() + 10_000_000_000L
            f.drainWithTime { f.sent.isNotEmpty() || System.nanoTime() > end }
            assertTrue("one tap sends", f.sent.isNotEmpty())
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
