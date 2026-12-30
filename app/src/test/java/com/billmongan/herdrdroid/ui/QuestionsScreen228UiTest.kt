package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.CachedCard
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.StructuredOption
import com.billmongan.herdrdroid.herdr.StructuredQuestion
import com.billmongan.herdrdroid.herdr.StructuredQuestions
import com.billmongan.herdrdroid.herdr.detectPrompt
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

    @Test fun waitingShowsQueuePositionAndFullQuestionOnce() {
        val full = "Should I publish the next release after all checks pass?"
        val screen = """
            |• Queued follow-up inputs
            |
            |  1 of 2
            |  Should I publish the next
            |  release after all checks pass?
            |
            |  › 1. Publish
            |    2. Hold
            |    3. Other
            |
            |  enter submit   ^] skip   shift+→ main prompt   shift+← next question
        """.trimMargin()
        val live = checkNotNull(detectPrompt(screen, false, "codex"))
        val log = StructuredQuestion("call", full, listOf(StructuredOption("Publish"), StructuredOption("Hold")), false, true)
        val card = StructuredQuestions.applyOpen(live, log, "codex")
        assertEquals(full, card.logDisplay?.question)
        val row = entry("laptop", "codex-1", current = true)
        val source = row.source.copy(pane = pane("codex-1", "codex"))
        rule.setContent { list(listOf(row.copy(source = source, prompt = card))) }
        rule.onNodeWithText("Question 1 of 2").assertIsDisplayed()
        rule.onNodeWithText(full).assertIsDisplayed()
        rule.runOnIdle { assertTrue(events.isEmpty()) }
    }

    @Config(qualifiers = "w360dp-h600dp")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun tallQueuedQuestionScrollsFromItsHeadingToTheLastLineAndBack() {
        val start = "Should I publish the next release"
        val full = start + " after " + (1..80).joinToString(", ") { "checking sample $it" } + " and verifying the signature?"
        val screen = """
            |• Queued follow-up inputs
            |
            |  1 of 2
            |  $start…
            |
            |  › 1. Publish
            |    2. Hold
            |    3. Other
            |
            |  enter submit   ^] skip   shift+→ main prompt   shift+← next question
        """.trimMargin()
        val live = checkNotNull(detectPrompt(screen, false, "codex"))
        val log = StructuredQuestion("call", full, listOf(StructuredOption("Publish"), StructuredOption("Hold")), false, true)
        val card = StructuredQuestions.applyOpen(live, log, "codex")
        val row = entry("laptop", "codex-1", current = true)
        val source = row.source.copy(pane = pane("codex-1", "codex"))
        var reading by mutableStateOf(true)
        rule.setContent {
            val state = if (reading) EntryState.READING else EntryState.READY
            list(listOf(row.copy(source = source, prompt = card, state = state, target = if (reading) null else row.target)))
        }
        rule.onNodeWithText(full).assertExists()
        rule.runOnIdle { reading = false }
        val heading = rule.onNodeWithText("Question 1 of 2")
        heading.performScrollTo().assertIsDisplayed()
        val body = rule.onNodeWithText(full)
        val viewport = rule.onNodeWithTag("questions-list").fetchSemanticsNode()
        val top = viewport.positionInRoot.y
        val bottom = top + viewport.size.height
        val first = body.fetchSemanticsNode()
        val startY = first.positionInRoot.y
        val height = first.size.height
        assertTrue("question height $height, viewport $top..$bottom", height > viewport.size.height)
        assertTrue("first line at $startY, viewport $top..$bottom", startY >= top && startY < bottom)
        rule.onNodeWithTag("card-raw-toggle").performScrollTo().assertIsDisplayed()
        val endY = body.fetchSemanticsNode().positionInRoot.y + height
        assertTrue("last line ends at $endY, viewport $top..$bottom", endY > top && endY <= bottom)
        heading.performScrollTo().assertIsDisplayed()
        rule.runOnIdle { assertTrue(events.isEmpty()) }
    }

    @Test fun queuedQuestionShowsOptionsWhileCheckingWithoutSendControls() {
        val prompt = approval.copy(question = "Which build?", choices = listOf(
            com.billmongan.herdrdroid.herdr.Choice("Local", "1", false),
            com.billmongan.herdrdroid.herdr.Choice("Hosted", "2", false)),
            codexQueued = true, codexQuestion = true, selectedAssumed = true)
        val preview = entry("laptop", "codex-1", current = true, state = EntryState.READING, target = null).copy(prompt = prompt)
        rule.setContent { list(listOf(preview)) }
        rule.onNodeWithText("Local").assertIsDisplayed()
        rule.onNodeWithText("Hosted").assertIsDisplayed()
        rule.onNodeWithText("Checking this question…").assertIsDisplayed()
        rule.runOnIdle { assertTrue(events.isEmpty()) }
    }

    @Test fun aSavedQuestionHasNoAnswerControlsAndDisappearsWhenClosedElsewhere() {
        val preview = entry("laptop", "claude-1", current = true, state = EntryState.READING).copy(prompt = approval)
        var rows by mutableStateOf(listOf(preview))
        rule.setContent { list(rows) }
        rule.onNodeWithText("Run npm test?").assertIsDisplayed()
        rule.onNodeWithText("Checking this question…").assertIsDisplayed()
        rule.onNodeWithText("Yes, for this session", substring = true).assertDoesNotExist()
        rule.onNodeWithText("No").assertDoesNotExist()
        rule.onNodeWithText("Esc").assertDoesNotExist()
        rule.runOnIdle { rows = emptyList() }
        rule.onNodeWithText("Run npm test?").assertDoesNotExist()
        rule.runOnIdle { assertTrue(events.isEmpty()) }
    }

    @Test fun anEntryShowsItsAgentServerWaitAndTheCardsOwnAnswers() {
        val e = entry("laptop", "claude-1", current = true)
        rule.setContent { list(listOf(e)) }
        rule.onNodeWithText("claude-1").assertIsDisplayed()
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

    @Test fun optionDescriptionsBelongOnlyToTheConfirmedQuestion() {
        val screen = requireNotNull(javaClass.getResource("/screens/claude/captured-2026-11-13/multi-question.txt")).readText()
        val parsed = requireNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(screen, true, "claude"))
        // Only the cached screen supplies notes here. Descriptions on the prompt survive a cache miss.
        val prompt = parsed.copy(choices = parsed.choices.map { it.copy(description = null) })
        val e = entry("laptop", "claude-1", current = true).copy(prompt = prompt)
        var cached by mutableStateOf(CachedCard(e.source.pane, prompt, screen, now))
        rule.setContent { list(listOf(e), cached = cached) }
        rule.onNodeWithText("Mark 537 resolved now.").assertIsDisplayed()
        rule.onNodeWithText("Leave it for a later pass.").assertIsDisplayed()
        rule.runOnIdle { cached = cached.copy(prompt = approval) }
        rule.onNodeWithText("Mark 537 resolved now.").assertDoesNotExist()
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

    @Test fun anAnsweredEntrySaysSoWithNoButtons() {
        rule.setContent { list(listOf(entry("laptop", "claude-1", current = true, state = EntryState.ANSWERED))) }
        rule.onNodeWithTag("question-answered").assertIsDisplayed()
        rule.onNodeWithText("Yes, for this session", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Open pane").assertDoesNotExist()
    }

    // Robolectric never idles with this wide text field. See NewTmpPane2217UiTest.
    @Config(sdk = [34], qualifiers = "w320dp-h800dp")
    @Test fun writeInNamesTheServerAtSend() {
        val remote = entry("desk", "garden", current = false)
        val typed = TypedAnswer(remote, approval, null)
        rule.setContent {
            list(listOf(entry("laptop", "garden", true), remote))
            TypedAnswerDialog(typed, submitted = false, sending = false, problem = null,
                onDismiss = {}, onSend = { events += it })
        }
        rule.onNodeWithTag("questions-typed").performTextInput("Only here")
        rule.onNodeWithText("Answer garden on Desk").assertIsDisplayed()
        rule.onNodeWithText("Send").performClick()
        rule.runOnIdle { assertEquals(listOf("Only here"), events) }
    }

    @Test fun samePaneOnTwoServersNamesTheAnswerDestination() {
        rule.setContent { list(listOf(entry("laptop", "garden", true), entry("desk", "garden", false))) }
        rule.onNodeWithText("Reply to garden on Laptop").assertExists()
        rule.onNodeWithText("Reply to garden on Desk").assertExists()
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

    @Test fun sharedBlockerComesFirstOnlyOnTheMatchingBoard() {
        fun card(id: String, owner: String, waiting: Boolean = true) = BoardCard(org.json.JSONObject()
            .put("id", id).put("owner", owner).put("status", if (waiting) "waiting" else "waiting-on-user")
            .put("waiting_on", org.json.JSONArray(if (waiting) listOf("design") else emptyList<String>())))
        val cards = listOf(card("design", "garden", false), card("one", "build"), card("two", "test"), card("three", "test"))
        val server = BoardServer("board", cards = cards.associateBy { it.id }, loaded = true, lastSync = now)
        val older = entry("desk", "garden", false, since = now - 500_000)
        val shared = entry("laptop", "garden", true)
        val both = listOf(older, shared)
        fun impact(board: BoardServer) = questionImpact(both, mapOf("laptop" to board), now)
        assertEquals(mapOf(shared.key to ("design" to 2)), impact(server))
        assertTrue(impact(server.copy(available = false)).isEmpty())
        assertTrue(impact(server.copy(lastSync = now - 600_000)).isEmpty())
        assertTrue(impact(server.copy(cards = server.cards - "one")).isEmpty())
        assertTrue(impact(server.copy(cards = server.cards + ("other" to card("other", "garden", false)))).isEmpty())
        fun nicknamed(id: String, tab: String, nickname: String): QuestionEntry {
            val item = entry("laptop", id, true)
            val pane = item.source.pane.copy(tabLabel = nickname, serverTabLabel = tab)
            return item.copy(source = item.source.copy(pane = pane))
        }
        fun ranked(vararg entries: QuestionEntry) = questionImpact(entries.toList(), mapOf("laptop" to server), now)
        val owner = nicknamed("p1", "garden", "review")
        val unrelated = nicknamed("p2", "other", "garden")
        val expected = mapOf(owner.key to ("design" to 2))
        assertEquals(expected, ranked(owner))
        assertEquals(expected, ranked(unrelated, owner))
        assertTrue(ranked(unrelated).isEmpty())
        assertTrue(ranked(owner, nicknamed("p3", "garden", "build")).isEmpty())
        assertTrue(ranked(unrelated, nicknamed("p4", "third", "garden")).isEmpty())

        rule.setContent { list(both, boards = mapOf("laptop" to server)) }
        rule.onNodeWithText("2 agents waiting on design").assertIsDisplayed()
        val first = rule.onNodeWithText("Reply to garden on Laptop").getBoundsInRoot().top
        val second = rule.onNodeWithText("Reply to garden on Desk").getBoundsInRoot().top
        assertTrue(first < second)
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

    /** 2.3.1 (the user: no swiping of question cards): a drag to either side answers nothing and moves nothing. */
    @Test fun aLeftOrRightDragOnACardSendsNothingAndMovesNothing() {
        rule.setContent { list(listOf(entry("laptop", "claude-1", current = true))) }
        rule.waitForIdle()
        fun place() = rule.onNodeWithTag("question-entry").getBoundsInRoot()
        val before = place()
        for (ms in listOf(150L, 800L)) {
            rule.onNodeWithTag("question-entry").performTouchInput { swipeRight(startX = left + 10f, endX = right - 10f, durationMillis = ms) }
            rule.waitForIdle()
            rule.onNodeWithTag("question-entry").performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f, durationMillis = ms) }
            rule.waitForIdle()
            assertEquals(before, place())
        }
        rule.onNodeWithTag("question-note").assertDoesNotExist()
        rule.runOnIdle { assertEquals(emptyList<String>(), events) }
    }

    private val events = mutableListOf<String>()

    @androidx.compose.runtime.Composable
    private fun list(entries: List<QuestionEntry>, cached: CachedCard? = null, boards: Map<String, BoardServer> = emptyMap(),
        carried: (QuestionEntry) -> String? = { null }) = Column {
        QuestionsList(
            entries, now, boards = boards, sending = { false },
            onOpen = { events += "open:${it.source.pane.id}" },
            onPress = { _, _ -> },
            onChoice = { _, _, c -> events += "choice:${c.keys}" },
            onKey = { _, _, k -> events += "key:$k" },
            onType = { _, _, c -> events += "type:${c?.keys}" },
            cachedCard = { cached },
            carriedAnswer = carried,
            onReconnect = { events += "reconnect:$it" },
        )
    }
}
