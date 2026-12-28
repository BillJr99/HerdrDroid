package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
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

/**
 * 2.3.5 (reported: "The screen jerks back and forth sometimes about once a second or so while a question card is visible"):
 * 30 seconds of reads of an agent that goes on, and the card is at the same pixel in every frame of them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class StillCard235UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var n by mutableIntStateOf(0)
    private var replies by mutableIntStateOf(14)
    private var question by mutableStateOf("Which bed first?")

    /** The newest message grows, a line for "working" comes and goes. */
    private fun chat(works: (Int) -> Boolean, grows: Boolean, footerKey: () -> String?, card: @Composable () -> Unit) = rule.setContent {
        Column(Modifier.size(360.dp, 600.dp)) {
            TranscriptChat((1..replies).map { OneRow(TextItem("r$it", if (it == 14 && grows) "Reply $it, after ${n % 9} s" else "Reply number $it")) }, working = works(n), workingLabel = "",
                agentName = "Claude", pending = emptyList(), more = false, size = 15f, family = FontFamily.Default, actions = ChatActions(onQuote = {}),
                footer = { Column(Modifier.testTag("the-card")) { card() } }, footerKey = footerKey(), state = androidx.compose.runtime.remember { LazyListState() }, modifier = Modifier.weight(1f))
        }
    }

    private fun top() = rule.onNodeWithTag("the-card").getUnclippedBoundsInRoot().top.value

    private fun staysStill(first: Int = 0) {
        rule.waitForIdle()
        repeat(first) { n++; rule.waitForIdle(); rule.mainClock.advanceTimeBy(800); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val was = top()
        val seen = mutableListOf<String>()
        repeat(37) { // a read every 0.8 s
            rule.runOnUiThread { n++; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            repeat(50) { f -> rule.mainClock.advanceTimeByFrame(); top().let { if (it != was) seen += "read $n frame $f: $it" } }
        }
        assertEquals("${seen.size} frames off $was: ${seen.take(12)}", 0, seen.size)
    }

    private fun prompt(options: Int) = Prompt(question, (1..options).map { Choice("The bed number $it has the best soil of all and wants its stakes, its strings and its water first", "$it", false) }, selected = "1")
    private fun menu(options: Int): @Composable () -> Unit = { PromptCard(prompt(options), agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, updated = false) }
    /** A card with no answers to keep in place, such as a command to run. */
    private fun plain(height: Int): @Composable () -> Unit = { Text("Run this command", Modifier.fillMaxWidth().height(height.dp)) }
    private val flips = { i: Int -> i % 4 < 2 }

    @Test fun aShortQuestionWhileTheStatusFlips() { chat(flips, false, { question }, menu(3)); staysStill() }
    @Test fun aTallQuestionWhileTheStatusFlips() { chat(flips, false, { question }, menu(12)); staysStill() }
    @Test fun aShortQuestionWhileTheLastMessageGrows() { chat({ true }, true, { question }, menu(3)); staysStill() }
    @Test fun aTallQuestionWhileTheLastMessageGrows() { chat({ true }, true, { question }, menu(12)); staysStill() }
    @Test fun aQuestionInAMessageWhileTheStatusFlips() { chat(flips, false, { null }, menu(3)); staysStill() }
    @Test fun aTallQuestionInAMessageWhileTheStatusFlips() { chat(flips, false, { null }, menu(12)); staysStill() }
    @Test fun aShortCardWithoutAnswersWhileTheStatusFlips() { chat(flips, false, { null }, plain(150)); staysStill() }
    @Test fun aTallCardWithoutAnswersWhileTheStatusFlips() { chat(flips, false, { null }, plain(900)); staysStill() }
    @Test fun aTallCardWithoutAnswersWhileTheLastMessageGrows() { chat({ true }, true, { null }, plain(900)); staysStill() }

    /** An agent without a log: its screen is the chat. A row over the question comes and goes, and so does one right above the card. */
    private fun screen(lines: Int, card: @Composable () -> Unit) = rule.setContent {
        val scroll = androidx.compose.foundation.rememberScrollState()
        val place = rememberCardPlace(scroll)
        Column(Modifier.size(360.dp, 600.dp).cardView(place).cardScroll(place, scroll)) {
            Column {
                Text("Working… (${n}s)")
                if (n % 3 == 0) Text("Running the checks")
                repeat(lines) { Text("Row $it of the screen") }
                if (n % 4 == 1) Text("A time that comes\nand goes")
            }
            CardAtEnd(place, 12.dp) { Column(Modifier.testTag("the-card")) { card() } }
        }
        androidx.compose.runtime.LaunchedEffect(Unit) { scroll.scrollTo(scroll.maxValue - up) }
    }
    private var up = 0
    @Test fun aShortQuestionUnderAScreen() { screen(40, menu(3)); staysStill() }
    @Test fun aTallQuestionUnderAScreen() { screen(40, menu(12)); staysStill() }
    @Test fun aQuestionUnderAScreenALittleUp() { up = 90; screen(40, menu(3)); staysStill() }
    @Test fun aCardWithoutAnswersUnderAScreen() { screen(40, plain(150)); staysStill() }
    /** Nothing to scroll at first: the chat has made its room after the first rows that came. */
    @Test fun aQuestionUnderAScreenThatFits() { screen(3, menu(3)); staysStill(first = 6) }

    /** A question that is really another one still brings the chat to its end, once. */
    @Test fun anotherQuestionMovesTheChatOnceToItsEnd() {
        chat({ false }, false, { question }, menu(12))
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        rule.runOnUiThread { question = "And which bed after that one?" }
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val end = rule.onNodeWithTag("the-card").getUnclippedBoundsInRoot().bottom.value
        assertTrue("the end of the card is at $end", end in 500f..600f)
        staysStill()
    }

    /** A real new message brings the chat down to it, in one go: each frame shows it at the same place or nearer to its own. */
    private fun aNewMessage(card: @Composable () -> Unit) {
        chat({ false }, false, { null }, card)
        rule.waitForIdle(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val tops = mutableListOf<Float>()
        fun look() { rule.onAllNodesWithText("Reply number 14", substring = true).fetchSemanticsNodes().singleOrNull()?.let { tops += it.positionInRoot.y } }
        look()
        rule.runOnUiThread { replies++; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        repeat(150) {
            rule.mainClock.advanceTimeByFrame()
            look()
        }
        val bottom = with(rule.density) { rule.onNodeWithTag("the-card").getUnclippedBoundsInRoot().bottom.toPx() }
        assertTrue("the end is at $bottom", bottom in with(rule.density) { 540.dp.toPx()..600.dp.toPx() })
        assertTrue("the message before went up: ${tops.first()} to ${tops.last()}", tops.last() < tops.first() || tops.size < 151)
        assertEquals("only up: $tops", tops.sortedDescending(), tops)
    }
    @Test fun aNewMessageBringsTheChatDownOnce() = aNewMessage {}
    @Test fun aNewMessageBringsTheChatDownOnceWithACard() = aNewMessage(plain(150))
}
