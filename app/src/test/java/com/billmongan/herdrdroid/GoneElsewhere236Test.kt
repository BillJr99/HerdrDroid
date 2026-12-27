package com.billmongan.herdrdroid

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.withNeedsYouCard
import com.billmongan.herdrdroid.questions.EntryState
import com.billmongan.herdrdroid.questions.QuestionRead
import com.billmongan.herdrdroid.questions.QuestionSource
import com.billmongan.herdrdroid.questions.QuestionsAggregator
import com.billmongan.herdrdroid.ui.AgentScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTrace

/** hd236-gone-elsewhere: a question answered somewhere else leaves Chat and Waiting on you at once. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class GoneElsewhere236Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        ShadowTrace.setEnabled(false)
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private fun card(agent: String, status: Status, screen: String?) =
        withNeedsYouCard(status, null, false, agent.replaceFirstChar { it.uppercase() }, visibleScreen = screen, agentId = agent)

    private fun resource(path: String): String =
        checkNotNull(javaClass.getResource(path)).readText().replace("\r", "")

    /** Point 10: herdr goes on saying blocked, but a full settled screen holds no question. */
    @Test fun aSettledBlockedPaneWithAnEmptyComposerHasNoCard() {
        val claude = resource("/screens/claude/live-2026-11-30-empty/empty.ansi")
        assertNull("a settled screen with an empty composer waits for nothing: ${card("claude", Status.NEEDS_YOU, claude)?.question}",
            card("claude", Status.NEEDS_YOU, claude))
    }

    /** A busy screen that never reads the same twice must not hold a question on a pane that stopped blocking. */
    @Test fun aChangingScreenDoesNotHoldAQuestionOnAPaneThatIsDone() {
        var now = 1_000_000L
        val agg = QuestionsAggregator { now }
        val src = QuestionSource("open", "Open", true, Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "one", terminalId = "term"))
        agg.update(listOf(src))
        agg.applyRead(src, QuestionRead(Prompt("Run it?", listOf(Choice("Yes", "1", false))), Any()))
        assertEquals(EntryState.READY, agg.entry(src.key)?.state)
        now += 60_000
        val done = src.copy(pane = src.pane.copy(status = Status.DONE))
        agg.update(listOf(done))
        agg.applyRead(done, QuestionRead(null, null, timedOut = true))
        assertEquals(EntryState.ANSWERED, agg.entry(src.key)?.state)
    }

    /** The measured wait from a confirmed empty read to no Waiting row. */
    @Test fun answeredElsewhereLeavesWaitingWithinTwoSeconds() {
        var now = 1_000_000L
        val agg = QuestionsAggregator { now }
        val src = QuestionSource("open", "Open", true, Pane("p1", "t1", "w1", "claude", Status.NEEDS_YOU, "", "/work", tabLabel = "one", terminalId = "term"))
        agg.update(listOf(src))
        agg.applyRead(src, QuestionRead(Prompt("Run it?", listOf(Choice("Yes", "1", false))), Any()))
        now += 5_000
        agg.applyRead(src, QuestionRead(null, null))
        assertEquals(EntryState.ANSWERED, agg.entry(src.key)?.state)
        now += 2_000
        agg.update(emptyList())
        assertNull("gone within two seconds of the server showing no question", agg.entry(src.key))
    }

    /** Point 10 in the drawer too: a stale blocked pane shows idle, not a red question mark. */
    @Test fun aStaleBlockedPaneShowsIdleAndCountsForNothing() {
        val rig = QuestionsAllServers2215Test.Rig("claude", cleanupMenu)
        try {
            rig.read()
            assertEquals(EntryState.READY, rig.entry(rig.a)?.state)
            rig.a.frame = resource("/screens/claude/live-2026-11-30-empty/empty.ansi")
            rig.b.frame = resource("/screens/claude/live-2026-11-30-empty/empty.ansi")
            rig.seed(error = null)
            runBlocking { rig.vm.refreshPanes() }
            assertEquals(Status.IDLE, rig.vm.sessions().single { it.server.id == rig.a.id }.status)
            rig.read()
            assertEquals("entry after the list: ${rig.entry(rig.a)?.state}", EntryState.ANSWERED, rig.entry(rig.a)?.state)
            assertEquals("questions: ${rig.vm.visibleQuestions().map { it.state }}", 0, rig.vm.visibleQuestions().count { it.state != EntryState.ANSWERED })
            assertEquals("prose: ${rig.vm.prose.open().size}", 0, rig.vm.prose.open().size)
            assertEquals("waiting: ${rig.vm.waiting.count(null)}", 0, rig.vm.waiting.count(null))
            assertEquals(0, rig.vm.openQuestionCount())
        } finally {
            rig.close()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun AppViewModel.set(name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("${name}\$delegate").apply { isAccessible = true }.get(this) as MutableState<Any?>).value = value
    }

    /** The same case in Chat: herdr still says blocked, the settled screen asks nothing. */
    @Test fun chatHasNoCardForAStaleBlockedPaneThatAsksNothing() {
        val empty = resource("/screens/claude/live-2026-11-30-empty/empty.ansi")
        val f = SuccessiveCardAnswerTest.Fixture("claude", cleanupMenu)
        try {
            f.reconnected()
            f.foreground(true)
            rule.runOnUiThread {
                f.status(Status.NEEDS_YOU)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(f.vm, emptySet<String>())
                f.vm.holdReconnectForTest()
                f.vm.openPane("p1")
            }
            f.readSelectedPane()
            f.readSelectedPane()
            rule.setContent { AgentScreen(f.vm, "p1", readScreen = { f.vm.readPane(it) }) }
            rule.waitForIdle()
            rule.onAllNodesWithTag("card-title").assertCountEquals(1)
            // Answered at the computer: the dialog is gone and herdr keeps its stale blocked status.
            rule.runOnUiThread { f.frame = empty; f.status(Status.NEEDS_YOU) }
            f.readSelectedPane()
            f.readSelectedPane()
            rule.waitForIdle()
            rule.onAllNodesWithTag("card-title").assertCountEquals(0)
        } finally {
            rule.runOnUiThread { f.vm.clearForTest() }
        }
    }
}
