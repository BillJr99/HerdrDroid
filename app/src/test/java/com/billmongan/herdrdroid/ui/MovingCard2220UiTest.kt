package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.SemanticsMatcher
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
import kotlin.math.abs

/**
 * 2.2.20, seen on the emulator: after the chat was dragged up a little, one new row above pushed the question card
 * down by more than one option, and a finger aimed at Green sent Red. Here the finger goes down where the option was,
 * right after the move. The chat made from the terminal's screen is in InstantCards2220UiTest.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class MovingCard2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val taps = mutableListOf<String>()
    private val colours = Prompt("Which colour?", listOf("Red", "Green", "Blue").mapIndexed { i, c -> Choice(c, "${i + 1}", false) }, selected = "1")
    // Grok's approval: the answer that refuses sits right under the one that runs the command.
    private val grok = Prompt("Run rm -r build?", listOf(Choice("Yes, proceed", "1", false), Choice("No, reject", "2", false)), selected = "1")

    private var rows by mutableIntStateOf(14)
    private var banner by mutableStateOf(false)
    private var notice by mutableStateOf<String?>(null)
    private var height by mutableIntStateOf(600)
    private var textScale by mutableStateOf(1f)
    private val state = LazyListState()

    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())
    private fun middle(label: String) = option(label).getUnclippedBoundsInRoot().let { (it.top + it.height / 2).value }

    /** A tap at [y] on the screen, wherever the options are now. */
    private fun tapAt(y: Float) = rule.onNodeWithTag("frame").performTouchInput {
        down(Offset(width / 2f, y * density)); advanceEventTime(40); up()
    }

    private fun logChat(p: Prompt, agent: String) {
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density, textScale)) {
            Box(Modifier.size(360.dp, 640.dp).testTag("frame")) { Column(Modifier.height(height.dp)) {
                if (banner) Text("No link", Modifier.fillMaxWidth().height(60.dp))
                OverChat(notice, onDismiss = { taps += "Dismiss" })
                TranscriptChat(
                    (1..rows).map { OneRow(TextItem("r$it", "Reply number $it")) }, working = true, workingLabel = "Waiting", agentName = agent,
                    pending = emptyList(), more = false, size = 15f, family = androidx.compose.ui.text.font.FontFamily.Default,
                    actions = ChatActions(onQuote = {}),
                    footer = { PromptCard(p, agent = agent, onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {}) },
                    footerKey = p.question, state = state,
                )
            } }
            }
        }
        rule.waitForIdle()
        dragUpALittle()
    }

    /** The user looks a little further up, with the whole card still in view. */
    private fun dragUpALittle() {
        rule.onNodeWithTag("frame").performTouchInput {
            down(Offset(width / 2f, 60f)); repeat(6) { advanceEventTime(16); moveBy(Offset(0f, 12f)) }; advanceEventTime(300); up()
        }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        taps.clear()
    }

    /** A change that the very next frame draws, as on a device. */
    private fun apply(what: () -> Unit) = rule.runOnUiThread { what(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }

    private fun movedUnderTheFinger(aimed: String, change: () -> Unit) {
        val was = middle(aimed)
        rule.mainClock.autoAdvance = false
        apply(change)
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        tapAt(was)
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        // The chat has put the card back: the tap is neither lost nor another option's.
        assertEquals("aimed at $aimed", listOf(aimed), taps.toList())
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue("$aimed moved from $was to ${middle(aimed)}", abs(was - middle(aimed)) < 2f)
        // And the card still works.
        rule.mainClock.advanceTimeBy(400)
        taps.clear()
        tapAt(middle(aimed))
        rule.waitForIdle()
        assertEquals(listOf(aimed), taps)
    }

    @Test fun aNewRowAboveDoesNotMoveTheCardInTheLogChat() { logChat(colours, "Claude"); movedUnderTheFinger("Green") { rows++ } }

    /** Every option and key, right after a row arrived: in a steady chat no tap is lost. */
    @Test fun noTapIsLostWhileRowsArrive() {
        logChat(colours, "Claude")
        val was = listOf("Red", "Green", "Blue").associateWith(::middle)
        rule.mainClock.autoAdvance = false
        repeat(12) { n ->
            val (label, y) = was.entries.elementAt(n % 3)
            apply { rows++ }
            repeat(3 + n % 2) { rule.mainClock.advanceTimeByFrame() }
            taps.clear()
            tapAt(y)
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            assertEquals("row ${n + 1}", listOf(label), taps.toList())
        }
    }

    @Test fun inLargeTextToo() { textScale = 2f; logChat(colours, "Claude"); movedUnderTheFinger("Blue") { rows++ } }

    /** The whole keyboard, not a strip: what it covers comes back into view, and a tap waits until it stands still. */
    @Test fun theOptionsStayInViewOverTheWholeKeyboard() {
        logChat(colours, "Claude")
        rule.runOnUiThread { height = 330 }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        for (label in listOf("Red", "Green", "Blue")) assertTrue("$label at ${middle(label)}", middle(label) in 1f..329f)
        taps.clear()
        tapAt(middle("Blue"))
        rule.waitForIdle()
        assertEquals(listOf("Blue"), taps)
    }

    @Test fun aNewRowAboveNeverTurnsGroksRejectIntoProceed() { logChat(grok, "Grok"); movedUnderTheFinger("No, reject") { rows++ } }

    @Test fun aBannerAboveDoesNotMoveTheCard() { logChat(colours, "Claude"); movedUnderTheFinger("Green") { banner = true } }

    @Test fun aBannerThatLeavesDoesNotMoveTheCard() {
        banner = true
        logChat(colours, "Claude"); movedUnderTheFinger("Green") { banner = false }
    }

    /** The notice of a message queued behind the question came and went by itself after five seconds. */
    @Test fun aNoticeThatComesAndGoesNeverMovesTheCard() {
        logChat(colours, "Claude")
        val was = middle("Blue")
        rule.mainClock.autoAdvance = false
        for (now in listOf("Your message is queued here.", null)) {
            rule.runOnUiThread { notice = now }
            repeat(40) {
                rule.mainClock.advanceTimeByFrame()
                assertEquals("notice $now, frame $it", was, middle("Blue"), 0.5f)
            }
        }
        tapAt(was)
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(listOf("Blue"), taps)
    }

    /** The notice covers an option; a finger on its way to the notice must not press that option when the notice leaves. */
    @Test fun theOptionUnderANoticeThatJustLeftIgnoresTheTap() {
        rule.setContent {
            Column(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                OverChat(notice, onDismiss = { taps += "Dismiss" })
                OutlinedButton(onClick = { taps += "Option" }, modifier = Modifier.fillMaxWidth().height(60.dp)) { Text("Option") }
            }
        }
        rule.runOnUiThread { notice = "Queued" }
        rule.waitForIdle()
        val y = middle("Dismiss")
        val x = rule.onNode(hasText("Dismiss") and hasClickAction()).getUnclippedBoundsInRoot().let { (it.left + it.right).value / 2 }
        fun tap() = rule.onNodeWithTag("frame").performTouchInput { down(Offset(x * density, y * density)); advanceEventTime(40); up() }
        tap()
        rule.waitForIdle()
        assertEquals("the notice is on top", listOf("Dismiss"), taps)
        taps.clear()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { notice = null }
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        tap()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(500)
        tap()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(listOf("Option"), taps)
    }

    @Test fun theKeyboardDoesNotMoveTheCard() { logChat(colours, "Claude"); movedUnderTheFinger("Red") { height = 560 } }

    /**
     * Rows arrive over the card: a tap at once either counts or waits and says so, never
     * silently lost; once the card is back, the tap counts.
     */
    @Test fun aTapWhileTheCardIsBeingPutBackWaits() {
        logChat(colours, "Claude")
        rule.mainClock.autoAdvance = false
        apply { rows += 5 }
        repeat(1) { rule.mainClock.advanceTimeByFrame() }
        tapAt(middle("Green"))
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        if (taps.isEmpty()) rule.onNode(says and hasDescription("Tap again")).assertExists()
        rule.mainClock.advanceTimeBy(500)
        taps.clear()
        tapAt(middle("Green"))
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(listOf("Green"), taps)
    }

    /**
     * L1 probe: a banner arrives and the view resizes while the finger is already down on No.
     * Either the tap counts or the card says to tap again; a silent loss is the app losing it.
     */
    @Test fun aTapAsABannerArrivesCountsOrSaysSo() {
        logChat(grok, "Grok")
        rule.mainClock.autoAdvance = false
        val was = middle("No, reject")
        apply { banner = true; height = 540 }
        tapAt(was)
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        if (taps.isEmpty()) rule.onNode(says and hasDescription("Tap again")).assertExists()
    }

    private val says = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)
    private fun hasDescription(part: String) = SemanticsMatcher("state has $part") {
        it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }?.contains(part) == true
    }

    /**
     * The user's own drag leaves the buttons ready: a tap right after either counts or,
     * if the chat is still putting the card back, waits and says so; once still, it counts.
     * A tap is never silently lost.
     */
    @Test fun theUsersOwnDragLeavesTheButtonsReady() {
        logChat(colours, "Claude")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("frame").performTouchInput {
            down(Offset(width / 2f, 60f)); repeat(6) { advanceEventTime(16); moveBy(Offset(0f, -8f)) }; advanceEventTime(300); up()
        }
        repeat(6) { rule.mainClock.advanceTimeByFrame() }
        tapAt(middle("Green"))
        repeat(3) { rule.mainClock.advanceTimeByFrame() }
        if (taps.isEmpty()) {
            rule.onNode(says and hasDescription("Tap again")).assertExists()
            rule.mainClock.advanceTimeBy(500)
            tapAt(middle("Green"))
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
        }
        assertEquals(listOf("Green"), taps)
    }

    /** A card in a place that can't hold it (the Questions list, a following chat): a tap right after it moved is ignored. */
    @Test fun aCardThatMovedIgnoresTapsForAMoment() {
        var top by mutableIntStateOf(0)
        rule.setContent {
            Column(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                Box(Modifier.height(top.dp))
                PromptCard(colours, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {})
            }
        }
        rule.waitForIdle()
        val green = middle("Green")
        val step = (green - middle("Red")).toInt()
        rule.mainClock.autoAdvance = false
        apply { top = step }
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        tapAt(green)
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals("aimed at Green", emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(400)
        tapAt(green)
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(listOf("Red"), taps)
    }

    /** Claude's Esc card has no place tracking yet: a tap right after it moved must wait like any other card's. */
    @Test fun anEscCardThatMovedIgnoresTapsForAMoment() {
        val esc = Prompt("Pick a session", emptyList(), claudeBackground = true)
        var top by mutableIntStateOf(0)
        rule.setContent {
            Column(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                Box(Modifier.height(top.dp))
                PromptCard(esc, agent = "Claude", onChoice = { taps += it.label }, onKey = { taps += it }, onTypeAnswer = {})
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        apply { top = 60 }
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        tapAt(middle("Return to the session"))
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals("esc waits a moment", emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(400)
        tapAt(middle("Return to the session"))
        repeat(2) { rule.mainClock.advanceTimeByFrame() }
        assertEquals(listOf("esc"), taps)
    }
}
