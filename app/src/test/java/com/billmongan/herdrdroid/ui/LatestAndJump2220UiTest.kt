package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.20: the Latest button never lies over an answer, and a new question comes into view once the finger is up. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class LatestAndJump2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val taps = mutableListOf<String>()
    private val names = listOf("Red", "Green", "Blue", "White", "Black", "Grey")
    private fun ask(q: String, n: Int) = Prompt(q, names.take(n).mapIndexed { i, c -> Choice(c, "${i + 1}", false) }, selected = "1")
    private var p by mutableStateOf(ask("Which colour?", 6))
    private val state = LazyListState()

    private fun chat(height: Int) {
        rule.setContent {
            Box(Modifier.size(320.dp, 640.dp).testTag("frame")) { Column(Modifier.height(height.dp)) {
                TranscriptChat(
                    (1..14).map { OneRow(TextItem("r$it", "Reply number $it")) }, working = true, workingLabel = "Waiting", agentName = "Claude",
                    pending = emptyList(), more = false, size = 15f, family = androidx.compose.ui.text.font.FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    footer = { PromptCard(p, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {}) },
                    footerKey = p.question, state = state,
                )
            } }
        }
        rule.waitForIdle()
    }

    private fun drag(by: Float) {
        rule.onNodeWithTag("frame").performTouchInput {
            down(Offset(8f, 120f)); repeat(8) { advanceEventTime(16); moveBy(Offset(0f, by / 8)) }; advanceEventTime(300); up()
        }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        taps.clear()
    }

    private fun neverOverAnAnswer(height: Int) {
        chat(height)
        var seen = 0
        // The chat starts at the end of the card (2.3.0), so all of the card has to go by first.
        repeat(30) { step ->
            drag(36f)
            val latest = rule.onAllNodes(hasText("Latest", substring = true), useUnmergedTree = true)
            if (latest.fetchSemanticsNodes().isEmpty()) return@repeat
            seen++
            val chip = latest[0].getUnclippedBoundsInRoot()
            for (n in names) {
                val nodes = rule.onAllNodes(hasText(n, substring = true) and hasClickAction())
                if (nodes.fetchSemanticsNodes().isEmpty()) continue
                val o = nodes[0].getUnclippedBoundsInRoot()
                val shown = minOf(o.bottom.value, height.toFloat()) > maxOf(o.top.value, 0f)
                assertTrue("drag $step: Latest $chip lies over $n $o", !shown || chip.bottom <= o.top || chip.top >= o.bottom)
            }
        }
        assertTrue("the button shows when the card is out of the way", seen > 0)
    }

    @Test fun onASmallScreen() = neverOverAnAnswer(300)
    @Test fun withTheKeyboardUp() = neverOverAnAnswer(200)
    @Test fun onAPhone() = neverOverAnAnswer(600)

    @Test fun aNewQuestionComesIntoViewOnceTheFingerIsUp() {
        p = ask("Run it?", 2)
        chat(300)
        val y = rule.onNode(hasText("Green", substring = true) and hasClickAction()).getUnclippedBoundsInRoot().let { it.top + it.height / 2 }.value
        rule.onNodeWithTag("frame").performTouchInput { down(Offset(width / 2f, y * density)) }
        rule.runOnUiThread { p = ask("Which colour should the whole of the new page have?", 6); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        fun last() = rule.onNode(hasText("Grey", substring = true) and hasClickAction()).getUnclippedBoundsInRoot().bottom.value
        assertTrue("nothing moves under the finger: ${last()}", last() > 300f)
        rule.onNodeWithTag("frame").performTouchInput { up() }
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertTrue("the end of the new question is in view: ${last()}", last() <= 300f)
        assertEquals("and the finger answered nothing", emptyList<String>(), taps)
    }
}
