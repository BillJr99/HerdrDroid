package com.billmongan.herdrdroid

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.QuestionCaptures
import com.billmongan.herdrdroid.herdr.stripAnsi
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.ChatFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/**
 * 2.2.20 (Bill, 2026-12-18: "The answer from the terminal card comes up while the question is rendering. I like the
 * fallback but it comes up when not needed just the card hasn't finished rendering yet rather than failed"): the open
 * agent's screen while a question is drawn piece by piece, as Chat shows it after every read.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class QuestionPieces2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private var shown by mutableStateOf<SuccessiveCardAnswerTest.Fixture?>(null)

    private fun fixture(agent: String, frame: String): SuccessiveCardAnswerTest.Fixture {
        val f = SuccessiveCardAnswerTest.Fixture(agent, frame)
        f.reconnected()
        f.foreground(true)
        rule.runOnUiThread {
            AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
            f.vm.holdReconnectForTest()
            f.vm.openPane("p1")
        }
        return f
    }

    private fun content() {
        rule.setContent { shown?.let { f -> key(f) { AgentScreen(f.vm, "p1", readScreen = {}) } } }
        rule.waitForIdle()
    }

    private fun on(f: SuccessiveCardAnswerTest.Fixture) {
        rule.runOnUiThread { shown = f }
        rule.waitForIdle()
        rule.runOnIdle { f.reconnected() }
    }

    private fun SuccessiveCardAnswerTest.Fixture.read(times: Int = 1) = repeat(times) { readSelectedPane(); rule.waitForIdle() }
    private fun up(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** The screen with the last [drawn] of [pieces] parts of its bottom rows drawn. */
    private fun piece(rows: List<String>, drawn: Int, pieces: Int): String {
        val from = maxOf(0, rows.size - 20)
        return rows.take(from + (rows.size - from) * drawn / pieces).joinToString("\n")
    }

    /** Three questions of every agent, each drawn in 2, 3 and 5 pieces, every piece read twice. */
    @Test fun aQuestionDrawnInPiecesNeverShowsTheFallback() {
        val byAgent = QuestionCaptures.all().filter { "freehand" !in it.id }.groupBy { it.agent }.mapValues { (_, list) ->
            list.filter { c -> runCatching { runBlocking { ChatFallback.confident(QuestionCaptures.card(c)) } }.getOrDefault(false) }.take(3)
        }
        assertTrue("agents: ${byAgent.keys}", byAgent.count { it.value.isNotEmpty() } >= 10)
        val failures = mutableListOf<String>()
        var cells = 0
        content()
        for ((agent, captures) in byAgent) for (c in captures) for (pieces in listOf(2, 3, 5)) {
            val rows = c.screen.readText().replace("\r", "").split("\n").dropLastWhile { stripAnsi(it).isBlank() }
            val f = fixture(agent, piece(rows, 0, pieces))
            try {
                on(f)
                for (n in 0..pieces) {
                    f.frame = piece(rows, n, pieces)
                    for (read in 1..2) {
                        cells++
                        f.read()
                        if (up("raw-answer") && n < pieces) failures += "${c.id}: piece $n of $pieces, read $read"
                    }
                }
            } finally {
                rule.runOnUiThread { shown = null }
                rule.waitForIdle()
                rule.runOnUiThread { f.vm.clearForTest() }
            }
        }
        println("2.2.20 question pieces: $cells reads, ${failures.size} with the fallback up too early")
        assertTrue("${failures.size} of $cells:\n" + failures.take(60).joinToString("\n"), failures.isEmpty())
    }

    private val approval = checkNotNull(javaClass.getResource("/reverify-2219/perm-before.visible.ansi")).readText()
    private val unreadable = "● I need a decision.\n\n────────────────────────────────────────\n Choose how the widget folds\n\n" +
        "   <inward>   <outward>\n\n Enter to select · Esc to cancel"

    private fun one(frame: String, test: SuccessiveCardAnswerTest.Fixture.() -> Unit) {
        val f = fixture("claude", frame)
        try { content(); on(f); f.test() } finally { rule.runOnUiThread { f.vm.clearForTest() } }
    }

    @Test fun aStatusAheadOfItsRowsIsStillBeingRead() = one("● Working on it.\n\n❯ ") {
        repeat(6) { read(); assertTrue("read $it", !up("raw-answer")) }
        frame = approval
        read(2)
        assertTrue(!up("raw-answer"))
        rule.onNodeWithText("Yes").assertIsDisplayed()
    }

    @Test fun anUnreadableQuestionHasItsFallbackOnTheSecondEqualRead() = one(unreadable) {
        read()
        assertTrue("after one read", !up("raw-answer"))
        read()
        rule.onNodeWithTag("raw-answer").assertExists()
    }

    /** Rows read in the background fill the memory; they neither confirm a card nor prove a question unreadable. */
    @Test fun backgroundRowsNeverCountTowardsAFailure() {
        val f = fixture("claude", unreadable)
        try {
            rule.runOnUiThread {
                val p = checkNotNull(f.vm.pane("p1"))
                repeat(20) { f.vm.onPaneText("fixture", p, com.billmongan.herdrdroid.herdr.Occupant.of(p), unreadable, android.os.SystemClock.elapsedRealtime()) }
            }
            content(); on(f)
            assertTrue("before a live read", !up("raw-answer"))
            f.read()
            assertTrue("after one live read", !up("raw-answer"))
            f.read()
            rule.onNodeWithTag("raw-answer").assertExists()
        } finally { rule.runOnUiThread { f.vm.clearForTest() } }
    }

    @Test fun aReconnectStartsReadingAgain() = one(unreadable) {
        read(2)
        rule.onNodeWithTag("raw-answer").assertExists()
        rule.runOnUiThread {
            @Suppress("UNCHECKED_CAST")
            (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as androidx.compose.runtime.MutableState<Link>).value = Link.RECONNECTING
        }
        rule.waitForIdle()
        assertTrue("with no link", !up("raw-answer"))
        rule.runOnUiThread { swapConnection(); reconnected() }
        rule.waitForIdle()
        assertTrue("after the reconnect", !up("raw-answer"))
    }

    @Test fun aGoodReadReplacesTheFallbackButNotUnderAFinger() = one(unreadable) {
        read(2)
        rule.onNodeWithTag("raw-key-y").performScrollTo()
        rule.onNodeWithTag("raw-answer-reason").performTouchInput { down(center) }
        rule.waitForIdle()
        val was = rule.onNodeWithTag("raw-answer").fetchSemanticsNode().positionInRoot
        frame = approval
        read(2)
        rule.onNodeWithTag("raw-answer").assertExists()
        assertEquals(was, rule.onNodeWithTag("raw-answer").fetchSemanticsNode().positionInRoot)
        rule.onNodeWithTag("raw-answer-reason").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue("the card takes its place", !up("raw-answer"))
        rule.onNodeWithText("Yes").assertIsDisplayed()
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun aHalfTypedAnswerKeepsTheFallback() = one(unreadable) {
        read(2)
        rule.onNodeWithTag("raw-answer-text").performScrollTo().performTextInput("inward")
        frame = approval
        read(2)
        rule.onNodeWithTag("raw-answer").assertExists()
    }
}
