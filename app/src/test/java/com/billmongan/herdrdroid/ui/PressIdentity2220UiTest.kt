package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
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

    @Test fun theFirstCardTakesATapAtOnce() {
        show()
        yes.performClick()
        assertEquals(listOf("Delete a.txt? Yes"), taps)
    }
}
