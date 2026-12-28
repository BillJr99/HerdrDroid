package com.billmongan.herdrdroid.ui

import java.time.Duration
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.QuestionsAllServers2215Test
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.TranscriptMode
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.3.0: what waits elsewhere is a line under a chat's title bar, and a tap on it answers in a sheet over that chat. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingLine230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var scale by mutableStateOf(1f)
    private var back: OnBackPressedDispatcher? = null

    private fun chat(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try {
            rig.vm.screen = Screen.Agent("p1")
            rig.state("transcriptState", TranscriptMode.ON)
            rig.field("transcriptPane").set(rig.vm, "p1")
            rig.state("transcriptItems", listOf(UserItem("u", "first message")))
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.show(pane: String = "p1") {
        rule.runOnUiThread { read(); idle() }
        rule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            HerdrTheme(dark = false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { AgentScreen(vm, pane, readScreen = {}) }
            }
        }
        rest()
    }

    private fun rest() { rule.mainClock.advanceTimeBy(600); rule.waitForIdle() }
    private fun tap(tag: String) {
        try { rule.onNodeWithTag(tag).performScrollTo() } catch (_: AssertionError) { }
        rest(); rule.onNodeWithTag(tag).performClick(); rest()
    }
    private fun tap(tag: String, at: Int) {
        fun card() = rule.onAllNodesWithTag(tag).let { if (at < 0) it.onLast() else it[at] }
        card().performScrollTo(); rest(); card().performClick(); rest()
    }
    private fun pump(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 20_000_000_000L
        while (!done()) {
            assertTrue("timed out: $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(5)
        }
    }
    private fun bounds(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
    private fun gone(tag: String) = rule.onAllNodesWithTag(tag).assertCountEquals(0)

    @Test fun theLineIsUnderTheTitleBarAboveTheFirstMessageAndTakesNoRoomWithoutOthers() = chat {
        show()
        for (s in listOf(1f, 2f)) {
            rule.runOnIdle { a.items.clear(); scale = s; read(); idle() }; rest()
            gone("queue-others")
            val without = rule.onNodeWithText("first message").getUnclippedBoundsInRoot().top
            for ((n, words) in listOf(1 to "1 more waits on you", 2 to "2 more wait on you")) {
                rule.runOnIdle { a.ask("Q-$n", tab = "elsewhere"); read(); idle() }; rest()
                rule.onNodeWithTag("queue-others").assertIsDisplayed().assertTextEquals(words)
                val line = bounds("queue-others")
                val first = rule.onNodeWithText("first message").getUnclippedBoundsInRoot().top
                assertTrue("$s $n $line", line.top >= bounds("pane-title-bar").bottom && line.bottom <= first && first > without)
            }
        }
    }

    @Test fun theLineKeepsThisChatsOwnRequestReachable() = chat {
        a.ask("Q-1"); show()
        rule.onNodeWithTag("queue-others").assertTextEquals("1 more waits on you")
        rule.onNodeWithTag("ask-summary").assertExists()
    }

    @Test fun theSheetHasWhatTheLineCountsAndAnswersReachTheirRequests() = chat {
        a.ask("Q-own"); a.ask("Q-1", tab = "elsewhere", age = 90); b.ask("Q-2", age = 30); show()
        rule.onNodeWithTag("queue-others").assertTextEquals("2 more wait on you")
        assertEquals("the badge's count, less this chat's own", 3, vm.openQuestionCount())
        tap("queue-others")
        assertEquals(Screen.Agent("p1"), vm.screen)
        rule.onNodeWithTag("waiting-sheet").assertIsDisplayed()
        // Both at once, the oldest first, as on the page.
        rule.onNodeWithTag("questions-list").performScrollToNode(hasText("Makes Q-1.")); rest()
        tap("ask-approve", 0)
        rule.onNodeWithTag("questions-list").performScrollToNode(hasText("Makes Q-2.")); rest()
        tap("ask-deny", -1)
        assertEquals(listOf("Q-1" to "approve"), a.decided.map { it[0] to it[1] })
        assertEquals(listOf("Q-2" to "deny"), b.decided.map { it[0] to it[1] })
        rule.onNodeWithTag("waiting-sheet").assertIsDisplayed()
        pump("only the current chat's request remains") {
            rule.onAllNodesWithText("Makes Q-1.").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Makes Q-2.").fetchSemanticsNodes().isEmpty() &&
                rule.onAllNodesWithText("Also in this chat").fetchSemanticsNodes().isNotEmpty()
        }
        rest()
        gone("questions-empty")
        tap("waiting-sheet-close")
        gone("waiting-sheet")
        rule.onNodeWithTag("queue-others").assertTextEquals("1 more waits on you")
        rule.onNodeWithTag("ask-summary").assertTextEquals("Makes Q-own.")
    }

    @Test fun aTapOnTheSheetsOwnTextLeavesItOpen() = chat {
        a.ask("Q-1", tab = "elsewhere"); show()
        tap("queue-others")
        rule.onNodeWithText("Waiting on you").performClick(); rest()
        rule.onNodeWithTag("waiting-sheet").assertIsDisplayed()
    }

    @Test fun backClosesTheSheetAndLeavesTheChatAndItsDraftAsTheyWere() = chat {
        state("transcriptItems", (1..80).map { UserItem("u$it", "message $it") })
        a.ask("Q-1", tab = "elsewhere"); show()
        rule.onNode(hasSetTextAction()).performTextInput("half a thought"); rest()
        val at = rule.onNodeWithText("message 80").getUnclippedBoundsInRoot()
        tap("queue-others")
        rule.runOnUiThread { checkNotNull(back).onBackPressed() }; rest()
        gone("waiting-sheet")
        assertEquals(Screen.Agent("p1"), vm.screen)
        rule.onNode(hasSetTextAction()).assertTextContains("half a thought")
        assertEquals(at, rule.onNodeWithText("message 80").getUnclippedBoundsInRoot())
    }

    @Test fun seeAllOpensThePage() = chat {
        a.ask("Q-1", tab = "elsewhere"); show()
        tap("queue-others")
        tap("waiting-sheet-all")
        assertEquals(Screen.Questions, vm.screen)
    }

    @Test fun aQuestionOfAnotherAgentAndOfAnotherServerAreInTheSheetAndAnsweredThere() {
        val rig = QuestionsAllServers2215Test.Rig("codex",
            "Would you like to run the following command?\n\$ echo alpha\n\u203A 1. Yes, proceed (y)\n  2. No, and tell Codex what to do differently (esc)\nPress enter to confirm or esc to cancel")
        try {
            rule.runOnUiThread {
                rig.state("panes", listOf(rig.a.pane(), Pane("p9", "tab9", "w1", "claude", Status.IDLE, "", "/fixture", terminalId = "t9")))
                rig.vm.screen = Screen.Agent("p9")
            }
            rule.setContent { AgentScreen(rig.vm, "p9", readScreen = {}) }
            rest()
            rule.onNodeWithTag("queue-others").assertTextEquals("2 more wait on you")
            tap("queue-others")
            // A card is offered once its screen was read the same twice: the list's own rounds do that on the main looper.
            pump("both questions") { rig.vm.questionsFeed.entries.count { it.prompt != null } == 2 }
            rest()
            rule.onAllNodesWithText("Yes, proceed", substring = true).assertCountEquals(2)
            // The open server's comes first: both have waited the same, and the list's order is fixed.
            rule.onAllNodesWithText("Yes, proceed", substring = true)[0].performScrollTo(); rest()
            rule.onAllNodesWithText("Yes, proceed", substring = true)[0].performClick(); rest()
            pump("the answer") { rig.a.sent.isNotEmpty() || rig.b.sent.isNotEmpty() }
            assertEquals("one answer, to one server", 1, listOf(rig.a, rig.b).count { it.sent.isNotEmpty() })
        } finally { rule.runOnUiThread { rig.vm.questionsFeed.hide() } }
    }
}
