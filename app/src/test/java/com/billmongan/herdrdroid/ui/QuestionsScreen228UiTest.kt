package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.AppViewModel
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

/** 2.2.8: the drawer's Questions item and badge, and the Questions view's entries. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class QuestionsScreen228UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val now = 10_000_000L
    private fun pane(id: String, agent: String = "claude") =
        Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/work", tabLabel = id, terminalId = "t-$id")
    private val approval = Prompt("Run npm test?", listOf(Choice("Yes", "1", false), Choice("Yes, for this session", "2", false), Choice("No", "3", false)), selected = "1")
    private fun entry(server: String, id: String, current: Boolean, state: EntryState = EntryState.READY, target: Any? = Any(), since: Long = now - 240_000) =
        QuestionEntry(QuestionSource(server, server.replaceFirstChar { it.uppercase() }, current, pane(id)), state, since,
            prompt = approval.takeIf { state == EntryState.READY }, target = target.takeIf { state == EntryState.READY })

    @Test fun theDrawerItemShowsNoBadgeAtZeroAndTheCountOtherwise() {
        var count by mutableStateOf(0)
        var taps = 0
        rule.setContent { QuestionsDrawerItem(count, selected = false) { taps++ } }
        rule.onNodeWithText("Waiting on you").assertIsDisplayed()
        rule.onNodeWithTag("drawer-questions-badge").assertDoesNotExist()
        rule.onNodeWithContentDescription("Waiting on you, nothing").assertIsDisplayed()
        count = 3
        rule.waitForIdle()
        // Robolectric's display check misses this badge although it is laid out with a size: check that directly.
        val badge = rule.onNodeWithTag("drawer-questions-badge", useUnmergedTree = true).assertExists().assertTextEquals("3").getBoundsInRoot()
        assertTrue(badge.right > badge.left && badge.bottom > badge.top)
        rule.onNodeWithContentDescription("Waiting on you, 3").performClick()
        rule.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun noEntriesSaysNothingIsWaiting() {
        rule.setContent { list(emptyList()) }
        rule.onNodeWithText("Nothing is waiting").assertIsDisplayed()
    }

    @Test fun anEntryShowsItsAgentServerWaitAndTheCardsOwnAnswers() {
        val e = entry("laptop", "claude-1", current = true)
        rule.setContent { list(listOf(e)) }
        rule.onNodeWithText("Laptop · first seen 4m ago").assertIsDisplayed()
        rule.onNodeWithText("Run npm test?").assertIsDisplayed()
        rule.onNodeWithText("Yes, for this session", substring = true).assertIsDisplayed()
        rule.onNodeWithText("No", substring = false).assertIsDisplayed()
        rule.onNodeWithText("No").performClick()
        rule.onNodeWithText("Esc").performClick()
        // 2.2.17 safe-answers: a choice prompt offers no unbound "Type a different answer".
        rule.onNodeWithText("Type a different answer").assertDoesNotExist()
        rule.onNodeWithContentDescription("claude-1 on Laptop", substring = true).performClick()
        rule.runOnIdle {
            assertEquals(listOf("choice:3", "key:esc", "open:claude-1"), events)
        }
    }

    @Test fun anEntryOnAServerThatIsNotConnectedSaysWhyAndOffersReconnectAndOpenPane() {
        val e = entry("desk", "codex-2", current = false, target = null)
        rule.setContent { list(listOf(e)) }
        rule.onNodeWithTag("question-why").assertIsDisplayed()
        rule.onNodeWithText("Desk isn't connected right now", substring = true).assertIsDisplayed()
        // 2.2.20: an answer given now waits for the connection.
        rule.onNodeWithText("No", substring = false).performScrollTo().performClick()
        rule.onNodeWithTag("question-reconnect").performClick()
        rule.onNodeWithText("Open pane").performClick()
        rule.runOnIdle { assertEquals(listOf("choice:3", "reconnect:desk", "open:codex-2"), events) }
    }

    @Test fun anEntryOnAConnectedOtherServerIsAnsweredInPlace() {
        val e = entry("desk", "codex-2", current = false)
        rule.setContent { list(listOf(e)) }
        rule.onNodeWithTag("question-why").assertDoesNotExist()
        rule.onNodeWithText("No").performClick()
        rule.runOnIdle { assertEquals(listOf("choice:3"), events) }
    }

    @Test fun aServerThatIsNotConnectedShowsItsReasonAndReconnect() {
        rule.setContent { list(emptyList(), problems = listOf(AppViewModel.ServerProblem("desk", "Desk", "Connection refused"))) }
        rule.onNodeWithText("Desk isn't connected").assertIsDisplayed()
        rule.onNodeWithText("Connection refused").assertIsDisplayed()
        rule.onNodeWithTag("server-reconnect").performClick()
        rule.runOnIdle { assertEquals(listOf("reconnect:desk"), events) }
    }

    @Test fun anAnsweredEntrySaysSoWithNoButtons() {
        rule.setContent { list(listOf(entry("laptop", "claude-1", current = true, state = EntryState.ANSWERED))) }
        rule.onNodeWithTag("question-answered").assertIsDisplayed()
        rule.onNodeWithText("Yes, for this session", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Open pane").assertDoesNotExist()
    }

    @Test fun entriesShowServerBadgeLabels() {
        rule.setContent { list(listOf(entry("laptop", "a", true), entry("desk", "b", false, target = null))) }
        rule.onNodeWithText("LAPTOP").assertIsDisplayed()
        rule.onNodeWithText("DESK").assertExists()
    }

    @Test fun theQuestionsEntryShowsAndTapsTheCarriedChoice() {
        val shown = entry("laptop", "claude-1", current = true)
        rule.setContent { list(listOf(shown)) { "No" } }
        rule.onNodeWithTag("card-carried").assertExists()
        rule.onNodeWithText("No", substring = false).performClick()
        rule.runOnIdle { assertEquals(listOf("choice:3"), events) }
    }

    @Test fun swipeRightSendsTheAllowChoiceAndSwipeLeftSendsTheDenyChoice() {
        assertEquals("Yes", swipeAnswer(SwipeToDismissBoxValue.StartToEnd, approval)?.label)
        assertEquals("No", swipeAnswer(SwipeToDismissBoxValue.EndToStart, approval)?.label)
    }

    /**
     * H2 + Low: swipe dispatches onChoice but returns false so a refused card stays visible;
     * unsupported direction records a row note. The UI-level SwipeToDismissBox drag wiring is
     * covered by [uiSwipeGestureOnQuestionEntryCardDispatchesAllowAndDeny].
     */
    @Test fun swipeConfirmReturnsFalseOnDispatchAndNotesUnsupportedDirection() {
        val ready = entry("laptop", "claude-1", current = true)
        val dispatched = mutableListOf<Choice>()
        val notes = mutableListOf<String>()
        val dismissed = confirmSwipeChange(
            value = SwipeToDismissBoxValue.StartToEnd,
            entry = ready,
            prompt = approval,
            sending = false,
            onChoice = { _, c -> dispatched += c },
            onRejected = { notes += it },
        )
        assertEquals("swipe must return false so the feed controls removal after refusal", false, dismissed)
        assertEquals(listOf("Yes"), dispatched.map { it.label })
        assertTrue(notes.isEmpty())

        // Card with only an allow choice: swiping left must send nothing and explain why via a row note.
        val allowOnly = Prompt("Continue?", listOf(Choice("Yes", "1", false), Choice("Later", "2", false)))
        dispatched.clear()
        val leftDismissed = confirmSwipeChange(
            value = SwipeToDismissBoxValue.EndToStart,
            entry = ready.copy(prompt = allowOnly),
            prompt = allowOnly,
            sending = false,
            onChoice = { _, c -> dispatched += c },
            onRejected = { notes += it },
        )
        assertEquals(false, leftDismissed)
        assertTrue(dispatched.isEmpty())
        assertEquals(1, notes.size)
        assertTrue("row note must explain why nothing was sent: ${notes.single()}", notes.single().contains("deny", ignoreCase = true))

        // Settled, sending, or non-READY must neither dispatch nor emit a note.
        notes.clear()
        assertEquals(false, confirmSwipeChange(SwipeToDismissBoxValue.Settled, ready, allowOnly, sending = false, onChoice = { _, c -> dispatched += c }, onRejected = { notes += it }))
        assertEquals(false, confirmSwipeChange(SwipeToDismissBoxValue.StartToEnd, ready, approval, sending = true, onChoice = { _, c -> dispatched += c }, onRejected = { notes += it }))
        assertEquals(false, confirmSwipeChange(SwipeToDismissBoxValue.StartToEnd, ready.copy(state = EntryState.ANSWERED), approval, sending = false, onChoice = { _, c -> dispatched += c }, onRejected = { notes += it }))
        assertTrue(dispatched.isEmpty())
        assertTrue(notes.isEmpty())
    }

    /** Acceptance: visible inbox rows stay oldest-first across servers without regrouping and preserve non-READY status rows. */
    @Config(qualifiers = "w420dp-h2400dp")
    @Test fun visibleRowsStayOldestFirstAcrossTwoServersAndKeepStatusRows() {
        val remoteOld = entry("desk", "remote-old", current = false, since = now - 600_000)
        val localMid = entry("laptop", "local-mid", current = true, since = now - 300_000)
        val remoteReading = entry("desk", "remote-reading", current = false, state = EntryState.READING, since = now - 60_000)
        rule.setContent { list(listOf(remoteOld, localMid, remoteReading)) }
        val remoteOldTop = rule.onNodeWithContentDescription("remote-old on Desk", substring = true).getBoundsInRoot().top
        val localMidTop = rule.onNodeWithContentDescription("local-mid on Laptop", substring = true).getBoundsInRoot().top
        val remoteReadingTop = rule.onNodeWithContentDescription("remote-reading on Desk", substring = true).getBoundsInRoot().top
        assertTrue("older remote approval ($remoteOldTop) must appear above newer local ($localMidTop)", remoteOldTop < localMidTop)
        assertTrue("newer local approval ($localMidTop) must appear above newest remote reading row ($remoteReadingTop)", localMidTop < remoteReadingTop)
    }

    /** UI-level gesture check: drives a fast drag through QuestionEntryCard's SwipeToDismissBox. */
    @Test fun uiSwipeGestureOnQuestionEntryCardDispatchesAllowAndDeny() {
        val card = entry("laptop", "claude-1", current = true)
        rule.setContent { list(listOf(card)) }
        rule.waitForIdle()
        rule.onNodeWithTag("question-entry").performTouchInput {
            swipeRight(startX = left + 10f, endX = right - 10f, durationMillis = 150)
        }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(listOf("choice:1"), events) }
        rule.onNodeWithTag("question-entry").performTouchInput {
            swipeLeft(startX = right - 10f, endX = left + 10f, durationMillis = 150)
        }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(listOf("choice:1", "choice:3"), events) }
    }

    /**
     * Delta review M1: if the prompt or target in the same row changes between pointer-up and
     * swipe settlement, the swipe begun on prompt A must NOT dispatch prompt B's Allow choice.
     */
    @Test fun uiSwipeReplacedPromptOnPointerUpDoesNotAnswerTheNewPrompt() {
        val targetA = Any()
        val targetB = Any()
        val promptA = Prompt("Run ls?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)), selected = "1")
        val promptB = Prompt("Delete tree?", listOf(Choice("Yes", "9", false), Choice("No", "8", false)), selected = "1")
        val answered = mutableListOf<Pair<String, String>>()
        var current by mutableStateOf(entry("laptop", "claude-1", current = true, target = targetA).copy(prompt = promptA))
        rule.setContent {
            Column {
                QuestionsList(
                    entries = listOf(current), now = now, sending = { false },
                    onOpen = {},
                    onPress = { _, down ->
                        // Prompt replaces on pointer-up before swipe settles.
                        if (!down && current.prompt == promptA) {
                            current = current.copy(prompt = promptB, target = targetB)
                        }
                    },
                    onChoice = { _, p, c -> answered += p.question to c.keys },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("question-entry").performTouchInput {
            swipeRight(startX = left + 10f, endX = right - 10f, durationMillis = 150)
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue(
                "swipe begun on promptA must never answer promptB after replacement: $answered",
                answered.none { it.first == promptB.question || it.second == "9" },
            )
        }
    }

    private data class TestCardTarget(val serverId: String, val paneId: String)

    /**
     * Delta review H1: a no-change feed refresh rebuilds a fresh data-class CardTarget instance
     * with equal fields; swipe must still dispatch. A real target change must refuse dispatch.
     */
    @Test fun uiSwipeAfterNoChangeRefreshRebuildingTargetStillDispatches() {
        val initialTarget = TestCardTarget("laptop", "claude-1")
        var current by mutableStateOf(entry("laptop", "claude-1", current = true, target = initialTarget))
        rule.setContent { list(listOf(current)) }
        rule.waitForIdle()
        // Start a drag, then simulate QuestionsAggregator publishing a no-change refresh with a
        // fresh equal CardTarget instance and incremented readAt so mutableStateOf recomposes
        // latestEntry while key(e.key, prompt, e.target) keeps pinnedTarget via ==.
        rule.onNodeWithTag("question-entry").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(left + 10f, centerY))
            moveTo(androidx.compose.ui.geometry.Offset(left + width * 0.25f, centerY))
        }
        current = current.copy(target = TestCardTarget("laptop", "claude-1"), readAt = current.readAt + 1_000L)
        rule.waitForIdle()
        rule.onNodeWithTag("question-entry").performTouchInput {
            moveTo(androidx.compose.ui.geometry.Offset(right - 10f, centerY))
            up()
        }
        rule.waitForIdle()
        rule.runOnIdle { assertEquals(listOf("choice:1"), events) }
    }

    @Test fun uiSwipeAfterRealTargetChangeIsRefused() {
        val targetA = TestCardTarget("laptop", "claude-1")
        val targetB = TestCardTarget("laptop", "claude-2")
        val entryA = entry("laptop", "claude-1", current = true, target = targetA)
        val directDispatched = mutableListOf<String>()
        // Same-frame confirm gate: equal rebuilt target dispatches, different target is refused.
        confirmSwipeChange(
            value = SwipeToDismissBoxValue.StartToEnd,
            entry = entryA.copy(target = TestCardTarget("laptop", "claude-1")),
            prompt = approval,
            sending = false,
            onChoice = { _, c -> directDispatched += c.keys },
            onRejected = {},
            expectedPrompt = approval,
            expectedTarget = targetA,
        )
        assertEquals(listOf("1"), directDispatched)
        directDispatched.clear()
        confirmSwipeChange(
            value = SwipeToDismissBoxValue.StartToEnd,
            entry = entryA.copy(target = targetB),
            prompt = approval,
            sending = false,
            onChoice = { _, c -> directDispatched += c.keys },
            onRejected = {},
            expectedPrompt = approval,
            expectedTarget = targetA,
        )
        assertTrue("confirmSwipeChange must refuse a changed target: $directDispatched", directDispatched.isEmpty())

        // UI-level: mirror the equal-refresh positive control with prompt and row key held constant,
        // publishing a different target mid-drag (at 25%, well below settle threshold), synchronizing
        // recomposition, finishing the drag, and asserting zero dispatches.
        var current by mutableStateOf(entryA)
        val uiDispatched = mutableListOf<String>()
        rule.setContent {
            Column {
                QuestionsList(
                    entries = listOf(current), now = now, sending = { false },
                    onOpen = {},
                    onPress = { _, _ -> },
                    onChoice = { _, _, c -> uiDispatched += c.keys },
                    onKey = { _, _, _ -> },
                    onType = { _, _, _ -> },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("question-entry").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(left + 10f, centerY))
            moveTo(androidx.compose.ui.geometry.Offset(left + width * 0.25f, centerY))
        }
        current = current.copy(target = targetB, readAt = current.readAt + 1_000L)
        rule.waitForIdle()
        rule.onNodeWithTag("question-entry").performTouchInput {
            moveTo(androidx.compose.ui.geometry.Offset(right - 10f, centerY))
            up()
        }
        rule.waitForIdle()
        rule.runOnIdle {
            assertTrue("swipe after a real target change mid-drag must be refused: $uiDispatched", uiDispatched.isEmpty())
        }
    }

    private val events = mutableListOf<String>()

    @androidx.compose.runtime.Composable
    private fun list(entries: List<QuestionEntry>, problems: List<AppViewModel.ServerProblem> = emptyList(),
        carried: (QuestionEntry) -> String? = { null }) = Column {
        QuestionsList(
            entries, now, sending = { false },
            onOpen = { events += "open:${it.source.pane.id}" },
            onPress = { _, _ -> },
            onChoice = { _, _, c -> events += "choice:${c.keys}" },
            onKey = { _, _, k -> events += "key:$k" },
            onType = { _, _, c -> events += "type:${c?.keys}" },
            carriedAnswer = carried,
            serverProblems = problems, onReconnect = { events += "reconnect:$it" },
        )
    }
}
