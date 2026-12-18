package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.20 (card hd2220-press-identity): a finger down on one question's "Yes" never answers the next question. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1200dp")
class PressIdentity2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun ask(q: String, selected: String = "1") =
        Prompt(q, listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = selected)

    private var card by mutableStateOf(ask("Delete a.txt?"))
    private val taps = mutableListOf<String>()
    private val yes get() = rule.onNode(hasText("Yes", substring = true) and hasClickAction())

    private fun show() {
        rule.setContent {
            PromptCard(card, agent = "Claude", onChoice = { taps += "${card.question} ${it.label}" }, onKey = {}, onTypeAnswer = {})
        }
        rule.waitForIdle()
    }

    @Test fun aPressOnTheOldQuestionDoesNothingOnTheNewOne() {
        show()
        yes.performTouchInput { down(center) }
        rule.runOnIdle { card = ask("Delete everything?") }
        rule.waitForIdle()
        yes.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(emptyList<String>(), taps)
    }

    @Test fun aTapRightAfterTheCardChangedDoesNothing() {
        show()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { card = ask("Delete everything?") }
        rule.mainClock.advanceTimeBy(100)
        yes.performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(400)
        yes.performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("Delete everything? Yes"), taps)
    }

    @Test fun aPressSurvivesARedrawOfTheSameQuestion() {
        show()
        yes.performTouchInput { down(center) }
        rule.runOnIdle { card = ask("Delete a.txt?") .copy(escRejects = true) }
        rule.waitForIdle()
        yes.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(listOf("Delete a.txt? Yes"), taps)
    }

    @Test fun theFirstCardTakesATapOnceItIsDrawn() {
        show()
        yes.performClick()
        assertEquals(listOf("Delete a.txt? Yes"), taps)
    }

    /** Seen on the emulator: the app answered one question, the next was drawn in its place, and the tap meant for the first answered it. */
    @Test fun aTapRightAfterTheNextQuestionIsDrawnDoesNothing() {
        var open by mutableStateOf(true)
        rule.setContent {
            if (open) PromptCard(card, agent = "Claude", onChoice = { taps += "${card.question} ${it.label}" }, onKey = {}, onTypeAnswer = {})
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { open = false }
        rule.mainClock.advanceTimeBy(100)
        rule.runOnUiThread { card = ask("Delete everything?"); open = true }
        rule.mainClock.advanceTimeBy(100)
        yes.performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(400)
        yes.performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("Delete everything? Yes"), taps)
    }

    /** Claude's edit approval reads Shift+Tab as "yes, and accept edits", and the button sat right under "No". */
    @Test fun anApprovalOffersNoKeyThatSaysYes() {
        card = Prompt("Do you want to make this edit to a.txt?", listOf(Choice("Yes", "1", false),
            Choice("Yes, and switch to accept edits (auto-approve file edits) for this session (shift+tab)", "2", false), Choice("No", "3", false)), selected = "1")
        show()
        rule.onNodeWithText("Esc").assertExists()
        rule.onNodeWithText("Shift+Tab").assertDoesNotExist()
    }

    /** The key buttons are guarded like the options. */
    @Test fun everyKeyOfACardThatMovedIgnoresATap() {
        var top by mutableStateOf(0)
        rule.setContent {
            androidx.compose.foundation.layout.Column {
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(top.dp))
                PromptCard(card, agent = "Claude", onChoice = { taps += it.label }, onKey = { taps += it }, onTypeAnswer = {})
            }
        }
        rule.waitForIdle()
        val keys = listOf("Esc", "Tab", "Ctrl+C")
        for (k in keys) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { top += 60; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithText(k).performClick()
            rule.mainClock.advanceTimeByFrame()
            assertEquals(k, emptyList<String>(), taps)
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
        }
        keys.forEach { rule.onNodeWithText(it).performClick() }
        rule.waitForIdle()
        assertEquals(listOf("esc", "tab", "ctrl+c"), taps)
    }

    @Test fun theTerminalKeysBesideACardIgnoreATapWhenTheirMenuChanges() {
        var screen by mutableStateOf("Pick one\n❯ 1. Red\n  2. Green")
        rule.setContent { RawAnswerPanel(screen, "Reading", onKey = { taps += it }, onText = {}, onShowTerminal = null) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { screen = "Pick one\n❯ 1. Keyboard\n  2. Mouse" }
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithTag("raw-key-2").performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(400)
        rule.onNodeWithTag("raw-key-2").performClick()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("2"), taps)
    }
}
