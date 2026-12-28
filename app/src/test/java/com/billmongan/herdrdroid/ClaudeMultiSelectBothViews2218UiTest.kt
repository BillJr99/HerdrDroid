package com.billmongan.herdrdroid

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.ui.AgentScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.2.18 (the user, 2026-12-15, card hd2218-claude-multiselect-nav):
 * end-to-end UI tests on real captures proving that BOTH Chat view and Terminal view
 * send the exact keys Claude Code expects for checkbox toggles (Space), arrows, Next, Enter, and Submit.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class ClaudeMultiSelectBothViews2218UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun fixture(path: String): String =
        checkNotNull(javaClass.getResource("/$path")) { "missing fixture $path" }.readText()

    private fun mount(f: SuccessiveCardAnswerTest.Fixture) {
        f.reconnected()
        f.foreground(true)
        rule.runOnUiThread {
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            f.vm.openPane("p1")
        }
        f.readSelectedPane()
        f.readSelectedPane()
        checkNotNull(f.vm.cardTarget("p1"))
        checkNotNull(f.vm.paneTextTarget)
        rule.setContent { AgentScreen(f.vm, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.runOnIdle { f.reconnected() }
    }

    /** 2.3.5: what each answer sends is one tap away. */
    private fun showKeys() {
        rule.onNodeWithTag("card-menu").performScrollTo().performClick()
        rule.onNodeWithTag("card-keys").performClick(); rule.waitForIdle()
    }

    @Test fun chatViewCheckboxToggleSendsArrowsAndSpace() {
        val before = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val focused = before
            .replace("  ❯ 4. [x] Option D", "    4. [x] Option D")
            .replace("    2. [x] Option B", "  ❯ 2. [x] Option B")
        val toggled = focused.replace("  ❯ 2. [x] Option B", "  ❯ 2. [ ] Option B")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            mount(f)
            f.afterKeys = { keys -> when (keys) {
                "up up" -> focused
                "space" -> toggled
                else -> null
            } }
            rule.runOnIdle { f.reconnected() }
            rule.onNode(hasText("Option B", substring = true) and hasClickAction()).performClick()
            val card = f.vm.tickCards.values.single()
            f.drainWithTime { card.display.sending.isEmpty() }
            assertEquals("notice=${f.vm.notice}", listOf("up up", "space"), f.sent)
            assertNull(card.display.note)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun chatViewTabBubbleSendsArrowKey() {
        val before = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val tabThree = before
            .replace("\u001B[7mTab two ✔\u001B[0m   Tab three", "Tab two ✔   \u001B[7mTab three\u001B[0m")
            .replace("for Tab two?", "for Tab three?")
        val f = SuccessiveCardAnswerTest.Fixture("claude", before)
        try {
            mount(f)
            f.afterSend = tabThree
            rule.runOnIdle { f.reconnected() }
            rule.onNode(hasTestTag("question-pill-tappable") and hasText("Tab three", substring = true)).performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice}", listOf("right"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun chatViewNextSendsDownDownEnterFromOption4AndEnterWhenFocused() {
        val mid = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val tabThree = mid
            .replace("\u001B[7mTab two ✔\u001B[0m   Tab three", "Tab two ✔   \u001B[7mTab three\u001B[0m")
            .replace("for Tab two?", "for Tab three?")
        val f1 = SuccessiveCardAnswerTest.Fixture("claude", mid)
        try {
            mount(f1)
            f1.afterSend = tabThree
            rule.runOnIdle { f1.reconnected() }
            showKeys()
            rule.onNode(hasText("Send: ↓ ↓ Enter -> Next", substring = true) and hasClickAction()).performClick()
            f1.drainWithTime { !f1.vm.answerInFlight("p1") }
            assertEquals("notice=${f1.vm.notice}", listOf("down down enter"), f1.sent)
        } finally {
            rule.runOnUiThread { f1.vm.clearForTest() }
        }
    }

    @Test fun chatViewNextWhenFocusedSendsEnter() {
        val focusedNext = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-next-134.ansi")
        val tabThree = focusedNext
            .replace("\u001B[7mTab two ✔\u001B[0m   Tab three", "Tab two ✔   \u001B[7mTab three\u001B[0m")
            .replace("for Tab two?", "for Tab three?")
        val f = SuccessiveCardAnswerTest.Fixture("claude", focusedNext)
        try {
            mount(f)
            f.afterSend = tabThree
            rule.runOnIdle { f.reconnected() }
            showKeys()
            rule.onNode(hasText("Send: Enter -> Next", substring = true) and hasClickAction()).performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice}", listOf("enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun chatViewSubmitSendsEnter() {
        val submit = fixture("captures/hd2218/claude-ask/multiselect-nav-submit-134.txt")
        val receipt = "● Answered Claude's questions\n  · Tab one: Option A\n  · Tab two: Option D\n  · Tab three: Option C\n❯ "
        val f = SuccessiveCardAnswerTest.Fixture("claude", submit)
        try {
            mount(f)
            f.afterSend = receipt
            rule.runOnIdle { f.reconnected() }
            rule.onNode(hasText("Submit answers", substring = true) and hasClickAction()).performClick()
            f.drainWithTime { !f.vm.answerInFlight("p1") }
            assertEquals("notice=${f.vm.notice}", listOf("enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }

    @Test fun terminalViewArrowsSpaceAndEnterSendExactKeysOnMultiSelect() {
        val screen = fixture("captures/hd2218/claude-ask/multiselect-nav-tab2-checked4-134.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("claude", screen)
        try {
            mount(f)
            // Switch into full Terminal view through the real overflow menu.
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.waitForIdle()
            rule.runOnIdle { f.reconnected() }
            f.readTerminal()
            rule.waitForIdle()

            fun tapKey(expectedCount: Int, tap: () -> Unit) {
                rule.runOnIdle { f.reconnected() }
                tap()
                f.drainWithTime { f.sent.size >= expectedCount }
            }

            tapKey(1) { rule.onNodeWithText("↓").assertIsDisplayed().performClick() }
            tapKey(2) { rule.onNodeWithText("↑").assertIsDisplayed().performClick() }
            tapKey(3) { rule.onNodeWithTag("key-space").assertIsDisplayed().performClick() }
            tapKey(4) { rule.onNodeWithText("→").assertIsDisplayed().performClick() }
            tapKey(5) { rule.onNodeWithText("←").assertIsDisplayed().performClick() }
            tapKey(6) { rule.onNodeWithText("Enter").assertIsDisplayed().performClick() }

            assertEquals(listOf("down", "up", "space", "right", "left", "enter"), f.sent)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
