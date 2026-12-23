package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.QUESTION_UNVERIFIED_NOTE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.TERMINAL_INPUT_REFUSAL
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.19: the raw-key answer panel sends Terminal's keys and text, and a refusal on the open pane arms it. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class RawAnswerPanel2219UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val menu = checkNotNull(javaClass.getResource("/chat-robust-2219/shell-select-menu.ansi")).readText().replace("\r", "")

    @Test @Config(qualifiers = "w320dp-h900dp")
    fun arrowsStayTogetherWithNumberedOptions() {
        val sent = mutableListOf<String>()
        rule.setContent { RawAnswerPanel(menu, "why", onKey = { sent += it }, onText = {}, onShowTerminal = {}) }
        val tops = listOf("←", "↑", "↓", "→").map {
            val key = rule.onNodeWithTag("raw-key-$it").assertIsDisplayed()
            key.performClick()
            key.fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals(1, tops.distinct().size)
        assertEquals(listOf("left", "up", "down", "right"), sent)
    }

    @Test fun keysAndTextGoOutAsTyped() {
        val keys = mutableListOf<String>()
        val texts = mutableListOf<String>()
        rule.setContent { RawAnswerPanel(menu, "why", onKey = { keys += it }, onText = { texts += it }, onShowTerminal = {}) }
        rule.onNodeWithTag("raw-answer-screen").assertExists()
        rule.onNodeWithTag("raw-key-2").performClick()
        rule.onNodeWithTag("raw-key-Esc").performClick()
        rule.onNodeWithTag("raw-key-↓").performClick()
        rule.onNodeWithTag("raw-key-Enter").performClick()
        rule.onNodeWithTag("raw-key-y").performClick()
        rule.onNodeWithTag("raw-answer-send").assertIsNotEnabled()
        rule.onNodeWithTag("raw-answer-text").performTextInput("us-west please")
        rule.onNodeWithTag("raw-answer-send").assertIsEnabled().performClick()
        rule.runOnIdle {
            assertEquals(listOf("2", "esc", "down", "enter", "y"), keys)
            assertEquals(listOf("us-west please"), texts)
        }
    }

    @Test fun beforeTheFirstReadTheKeysWaitButTheTerminalIsOffered() {
        var terminal = 0
        rule.setContent { RawAnswerPanel(null, "why", onKey = {}, onText = {}, onShowTerminal = { terminal++ }) }
        rule.onNodeWithTag("raw-answer-reading").assertExists()
        rule.onNodeWithTag("raw-key-Enter").assertIsNotEnabled()
    }

    @Test fun aRefusalOnTheOpenPaneArmsItsPanel() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        vm.current = Server(id = "s1", name = "S", host = "example.invalid", port = 1, user = "u", herdrPath = "herdr")
        vm.screen = Screen.Agent("p1")
        assertNull(vm.rawAnswerNote("p1"))
        vm.flash(QUESTION_UNVERIFIED_NOTE)
        assertEquals(QUESTION_UNVERIFIED_NOTE, vm.rawAnswerNote("p1"))
        vm.disarmRawAnswer("p1")
        vm.noteInputRefusal("s1", "p1", TERMINAL_INPUT_REFUSAL)
        assertEquals(TERMINAL_INPUT_REFUSAL, vm.rawAnswerNote("p1"))
        // Another pane's refusal never arms this one.
        vm.noteInputRefusal("s1", "p2", TERMINAL_INPUT_REFUSAL)
        assertNull(vm.rawAnswerNote("p3"))
    }

    @Test fun aPermissionScrolledPastItsOptionsStillOffersTheirNumbers() {
        val rows = listOf(" │ echo step 1", " ↓ 9 more lines", " tab to amend · esc to cancel")
        assertEquals(listOf("1", "2", "3"), ChatFallback.numberKeys(rows))
    }

    private val red = "Red or green?\n 1. Red\n 2. Green"
    private val keep = "Keep the files?\n 1. Keep\n 2. Delete"

    /** 2.2.33: the menu changes while an answer is being typed, with the panel open all the time. */
    private fun begunForOneMenu(readFirst: Boolean) {
        val screen = mutableStateOf(red)
        val read = mutableStateOf(red)
        val texts = mutableListOf<String>()
        rule.setContent { RawAnswerPanel(screen.value, "why", onKey = {}, onText = { texts += it }, onShowTerminal = null, question = { read.value }) }
        rule.onNodeWithTag("raw-answer-text").performTextInput("half")
        rule.onNodeWithTag("raw-answer-send").assertIsEnabled()
        rule.runOnIdle { (if (readFirst) read else screen).value = keep }
        rule.onNodeWithTag("raw-answer-other-menu").assertExists()
        rule.onNodeWithTag("raw-answer-send").assertIsNotEnabled()
        // More typing does not make it an answer to this one.
        rule.onNodeWithTag("raw-answer-text").performTextInput("more")
        rule.onNodeWithTag("raw-answer-send").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(emptyList<String>(), texts) }
        rule.onNodeWithTag("raw-answer-use-here").performClick()
        rule.onNodeWithTag("raw-answer-other-menu").assertDoesNotExist()
        rule.onNodeWithTag("raw-answer-send").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(1, texts.size) }
    }

    @Test fun anAnswerWaitsWhenThePaintedMenuChanges() = begunForOneMenu(readFirst = false)
    @Test fun anAnswerWaitsWhenTheReadMenuChanges() = begunForOneMenu(readFirst = true)

    /** 2.2.33: the menu changed after the panel was drawn, so Send still looks ready. */
    @Test fun sendChecksTheMenuAgainWhenItIsTapped() {
        val texts = mutableListOf<String>()
        var now = red
        rule.setContent { RawAnswerPanel(red, "why", onKey = {}, onText = { texts += it }, onShowTerminal = null, screenNow = { now }) }
        rule.onNodeWithTag("raw-answer-text").performTextInput("half")
        now = keep
        rule.onNodeWithTag("raw-answer-send").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(emptyList<String>(), texts) }
        rule.onNodeWithTag("raw-answer-text").assertTextContains("half")
        now = red
        rule.onNodeWithTag("raw-answer-send").performClick()
        rule.runOnIdle { assertEquals(listOf("half"), texts) }
    }
}
