package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.20: the ways to press an answer that are not a plain tap, cards that go and come back, and chats where the card
 * is not in view.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class Taps2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val taps = mutableListOf<String>()
    private val density get() = rule.density.density
    private val colours = Prompt("Which colour?", listOf("Red", "Green", "Blue").mapIndexed { i, c -> Choice(c, "${i + 1}", false) }, selected = "1")
    private fun ask(q: String) = Prompt(q, listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")
    private fun option(label: String) = rule.onNode(hasText(label, substring = true) and hasClickAction())
    /** A change that the very next frame draws, as on a device. */
    private fun change(what: () -> Unit) = rule.runOnUiThread { what(); Snapshot.sendApplyNotifications() }
    private fun frames(n: Int) = repeat(n) { rule.mainClock.advanceTimeByFrame() }
    private fun tapAt(y: Float) = rule.onNodeWithTag("frame").performTouchInput { down(Offset(width / 2f, y * density)); advanceEventTime(40); up() }
    private fun top(label: String) = option(label).getUnclippedBoundsInRoot().top.value
    private fun middle(label: String) = option(label).getUnclippedBoundsInRoot().let { (it.top.value + it.bottom.value) / 2 }

    // ---- the Questions view -----------------------------------------------------------------------

    private var entries by mutableStateOf(emptyList<QuestionEntry>())
    private val targets = mutableMapOf<String, Any>()
    private fun entry(id: String, p: Prompt?, state: EntryState = EntryState.READY) = QuestionEntry(QuestionSource("laptop", "Laptop", true,
        Pane(id, "tab-$id", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")), state, 1L, prompt = p,
        target = if (p == null) null else targets.getOrPut(id) { Any() })

    private fun questions(vararg of: QuestionEntry) {
        entries = of.toList()
        rule.setContent {
            Box(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                QuestionsList(entries = entries, now = 240_000L, sending = { false }, onReconnect = {}, onOpen = {}, onPress = { _, _ -> },
                    onChoice = { e, _, c -> taps += "${e.source.pane.id} ${c.label}" }, onKey = { _, _, _ -> }, onType = { _, _, _ -> })
            }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    /** One unreadable read takes a card away and the next brings it back under a finger on its way to another one. */
    @Test fun aCardThatComesBackIsNewAgain() {
        questions(entry("a", ask("Push?")), entry("b", ask("Delete?")))
        rule.mainClock.autoAdvance = false
        val yes = rule.onAllNodes(hasText("Yes", substring = true) and hasClickAction())[0].getUnclippedBoundsInRoot()
        change { entries = listOf(entry("a", null, EntryState.UNREAD), entry("b", ask("Delete?"))) }
        rule.mainClock.advanceTimeBy(1_000)
        change { entries = listOf(entry("a", ask("Push?")), entry("b", ask("Delete?"))) }
        frames(4)
        tapAt((yes.top.value + yes.bottom.value) / 2)
        frames(2)
        assertEquals(emptyList<String>(), taps)
        rule.mainClock.advanceTimeBy(500)
        tapAt((yes.top.value + yes.bottom.value) / 2)
        frames(2)
        assertEquals(listOf("a Yes"), taps)
    }

    /** A swipe answers too: one that starts on an entry that has just moved there means the one before it. */
    @Test fun aSwipeOnAnEntryThatJustMovedDoesNothing() {
        questions(entry("a", ask("Push?")), entry("b", ask("Delete?")))
        fun swipe(y: Float) = rule.onNodeWithTag("frame").performTouchInput {
            down(Offset(30f * density, y * density)); repeat(12) { advanceEventTime(16); moveBy(Offset(24f * density, 0f)) }; advanceEventTime(16); up()
        }
        val y = rule.onAllNodes(hasText("Yes", substring = true) and hasClickAction())[0].getUnclippedBoundsInRoot().top.value - 20
        rule.mainClock.autoAdvance = false
        change { entries = listOf(entry("a", null, EntryState.ANSWERED), entry("b", ask("Delete?"))) }
        frames(3)
        swipe(y)
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(emptyList<String>(), taps)
        swipe(y)
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals("a steady entry takes the swipe", listOf("b Yes"), taps)
    }

    /** The last entry goes while the list stands at its end, and later rows above still cost no tap. */
    @Test fun atTheEndOfTheListTheCardKeepsTakingTaps() {
        val all = listOf("a", "b", "c").map { entry(it, colours) }
        questions(*all.toTypedArray())
        rule.onNodeWithTag("questions-list").performTouchInput { repeat(4) { down(center); repeat(10) { advanceEventTime(16); moveBy(Offset(0f, -50f * density)) }; advanceEventTime(300); up() } }
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        change { entries = all.dropLast(1) }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        val blue = { rule.onAllNodes(hasText("Blue", substring = true) and hasClickAction()).let { n -> n[n.fetchSemanticsNodes().size - 1] }.getUnclippedBoundsInRoot() }
        val at = (blue().top.value + blue().bottom.value) / 2
        rule.mainClock.autoAdvance = false
        repeat(4) { n ->
            change { entries = all.dropLast(1).map { it.copy(note = if (n % 2 == 0 && it.source.pane.id == "a") "A note" else null) } }
            frames(5)
            taps.clear()
            tapAt(at)
            frames(2)
            assertEquals("change ${n + 1}", listOf("b Blue"), taps.toList())
        }
    }

    // ---- presses that name a button, not a place ------------------------------------------------------

    private var above by mutableIntStateOf(0)
    private fun card(p: () -> Prompt = { colours }) {
        rule.setContent {
            Column(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                Spacer(Modifier.height(above.dp))
                PromptCard(p(), agent = "Claude", onChoice = { taps += it.label }, onKey = { taps += it }, onTypeAnswer = {})
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    @Test fun aScreenReadersClickIsNeverDropped() {
        card()
        repeat(3) { n ->
            change { above += 60 }
            frames(1 + n)
            option("Green").performSemanticsAction(SemanticsActions.OnClick)
            frames(1)
        }
        assertEquals(listOf("Green", "Green", "Green"), taps)
    }

    /** A finger that rests on a card that moved takes nothing from a click made another way. */
    @Test fun norWhileAFingerRestsOnTheCard() {
        card()
        change { above += 60 }
        frames(2)
        rule.onNodeWithTag("frame").performTouchInput { down(0, Offset(width / 2f, (above + 20) * density)) }
        option("Green").performSemanticsAction(SemanticsActions.OnClick)
        frames(1)
        assertEquals(listOf("Green"), taps)
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test fun enterOnAKeyboardIsNeverDropped() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        lateinit var mode: InputModeManager
        rule.setContent {
            mode = LocalInputModeManager.current
            Column(Modifier.size(360.dp, 640.dp).testTag("frame")) {
                Spacer(Modifier.height(above.dp))
                PromptCard(colours, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {})
            }
        }
        rule.runOnIdle { mode.requestInputMode(InputMode.Keyboard) }
        option("Green").performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        change { above += 60 }
        frames(1)
        option("Green").performKeyInput { pressKey(Key.Enter) }
        frames(1)
        assertEquals(listOf("Green"), taps)
    }

    // ---- what a refused tap shows ---------------------------------------------------------------------

    private val says = SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)

    @Test fun aRefusedTapSaysSoInPlace() {
        card()
        change { above += 60 }
        frames(2)
        val was = top("Green")
        tapAt(middle("Red"))
        frames(2)
        assertEquals(emptyList<String>(), taps)
        rule.onNode(says and hasDescription("Tap again")).assertExists()
        assertEquals("nothing moves for it", was, top("Green"), 0.1f)
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNode(says and hasDescription("Tap again")).assertDoesNotExist()
    }

    private fun hasDescription(part: String) = SemanticsMatcher("state has $part") {
        it.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }?.contains(part) == true
    }

    // ---- a card made of the raw screen -------------------------------------------------------------------

    @Test fun aRowThatTicksNeverStarvesARawCard() {
        var n by mutableIntStateOf(0)
        card { Prompt("Pick what to keep", emptyList(), region = listOf("Scanned $n of ${n * 7} files", "Pick what to keep", "❯ 1. [${if (n % 2 == 0) "x" else " "}] Logs", "  2. [ ] Caches", "space toggles · enter confirms")) }
        repeat(15) { change { n++ }; rule.mainClock.advanceTimeBy(100) }
        rule.onNodeWithText("Space").performTouchInput { down(center); up() }
        frames(1)
        assertEquals(listOf("space"), taps)
        // Another menu in its place is another question.
        change { above = 0 }
    }

    @Test fun anotherMenuInARawCardIsANewQuestion() {
        var menu by mutableStateOf("Logs")
        card { Prompt("Pick what to keep", emptyList(), region = listOf("Pick what to keep", "❯ 1. $menu", "  2. Caches", "enter confirms")) }
        change { menu = "Everything" }
        frames(2)
        rule.onNodeWithText("Enter").performTouchInput { down(center); up() }
        frames(1)
        assertEquals(emptyList<String>(), taps)
    }

    @Test fun anotherUnnumberedMenuInARawCardIsANewQuestion() {
        var first by mutableStateOf("Keep it")
        var second by mutableStateOf("Delete it")
        card { Prompt("Pick what to keep", emptyList(), region = listOf("Pick what to keep", "❯ $first", "  $second", "enter confirms")) }
        change { first = "Push now"; second = "Cancel" }
        frames(2)
        rule.onNodeWithText("Enter").performTouchInput { down(center); up() }
        frames(1)
        assertEquals(emptyList<String>(), taps)
    }

    // ---- a card that is not in view --------------------------------------------------------------------------

    /** He reads far above the card; rows that arrive under that text leave it where it is. */
    @Test fun readingFarAboveTheCardIsNotDisturbed() {
        var n by mutableIntStateOf(0)
        rule.setContent {
            val scroll = rememberScrollState()
            val place = rememberCardPlace(scroll)
            val follow = androidx.compose.runtime.remember<TerminalFollow> { TerminalFollow() }
            TerminalFollowEffects(scroll, follow, "$n", place = place)
            Column(Modifier.size(360.dp, 600.dp).testTag("frame").cardView(place).verticalScroll(scroll)) {
                repeat(30) { Text("Earlier $it", Modifier.height(40.dp)) }
                repeat(20 + n) { Text("Later $it", Modifier.height(40.dp)) }
                HeldInPlace(place) { PromptCard(colours, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {}) }
                if (place.room > 0) CardRoom(place)
            }
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        repeat(3) {
            rule.onNodeWithTag("frame").performTouchInput { down(Offset(width / 2f, 40f * density)); repeat(10) { advanceEventTime(16); moveBy(Offset(0f, 50f * density)) }; advanceEventTime(300); up() }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
        }
        assertTrue("the card is below the view: ${top("Red")}", top("Red") > 600)
        fun reading() = rule.onNodeWithText("Earlier 20").getUnclippedBoundsInRoot().top.value
        val was = reading()
        repeat(5) {
            change { n++ }
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(500)
            assertEquals("row ${it + 1}", was, reading(), 1f)
        }
    }

    // ---- scrolling is never touched ---------------------------------------------------------------------------

    private var asked by mutableStateOf<Prompt?>(colours)
    private var earlier by mutableIntStateOf(0)
    /** How often the card was laid out. Two scrolls that answer each other never end, so too many is an error at once. */
    private var layouts = 0
    private val counted = Modifier.onGloballyPositioned { if (++layouts > 2_000) error("laid out without end") }
    private lateinit var scrolled: () -> Float
    private fun chat(lazy: Boolean) {
        rule.setContent {
            if (lazy) {
                val state = androidx.compose.foundation.lazy.rememberLazyListState()
                val place = rememberCardPlace(state)
                scrolled = { state.firstVisibleItemIndex * 40f * density + state.firstVisibleItemScrollOffset }
                androidx.compose.foundation.lazy.LazyColumn(Modifier.size(360.dp, 600.dp).testTag("frame").cardView(place), state) {
                    items(40 + earlier) { Text("Row $it", Modifier.height(40.dp)) }
                    item { HeldInPlace(place) { asked?.let { a -> Box(counted) { PromptCard(a, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {}) } } } }
                    items(40) { Text("Under $it", Modifier.height(40.dp)) }
                }
            } else {
                val scroll = rememberScrollState()
                val place = rememberCardPlace(scroll)
                scrolled = { scroll.value.toFloat() }
                Column(Modifier.size(360.dp, 600.dp).testTag("frame").cardView(place).verticalScroll(scroll)) {
                    repeat(40 + earlier) { Text("Row $it", Modifier.height(40.dp)) }
                    HeldInPlace(place) { asked?.let { a -> Box(counted) { PromptCard(a, agent = "Claude", onChoice = { taps += it.label }, onKey = {}, onTypeAnswer = {}) } } }
                    repeat(40) { Text("Under $it", Modifier.height(40.dp)) }
                }
            }
        }
        rule.waitForIdle()
        // The card is in view and owns the chat.
        while (runCatching { top("Green") }.getOrDefault(9_999f) > 300f) {
            drag(Offset(180f, 400f), -200f)
            rule.waitForIdle()
        }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    /** Down, moves and up with no frame between them; it ends slowly, so there is no fling. */
    private fun drag(from: Offset, by: Float) = rule.onNodeWithTag("frame").performTouchInput {
        down(from * density); repeat(10) { advanceEventTime(16); moveBy(Offset(0f, by / 10 * density)) }; advanceEventTime(400); moveBy(Offset(0f, 0.1f)); up()
    }

    private fun draggedInOneFrame(lazy: Boolean) {
        chat(lazy)
        val slop = 20f
        for (by in listOf(-120f, 120f, -120f)) {
            val was = scrolled()
            drag(Offset(180f, top("Green") + 10), by)
            rule.mainClock.advanceTimeBy(1_000)
            val went = (was - scrolled()) / density
            assertTrue("dragged $by, went $went", went / by > 0 && kotlin.math.abs(went) >= kotlin.math.abs(by) - slop)
        }
        assertEquals("a drag presses nothing", emptyList<String>(), taps)
    }
    @Test fun aDragInOneFrameScrollsTheLogChat() = draggedInOneFrame(lazy = true)
    @Test fun aDragInOneFrameScrollsTheScreenChat() = draggedInOneFrame(lazy = false)

    /** On a question that has just come up, whose taps do not count yet: a fling goes as far as on any other row. */
    private fun flungFromANewQuestion(lazy: Boolean) {
        chat(lazy)
        fun fling(): Float {
            val was = scrolled()
            rule.onNodeWithTag("frame").performTouchInput { down(Offset(180f * density, 250f * density)); repeat(5) { advanceEventTime(8); moveBy(Offset(0f, -25f * density)) }; advanceEventTime(8); up() }
            rule.mainClock.advanceTimeBy(3_000)
            return (scrolled() - was) / density
        }
        change { asked = ask("Delete it?") }
        frames(2)
        val went = fling()
        assertTrue("flung on from 125 to $went", went > 180f)
    }
    @Test fun aFlingOnANewQuestionScrollsTheLogChat() = flungFromANewQuestion(lazy = true)
    @Test fun aFlingOnANewQuestionScrollsTheScreenChat() = flungFromANewQuestion(lazy = false)

    // ---- nothing runs while nothing moves ------------------------------------------------------------------------

    /** After a card shows, moves, is replaced and leaves, the screen comes to rest, and few layouts are needed for it. */
    private fun comesToRest(lazy: Boolean) {
        chat(lazy)
        val steps = listOf<Pair<String, () -> Unit>>("one row more" to { earlier++ }, "three more" to { earlier += 3 }, "two fewer" to { earlier -= 2 },
            "another question" to { asked = ask("Delete it?") }, "it leaves" to { asked = null }, "a new one" to { asked = colours; earlier++ })
        for ((what, step) in steps) {
            // With the clock standing, only layouts that start each other could go on.
            layouts = 0
            change(step)
            frames(1)
            rule.waitForIdle()
            assertTrue("$what: $layouts layouts in one frame", layouts <= 12)
            val from = rule.mainClock.currentTime
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
            val took = rule.mainClock.currentTime - from
            assertTrue("$what: busy for $took ms", took <= 2_000)
            assertTrue("$what: $layouts layouts", layouts <= 40)
            layouts = 0
            rule.mainClock.advanceTimeBy(5_000)
            assertEquals("$what: at rest", 0, layouts)
            rule.mainClock.autoAdvance = false
        }
    }
    @Test fun theLogChatComesToRest() = comesToRest(lazy = true)
    @Test fun theScreenChatComesToRest() = comesToRest(lazy = false)

    // ---- a question that replaces another ------------------------------------------------------------------------

    private fun replaced(lazy: Boolean) {
        chat(lazy)
        change { asked = ask("Delete it?") }
        rule.mainClock.advanceTimeBy(100)
        tapAt(middle("No"))
        frames(2)
        assertEquals("too soon", emptyList<String>(), taps)
        rule.onNode(hasDescription("Tap again")).assertExists()
        // 0.3 s still, and the tap counts, every time.
        rule.mainClock.advanceTimeBy(300)
        tapAt(middle("No"))
        frames(1)
        assertEquals(listOf("No"), taps)
        repeat(5) { n ->
            change { asked = if (n % 2 == 0) colours else ask("Delete it?") }
            rule.mainClock.advanceTimeBy(400)
            taps.clear()
            val last = if (n % 2 == 0) "Blue" else "No"
            tapAt(middle(last))
            frames(1)
            assertEquals("question ${n + 2}", listOf(last), taps.toList())
        }
    }
    @Test fun aReplacedQuestionTakesATapOnceStillInTheLogChat() = replaced(lazy = true)
    @Test fun aReplacedQuestionTakesATapOnceStillInTheScreenChat() = replaced(lazy = false)

    // ---- the card under the terminal -----------------------------------------------------------------------

    /**
     * The terminal card is never held in place: when its box moves down, the card goes
     * with it. (The frame grows while the keyboard is up, as when the keyboard closes
     * and frees room; the cap stays put so the whole growth lands under the card.)
     */
    @Test
    @Config(qualifiers = "w360dp-h900dp")
    fun closingTheKeyboardMovesTheTerminalCardWithTheBox() {
        val ask = Prompt("Pick one", listOf("One", "Two", "Three", "Four", "Five").mapIndexed { i, c -> Choice(c, "${i + 1}", false) })
        var tall by mutableStateOf(false)
        rule.setContent {
            Column(Modifier.size(360.dp, if (tall) 900.dp else 740.dp).testTag("frame")) {
                Spacer(Modifier.weight(1f))
                TerminalQuestion(keyboardUp = true) {
                    PromptCard(ask, agent = "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {}, hold = false)
                }
            }
        }
        rule.waitForIdle()
        val was = middle("One")
        change { tall = true }
        frames(6)
        val now = middle("One")
        assertTrue("first answer follows the box down ($was -> $now)", now > was + 100f && now <= 900f)
    }
}
