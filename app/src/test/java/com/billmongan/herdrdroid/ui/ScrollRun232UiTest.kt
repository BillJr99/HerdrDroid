package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.3.2: command and question cards scroll, and no button waits for that. Run and every answer work at any scroll
 * position and right after a card moved; only a card that changed under the finger takes no tap.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h640dp")
class ScrollRun232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val script = (1..60).joinToString("\n") { "echo step $it" }
    private fun card(command: String) =
        BangCard("s", Pane("p1", "tab", "w1", "vibe", Status.IDLE, "", "/work"), BangCommands.plain(command), 1)

    /** A change that the very next frame draws, as on a device. */
    private fun change(what: () -> Unit) = rule.runOnUiThread { what(); Snapshot.sendApplyNotifications() }
    private fun frames(n: Int = 2) = repeat(n) { rule.mainClock.advanceTimeByFrame() }
    private fun saysChanged(tag: String) = assertTrue("It changed" in
        rule.onNodeWithTag(tag).fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }.orEmpty())

    /** 2.3.6: the whole command is on the card, and Run sends it without any scrolling. */
    @Test fun aSixtyLineCommandRunsWholeWithoutBeingScrolled() {
        val ran = mutableListOf<String>()
        val long = card(script)
        rule.setContent { BangCommandCard(long, BangRun(BangState.READY), { ran += long.request.command }, {}, {}) }
        rule.onNodeWithTag("bang-command").assertTextEquals(script)
        rule.onNodeWithTag("bang-more").assertIsDisplayed()
        rule.onNodeWithTag("bang-run").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(listOf(script), ran) }
    }

    /** 2.3.6: a command is cut with one line, shows its START beside Run, and the line opens all of it. */
    @Test fun theCommandIsCutWithOneLineThatOpensIt() {
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { BangCommandCard(card(script), BangRun(BangState.READY), {}, {}, {}) } }
        // The command box has no vertical scroll range of its own any more.
        val axis = rule.onNodeWithTag("bang-scroll").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("the command box has no vertical scroll range: $axis", axis == null)
        rule.onNodeWithTag("bang-more").assertIsDisplayed()
        val preview = rule.onNodeWithTag("bang-scroll").getUnclippedBoundsInRoot()
        val content = rule.onNodeWithTag("bang-scroll-content").getUnclippedBoundsInRoot()
        assertEquals(preview.top, content.top)
        assertTrue(content.bottom > preview.bottom)
        rule.onNodeWithTag("bang-more").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(script, substring = true).assertExists()
        rule.onNodeWithText("Show less").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("bang-run").assertIsEnabled()
    }

    @Test fun runWorksRightAfterTheCardMoved() {
        var above by mutableStateOf(0.dp)
        var ran = 0
        rule.setContent { Column { Spacer(Modifier.height(above)); BangCommandCard(card("make"), BangRun(BangState.READY), { ran++ }, {}, {}) } }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        change { above = 60.dp }
        frames()
        rule.onNodeWithTag("bang-run").performTouchInput { down(center); up() }
        frames()
        assertEquals(1, ran)
    }

    @Test fun aCommandSwappedUnderTheFingerDoesNotRunAndSaysSo() {
        var shown by mutableStateOf(card("make old"))
        var ran = 0
        rule.setContent { BangCommandCard(shown, BangRun(BangState.READY), { ran++ }, {}, {}) }
        rule.waitForIdle()
        rule.onNodeWithTag("bang-run").performTouchInput { down(center) }
        rule.runOnIdle { shown = card("make new") }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("bang-run").performTouchInput { up() }
        frames()
        assertEquals(0, ran)
        saysChanged("bang-card")
    }

    /** The approval form, the recommended bar, a stuck message and a prose question all use [sameCardTaps]. */
    @Test fun anApprovalCardTakesATapAfterMovingAndNoneWhenItsRequestChanged() {
        var above by mutableStateOf(0.dp)
        var request by mutableStateOf("s|Q-1|one")
        val taps = mutableListOf<String>()
        rule.setContent {
            Column {
                Spacer(Modifier.height(above))
                Box(Modifier.sameCardTaps(request).testTag("card")) { Button(onClick = { taps += request }) { Text("Approve") } }
            }
        }
        rule.waitForIdle()
        fun approve() = rule.onNode(hasText("Approve") and hasClickAction())
        rule.mainClock.autoAdvance = false
        change { above = 60.dp }
        frames()
        approve().performTouchInput { down(center); up() }
        frames()
        assertEquals(listOf("s|Q-1|one"), taps)
        approve().performTouchInput { down(center) }
        change { request = "s|Q-1|two" }
        frames()
        approve().performTouchInput { up() }
        frames()
        assertEquals(listOf("s|Q-1|one"), taps)
        saysChanged("card")
    }

    /** A list of requests, each a card of its own: the answered one goes and the next slides into its place. */
    private var requests by mutableStateOf(listOf("Q-1", "Q-2", "Q-3"))
    private val answered = mutableListOf<String>()
    private fun list() {
        rule.setContent {
            Column {
                for (id in requests) androidx.compose.runtime.key(id) {
                    Box(Modifier.sameCardTaps(id).testTag(id)) {
                        Button(onClick = { answered += id; requests = requests - id }, modifier = Modifier.height(80.dp)) { Text("Approve") }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }
    private fun first() = rule.onNodeWithTag(requests.first())
    /** A tap on the first card, in the place the card before it had. */
    private fun tapFirst() { first().performTouchInput { down(center); up() }; change {}; frames() }

    @Test fun aSecondFastTapAnswersOneRequestOnly() {
        list()
        tapFirst()
        tapFirst()
        assertEquals(listOf("Q-1"), answered)
        saysChanged("Q-2")
        rule.mainClock.advanceTimeBy(400)
        tapFirst()
        assertEquals(listOf("Q-1", "Q-2"), answered)
    }

    @Test fun aCardReplacedJustBeforeTheTapDoesNotCount() {
        list()
        change { requests = listOf("Q-2") }
        rule.mainClock.advanceTimeBy(50)
        tapFirst()
        assertEquals(emptyList<String>(), answered)
        saysChanged("Q-2")
    }

    @Test fun aCardReplacedAWhileAgoTakesTheTap() {
        list()
        change { requests = listOf("Q-2") }
        rule.mainClock.advanceTimeBy(400)
        tapFirst()
        assertEquals(listOf("Q-2"), answered)
    }

    /** Only a place that another card had: one that simply comes up takes its tap at once. */
    @Test fun aCardThatComesUpWhereNoneWasTakesTheTap() {
        requests = emptyList()
        list()
        change { requests = listOf("Q-1") }
        frames()
        tapFirst()
        assertEquals(listOf("Q-1"), answered)
    }

    private val long = Prompt((1..60).joinToString("\n") { "Line $it of the question." } + "\nGo on?",
        listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")

    @Test fun aLongQuestionIsAnsweredRightAfterItMovedWithoutBeingScrolled() {
        var above by mutableStateOf(0.dp)
        val taps = mutableListOf<String>()
        rule.setContent {
            Column(Modifier.size(360.dp, 640.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                PromptCard(long, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {})
                Spacer(Modifier.height(above))
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        change { above = 30.dp }
        frames()
        rule.onNode(hasText("Yes", substring = true) and hasClickAction()).assertIsDisplayed().performTouchInput { down(center); up() }
        frames()
        assertEquals(listOf("Yes"), taps)
    }

    @Test fun inLargeTextOnASmallScreenTheButtonsAreInView() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                // As PaneBangCards holds them.
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                    BangCommandCard(card("rm -rf build\n$script"), BangRun(BangState.READY), {}, {}, {})
                }
            }
        }
        rule.onNodeWithTag("bang-run").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("bang-dismiss").assertIsDisplayed()
    }
}
