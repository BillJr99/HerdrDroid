package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionEntry
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.transcript.OneRow
import com.billmongan.herdrdroid.transcript.TextItem
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.swipeUp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.20 (asked for: "Sometimes the UI shifts as I'm clicking too so a yes turns into a no ... as it draws other things or
 * redraws or scrolls - things should stay stable in general"): the same question is drawn 50 times while everything
 * around it changes, and its options never leave their place. The chat follows its end the whole time.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class StableCard2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var n by mutableIntStateOf(0)
    private val picked = mutableListOf<String>()
    private var labels = listOf("Yes", "Yes, for this session", "No")
    private var grows = true

    /** The same question each time: a tick on another row, a description that comes and goes, more of its text. */
    private fun prompt(n: Int) = Prompt("Run npm test?" + if (grows && n > 10) " It runs every test of the project and takes about a minute." else "",
        labels.mapIndexed { i, l -> Choice(l, "${i + 1}", false, description = if (i == 0 && n % 3 == 1) "Runs the command once, in the folder the agent works in, and shows its output." else null) },
        selected = "${n % 3 + 1}")

    @androidx.compose.runtime.Composable
    private fun card() = PromptCard(prompt(n), agent = "Claude", onChoice = { picked += it.label }, onKey = {}, onTypeAnswer = {}, checking = n % 2 == 0, updated = n % 4 == 1)

    private fun places() = labels.map { l ->
        rule.onNode(hasClickAction() and androidx.compose.ui.test.hasAnyDescendant(hasText(l)), useUnmergedTree = true).getUnclippedBoundsInRoot().top.value
    }

    private fun staysPut() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        val was = places()
        assertTrue("in order on the screen: $was", was == was.sorted() && was.last() < 640f && was.first() > 0f)
        rule.mainClock.autoAdvance = false
        repeat(50) {
            rule.runOnUiThread { n++ }
            val frames = List(4) { rule.mainClock.advanceTimeByFrame(); places().first() }
            if (abs(places().first() - was.first()) > 1.5f) {
                val later = List(12) { rule.mainClock.advanceTimeByFrame(); places().first() }
                throw AssertionError("redraw $n: first option at $frames, then $later, at first ${was.first()}")
            }
            places().zip(was).forEach { (now, before) -> assertEquals("redraw $n: ${places()}, first $was", before, now, 1.5f) }
            // A card that stood still takes the tap, except for 0.3 s after its question text grew.
            if (n in 11..18) return@repeat
            picked.clear()
            val label = labels[n % 3]
            rule.onNode(hasClickAction() and androidx.compose.ui.test.hasAnyDescendant(hasText(label)), useUnmergedTree = true)
                .performTouchInput { down(center); up() }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            assertEquals("the tap on $label after redraw $n", listOf(label), picked.toList())
        }
    }

    @Test fun inTheLogChat() {
        val state = LazyListState()
        rule.setContent {
            Column(Modifier.size(360.dp, 600.dp)) {
                if (n % 5 == 4) Text("No link", Modifier.fillMaxWidth().height(40.dp))
                TranscriptChat((1..14 + n / 2).map { OneRow(TextItem("r$it", "Reply number $it")) }, working = n % 7 < 4, workingLabel = "Waiting",
                    agentName = "Claude", pending = if (n % 6 > 3) listOf("A message that waits" to 1L) else emptyList(), more = false, size = 15f,
                    family = androidx.compose.ui.text.font.FontFamily.Default, actions = ChatActions(onQuote = {}),
                    footer = { card() }, footerKey = prompt(n).question, state = state, modifier = Modifier.weight(1f))
                Box(Modifier.height(if (n % 8 > 5) 60.dp else 20.dp))
            }
        }
        staysPut()
    }

    @Test fun tallQueuedQuestionStartsAtItsFirstLineInScreenChat() {
        val follow = TerminalFollow()
        rule.setContent {
            val scroll = rememberScrollState()
            val place = rememberCardPlace(scroll)
            TerminalFollowEffects(scroll, follow, "Earlier messages", place = place, readQuestionFirst = true)
            Column(Modifier.size(360.dp, 600.dp).cardView(place).cardScroll(place, scroll)) {
                Box(Modifier.height(1000.dp))
                CardAtEnd(place, 12.dp) {
                    Text("Start of the queued question")
                    Text((1..60).joinToString("\n") { "Detail $it" })
                    Text("End of the queued question")
                }
            }
        }
        rule.onNodeWithText("Start of the queued question").assertIsDisplayed()
        rule.onNodeWithText("End of the queued question").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Start of the queued question").performScrollTo().assertIsDisplayed()
    }

    @Test fun inTheScreenChat() = screenChat(30)

    /** Nothing to scroll yet: the chat makes room under the card. */
    @Test fun inAShortScreenChat() = screenChat(2)

    private fun screenChat(lines: Int) {
        val follow = TerminalFollow()
        rule.setContent {
            val scroll = rememberScrollState()
            val place = rememberCardPlace(scroll)
            val text = (1..lines + n).joinToString("\n") { "Step $it finished" }
            TerminalFollowEffects(scroll, follow, text, place = place)
            Column(Modifier.size(360.dp, 600.dp)) {
                if (n % 5 == 4) Text("No link", Modifier.fillMaxWidth().height(40.dp))
                Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text)
                    HeldInPlace(place) { card() }
                    if (place.room > 0) CardRoom(place)
                }
                Box(Modifier.height(if (n % 8 > 5) 60.dp else 20.dp))
            }
        }
        staysPut()
    }

    /** An approval has to be read first (2.3.0), and one whose text grew again: here it is read, and stays the same. */
    @Test fun inTheQuestionsView() {
        grows = false
        questionsView()
        rule.onNodeWithText("Claude asks").performScrollTo() // It is outside the card's own scroll, so the list moves.
        rule.waitForIdle()
        rule.onNodeWithTag("card-headline").assertIsDisplayed()
        rule.onNodeWithTag("questions-list").performTouchInput { swipeUp() }
        staysPut()
    }

    @Test fun inTheQuestionsViewWhileItsTextGrows() {
        labels = listOf("Green", "Green, for the garden", "Red")
        questionsView()
        staysPut()
    }

    private fun questionsView() {
        fun entry(id: String, p: Prompt) = QuestionEntry(QuestionSource("laptop", "Laptop", true,
            Pane(id, "tab-$id", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")), EntryState.READY, 1L, prompt = p, target = Any())
        rule.setContent {
            Box(Modifier.size(360.dp, 640.dp)) {
                QuestionsList(entries = listOf(entry("claude-1", prompt(n))) + if (n % 4 > 1) listOf(entry("claude-2", Prompt("Other?", listOf(Choice("Maybe", "1", false))))) else emptyList(),
                    now = 240_000L + n * 60_000L, sending = { false }, onReconnect = {}, onOpen = {}, onPress = { _, _ -> }, onChoice = { _, _, c -> picked += c.label }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
            }
        }
    }
}
