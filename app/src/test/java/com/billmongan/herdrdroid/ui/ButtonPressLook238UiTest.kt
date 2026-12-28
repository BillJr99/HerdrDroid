package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ANSWER_MARKED
import com.billmongan.herdrdroid.AnswerAct
import com.billmongan.herdrdroid.AnswerPhase
import com.billmongan.herdrdroid.HeldAnswer
import com.billmongan.herdrdroid.HeldCard
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.QuestionAdvice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.8 (hd238-button-press-look): tapping an option keeps its full button shape and border inside
 * PressGuard's held height, never cuts off the bottom, never pushes the label to wrap, keeps rows
 * below at the exact same y, and keeps the status readable across all states, widths, and font scales.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1200dp")
class ButtonPressLook238UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val pane = Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "Claude", "/fixture")

    private fun settleGuard() {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(400)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    private fun heldFor(
        prompt: Prompt,
        choice: Choice,
        phase: AnswerPhase = AnswerPhase.SENDING,
        arrived: Boolean = false,
        mayHaveGone: Boolean = false,
        note: String? = null,
    ): HeldCard {
        val a = HeldAnswer("s1", pane, prompt, AnswerAct.Pick(choice), choice.label)
        a.phase = phase
        a.arrived = arrived
        a.mayHaveGone = mayHaveGone
        a.note = note
        return HeldCard(a, null, {})
    }

    private fun buttonNode(label: String): SemanticsNodeInteraction =
        rule.onNode(hasText(label, substring = true) and hasClickAction() and !hasTestTag("send-recommended"))

    private fun <T> SemanticsConfiguration.getOrNull(key: SemanticsPropertyKey<T>): T? =
        if (contains(key)) get(key) else null

    /** Verifies the button's drawn size matches its clipped bounds and no descendant text sticks past the bottom. */
    private fun assertNothingClippedAtBottom(button: SemanticsNodeInteraction, tag: String) {
        val node = button.fetchSemanticsNode()
        val bounds = node.boundsInRoot
        assertEquals(
            "$tag: drawn button height (${node.size.height}) must match clipped bounds (${bounds.height})",
            bounds.height,
            node.size.height.toFloat(),
            1.5f,
        )
        fun walk(n: SemanticsNode) {
            val childBottom = n.positionInRoot.y + n.size.height
            assertTrue(
                "$tag: child ${n.config.getOrNull(SemanticsProperties.Text)} bottom $childBottom exceeds button bottom ${bounds.bottom}",
                childBottom <= bounds.bottom + 1.5f,
            )
            n.children.forEach(::walk)
        }
        walk(node)
    }

    private fun statusReadable(button: SemanticsNodeInteraction, expected: String): Boolean {
        val node = button.fetchSemanticsNode()
        val texts = mutableListOf<String>()
        fun collect(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
            n.config.getOrNull(SemanticsProperties.StateDescription)?.let { texts += it }
            n.children.forEach(::collect)
        }
        collect(node)
        return texts.any { it.contains(expected, ignoreCase = true) }
    }

    private fun checkEveryTapState(withAdvice: Boolean) {
        val c1 = Choice("Yes, proceed", "1", false)
        val c2 = Choice("No, cancel", "2", false)
        val prompt = Prompt("Apply this patch?", listOf(c1, c2), selected = "1")

        data class Case(
            val name: String,
            val phase: AnswerPhase,
            val arrived: Boolean = false,
            val mayHaveGone: Boolean = false,
            val note: String? = null,
            val expected: String,
        )
        val states = listOf(
            Case("sending", AnswerPhase.SENDING, expected = "Sending"),
            Case("sent", AnswerPhase.SENDING, arrived = true, expected = "Sent"),
            Case("may-have-gone-sending", AnswerPhase.SENDING, mayHaveGone = true, expected = "may have been sent"),
            Case("your-answer", AnswerPhase.HELD, expected = "your answer"),
            Case("your-choice", AnswerPhase.HELD, note = ANSWER_MARKED, expected = "your choice"),
            Case("not-sent", AnswerPhase.DROPPED, expected = "not sent"),
            Case("may-have-gone-dropped", AnswerPhase.DROPPED, mayHaveGone = true, expected = "may have been sent"),
        )

        var held by mutableStateOf<HeldCard?>(null)
        val advice = if (withAdvice) QuestionAdvice(listOf("Yes, proceed"), "Safe change.") else null
        val source = if (withAdvice) QuestionAdviceSource({ advice }, { null }) else null

        rule.setContent {
            CompositionLocalProvider(LocalQuestionAdvice provides source) {
                Box(Modifier.width(360.dp)) {
                    PromptCard(prompt, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, held = held)
                }
            }
        }
        rule.waitForIdle()
        settleGuard()

        val btn1Before = buttonNode("Yes, proceed").fetchSemanticsNode().boundsInRoot
        val btn2Before = buttonNode("No, cancel").fetchSemanticsNode().boundsInRoot
        val labelBeforeH = rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true)[0]
            .fetchSemanticsNode().size.height

        for (st in states) {
            rule.runOnIdle { held = heldFor(prompt, c1, st.phase, st.arrived, st.mayHaveGone, st.note) }
            rule.waitForIdle()
            val tag = "advice=$withAdvice state=${st.name}"
            assertNothingClippedAtBottom(buttonNode("Yes, proceed"), tag)
            val btn1After = buttonNode("Yes, proceed").fetchSemanticsNode().boundsInRoot
            val btn2After = buttonNode("No, cancel").fetchSemanticsNode().boundsInRoot
            assertEquals("$tag: tapped button height unchanged", btn1Before.height, btn1After.height, 1.5f)
            assertEquals("$tag: row below did not move", btn2Before.top, btn2After.top, 1.5f)
            assertTrue("$tag: status '${st.expected}' readable", statusReadable(buttonNode("Yes, proceed"), st.expected))
            val labelNodes = rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true).fetchSemanticsNodes() +
                rule.onAllNodesWithTag("choice-label", useUnmergedTree = true).fetchSemanticsNodes()
            val firstLabel = labelNodes.first { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> "Yes, proceed" in t.text } == true }
            assertEquals("$tag: label did not wrap extra lines", labelBeforeH, firstLabel.size.height)
        }
    }

    private fun checkNarrowWrapping(scale: Float) {
        val long1 = Choice("Upgrade all project dependencies and run the full verification suite", "1", false)
        val long2 = Choice("Keep current versions", "2", false)
        val longPrompt = Prompt("How should we proceed?", listOf(long1, long2), selected = "1")

        var held by mutableStateOf<HeldCard?>(null)
        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = scale)) {
                Box(Modifier.width(240.dp)) {
                    PromptCard(longPrompt, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, held = held)
                }
            }
        }
        rule.waitForIdle()
        settleGuard()

        val btn1Before = buttonNode("Upgrade all project").fetchSemanticsNode().boundsInRoot
        val btn2Before = buttonNode("Keep current versions").fetchSemanticsNode().boundsInRoot
        val labelBeforeH = rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true)[0]
            .fetchSemanticsNode().size.height

        rule.runOnIdle { held = heldFor(longPrompt, long1, AnswerPhase.SENDING) }
        rule.waitForIdle()
        val tag = "narrow scale=$scale"
        assertNothingClippedAtBottom(buttonNode("Upgrade all project"), tag)
        assertEquals("$tag: button 1 height held", btn1Before.height, buttonNode("Upgrade all project").fetchSemanticsNode().boundsInRoot.height, 1.5f)
        assertEquals("$tag: button 2 y held", btn2Before.top, buttonNode("Keep current versions").fetchSemanticsNode().boundsInRoot.top, 1.5f)
        assertTrue("$tag: full status readable in semantics", statusReadable(buttonNode("Upgrade all project"), "Sending"))
        val labelAfterH = rule.onAllNodesWithTag("choice-label-focused", useUnmergedTree = true)[0]
            .fetchSemanticsNode().size.height
        assertEquals("$tag: wrapping label did not wrap more", labelBeforeH, labelAfterH)
    }

    @Test fun optionHeightGuardMeasuresChildWithinHeldHeight() {
        var tall by mutableStateOf(false)
        var childDrawnHeight = 0
        var outerBoundsHeight = 0f
        rule.setContent {
            val guard = rememberPressGuard("guard-test")
            Box(
                Modifier
                    .width(280.dp)
                    .optionsPlace(guard)
                    .onGloballyPositioned { outerBoundsHeight = it.size.height.toFloat() }
                    .optionHeight(guard, "row1"),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(if (tall) 120.dp else 56.dp)
                        .onGloballyPositioned { childDrawnHeight = it.size.height },
                ) {
                    Text(if (tall) "Expanded" else "Rest")
                }
            }
        }
        rule.waitForIdle()
        settleGuard()
        // Trigger a second frame past CARD_STILL_MS so Settle marks fresh = false.
        settleGuard()
        val restHeight = childDrawnHeight
        assertTrue("rest height > 0", restHeight > 0)

        rule.runOnIdle { tall = true }
        rule.waitForIdle()
        assertEquals("outer height stays held", restHeight.toFloat(), outerBoundsHeight, 1f)
        assertEquals("child is measured inside held height so bottom corners are never clipped", restHeight, childDrawnHeight)
    }

    @Test fun everyTapStatusWithoutAdviceKeepsButtonUncutAndRowsSteady() = checkEveryTapState(withAdvice = false)

    @Test fun everyTapStatusWithAdviceKeepsButtonAndGreenOutlineUncut() = checkEveryTapState(withAdvice = true)

    @Test fun narrowWrappingLabelAtFontScale1KeepsLayoutAndStatus() = checkNarrowWrapping(1.0f)

    @Test fun narrowWrappingLabelAtFontScale2KeepsLayoutAndStatus() = checkNarrowWrapping(2.0f)

    @Test fun checkboxRowKeepsHeightAndDoesNotClipOnTap() {
        val cb1 = Choice("[ ] Include unit tests", "1", false)
        val cb2 = Choice("[ ] Include docs", "2", false)
        val submit = Choice("Submit", "3", false)
        val cbPrompt = Prompt("Pick items", listOf(cb1, cb2), selected = "1", multi = true, claudeCheckboxAction = submit)
        var cbHeld by mutableStateOf<HeldCard?>(null)
        rule.setContent {
            Box(Modifier.width(340.dp)) {
                PromptCard(cbPrompt, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, held = cbHeld)
            }
        }
        rule.waitForIdle()
        settleGuard()
        val cb1Before = buttonNode("Include unit tests").fetchSemanticsNode().boundsInRoot
        val cb2Before = buttonNode("Include docs").fetchSemanticsNode().boundsInRoot
        rule.runOnIdle { cbHeld = heldFor(cbPrompt, cb1, AnswerPhase.SENDING, arrived = true) }
        rule.waitForIdle()
        assertNothingClippedAtBottom(buttonNode("Include unit tests"), "checkbox")
        assertEquals(cb1Before.height, buttonNode("Include unit tests").fetchSemanticsNode().boundsInRoot.height, 1.5f)
        assertEquals(cb2Before.top, buttonNode("Include docs").fetchSemanticsNode().boundsInRoot.top, 1.5f)
        assertTrue(statusReadable(buttonNode("Include unit tests"), "Sent"))
    }

    @Test fun optionWithRestWhatLineReplacesItInPlaceOnTap() {
        val c1 = Choice("Allow once", "1", false)
        val c2 = Choice("Reject", "2", false)
        val prompt = Prompt("Run command?", listOf(c1, c2), selected = "1", openCodePermission = true)
        var held by mutableStateOf<HeldCard?>(null)
        rule.setContent {
            Box(Modifier.width(360.dp)) {
                PromptCard(prompt, agent = "OpenCode", onChoice = {}, onKey = {}, onTypeAnswer = {}, held = held)
            }
        }
        rule.waitForIdle()
        settleGuard()
        val btn1Before = buttonNode("Allow once").fetchSemanticsNode().boundsInRoot
        val btn2Before = buttonNode("Reject").fetchSemanticsNode().boundsInRoot
        assertTrue(statusReadable(buttonNode("Allow once"), "checks the live selection"))

        rule.runOnIdle { held = heldFor(prompt, c1, AnswerPhase.SENDING) }
        rule.waitForIdle()
        assertNothingClippedAtBottom(buttonNode("Allow once"), "rest-what")
        assertEquals(btn1Before.height, buttonNode("Allow once").fetchSemanticsNode().boundsInRoot.height, 1.5f)
        assertEquals(btn2Before.top, buttonNode("Reject").fetchSemanticsNode().boundsInRoot.top, 1.5f)
        assertTrue(statusReadable(buttonNode("Allow once"), "Sending"))
    }
}
