package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardState
import com.billmongan.herdrdroid.board.BoardStatus
import com.billmongan.herdrdroid.board.ServerBoard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class BoardScreen2210UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    // Robolectric cannot settle dialogs with text fields on wider viewports.
    @Test
    @Config(qualifiers = "w320dp-h1000dp")
    fun createsPhoneCardWithoutAServer() {
        var savedServer: String? = "not called"
        var savedTitle = ""
        rule.setContent {
            BoardScreen(
                state = BoardState(),
                servers = emptyList(),
                onMenu = {}, onBack = {},
                onRefresh = {}, onSync = {}, onRetry = {},
                onSave = { target, card, _ -> savedServer = target; savedTitle = card.title },
                onAddNote = { _, _, _ -> }, onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithText("New card").performClick()
        rule.onNodeWithTag("board-card-title").performTextInput("Sketch outline")
        rule.onNodeWithText("Save card").performClick()
        rule.runOnIdle {
            assertNull(savedServer)
            assertEquals("Sketch outline", savedTitle)
        }
    }

    @Test fun selectsServerAndShowsNoAnswerWithManualRetry() {
        val source = BoardSource("remote", "Shared")
        val waiting = BoardCard("a", "Await review", BoardStatus.WAITING)
        val done = BoardCard("b", "Ready to archive", BoardStatus.DONE)
        val events = mutableListOf<String>()
        rule.setContent {
            BoardScreen(
                state = BoardState(servers = mapOf(source.id to ServerBoard(
                    entries = mapOf(waiting.id to waiting, done.id to done), noAnswer = true,
                ))),
                servers = listOf(source),
                onMenu = {}, onBack = {},
                onRefresh = { events += "refresh:${it.joinToString()}" },
                onSync = { events += "sync:${it.joinToString()}" }, onRetry = { events += "retry:$it" },
                onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithTag("board-tab-server-remote").performClick()
        rule.onNodeWithText("No answer. Showing the cached board.").assertExists()
        rule.onNodeWithText("Retry").performClick()
        rule.onNodeWithContentDescription("Sync board").performClick()
        rule.onNodeWithTag("board-filter-waiting").performClick()
        rule.onNodeWithText("Await review").assertExists()
        rule.onNodeWithText("Ready to archive").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf("refresh:remote", "retry:remote", "sync:remote"), events) }
    }

    @Test fun conflictShowsBothValuesAndSendsTheChosenResolution() {
        val source = BoardSource("remote", "Shared")
        val card = BoardCard("a", "Plan", next = "Check draft")
        val remote = card.copy(next = "Review changes")
        val board = ServerBoard(
            entries = mapOf(card.id to card),
            baseline = mapOf(card.id to remote),
            conflicted = mapOf(card.id to setOf("next")),
        )
        val state = mutableStateOf(BoardState(servers = mapOf(source.id to board)))
        var chosen: List<Any> = emptyList()
        rule.setContent {
            BoardScreen(
                state = state.value,
                servers = listOf(source),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = {}, onRetry = {},
                onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { server, id, field, keepPhone -> chosen = listOf(server, id, field, keepPhone) },
                onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithTag("board-tab-server-remote").performClick()
        rule.onNodeWithText("Plan").performClick()
        rule.onNodeWithText("Phone: Check draft").assertExists()
        rule.onNodeWithText("Server: Review changes").assertExists()
        rule.onNodeWithText("Edit card").assertIsNotEnabled()
        rule.onNodeWithText("Keep server").performClick()
        rule.runOnIdle {
            assertEquals(listOf("remote", "a", "next", false), chosen)
            state.value = BoardState(servers = mapOf(source.id to board.copy(
                entries = mapOf(card.id to remote),
                conflicted = emptyMap(),
            )))
        }
        rule.onNodeWithText("Edit card").assertIsEnabled()
    }

    @Test fun pullingOnTheInitialBoardStartsEveryConfiguredSync() {
        val rounds = mutableListOf<List<String>>()
        rule.setContent {
            BoardScreen(
                state = BoardState(),
                servers = listOf(BoardSource("one", "First"), BoardSource("two", "Second")),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = { rounds += it }, onRetry = {},
                onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> }, onResolve = { _, _, _, _ -> },
                onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(listOf("one", "two")), rounds) }
    }

    @Test fun legacyPhoneDefaultDoesNotDisablePullAfterUpgrade() {
        val rounds = mutableListOf<List<String>>()
        val legacy = SaveableStateRegistry(null) { true }
        val restored = mutableStateOf<SaveableStateRegistry?>(null)
        rule.setContent {
            val registry = restored.value
            if (registry == null) {
                // Model the old two-value default and let Compose produce a keyed bundle.
                CompositionLocalProvider(LocalSaveableStateRegistry provides legacy) {
                    rememberSaveable { mutableStateOf<String?>(null) }
                    rememberSaveable { mutableStateOf(false) }
                }
            } else {
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    BoardScreen(
                        state = BoardState(),
                        servers = listOf(BoardSource("one", "First")),
                        onMenu = {}, onBack = {}, onRefresh = {}, onSync = { rounds += it }, onRetry = {},
                        onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                        onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
                    )
                }
            }
        }
        rule.runOnIdle {
            val saved = legacy.performSave()
            // The missing server ID is null, so Compose only saves the All flag.
            assertEquals(false, (saved.values.single().single() as State<*>).value)
            restored.value = SaveableStateRegistry(saved) { true }
        }
        rule.onNodeWithTag("board-tab-all").assertIsSelected()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(listOf("one")), rounds) }
    }

    @Test fun deliberatePhoneOnlySelectionSurvivesStateRestoration() {
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            BoardScreen(
                state = BoardState(),
                servers = listOf(BoardSource("one", "First")),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = {}, onRetry = {},
                onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithTag("board-tab-phone").performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("board-tab-phone").assertIsSelected()
    }

    @Test fun pullSyncScopesToTheSelectedServerOrAll() {
        val rounds = mutableListOf<List<String>>()
        val exports = mutableListOf<List<String>>()
        rule.setContent {
            BoardScreen(
                state = BoardState(phone = mapOf("a" to BoardCard("a", "Phone task"))),
                servers = listOf(BoardSource("one", "First"), BoardSource("two", "Second")),
                onMenu = {}, onBack = {}, onRefresh = { exports += it }, onSync = { rounds += it },
                onRetry = {}, onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithTag("board-tab-phone").performClick()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.onNodeWithTag("board-tab-server-one").performClick()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.onNodeWithTag("board-tab-all").performClick()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.runOnIdle {
            assertEquals(listOf(listOf("one", "two")), exports)
            assertEquals(listOf(listOf("one"), listOf("one", "two")), rounds)
        }
    }

    @Test fun viewsSeparatePhoneOnlyAndTargetedCardsAndShowSyncTimes() {
        val phone = BoardCard("local", "Keep on phone")
        val queued = BoardCard("queued", "Ready to send")
        val synced = BoardCard("shared", "Already shared")
        val rounds = mutableListOf<List<String>>()
        rule.setContent {
            BoardScreen(
                state = BoardState(
                    phone = mapOf(phone.id to phone, queued.id to queued),
                    phoneTargets = mapOf(queued.id to "one"),
                    servers = mapOf(
                        "one" to ServerBoard(name = "Shared board", entries = mapOf(synced.id to synced),
                            lastSyncedAt = 1_750_000_000_000L),
                        "two" to ServerBoard(name = "Shared board"),
                    ),
                ),
                servers = listOf(
                    BoardSource("one", "First", "This server is unreachable."),
                    BoardSource("two", "Second"),
                    BoardSource("archive", "Archive", syncEnabled = false),
                ),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = { rounds += it }, onRetry = {},
                onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithText("Keep on phone").assertExists()
        rule.onNodeWithText("Ready to send").assertExists()
        rule.onNodeWithText("Already shared").assertExists()
        rule.onNodeWithText("Shared board").assertDoesNotExist()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.onNodeWithTag("board-tab-phone").performClick()
        rule.onNodeWithTag("board-cards").performTouchInput { swipeDown() }
        rule.onNodeWithText("Keep on phone").assertExists()
        rule.onNodeWithText("Ready to send").assertDoesNotExist()
        rule.onNodeWithText("Already shared").assertDoesNotExist()
        rule.onNodeWithTag("board-tab-server-one").performClick()
        rule.onNodeWithText("Keep on phone").assertDoesNotExist()
        rule.onNodeWithText("Ready to send").assertExists()
        rule.onNodeWithText("Already shared").assertExists()
        rule.onNodeWithText("Last synced", substring = true).assertExists()
        rule.onNodeWithTag("board-tab-server-two").performClick()
        rule.onNodeWithText("Never synced").assertExists()
        rule.runOnIdle { assertEquals(listOf(listOf("one", "two")), rounds) }
    }

    @Test
    @Config(qualifiers = "w320dp-h1000dp")
    fun editingAPhoneCardCanAssignItsTargetWithoutMovingIt() {
        val card = BoardCard("a", "Phone task")
        var saved: List<String?> = emptyList()
        rule.setContent {
            BoardScreen(
                state = BoardState(phone = mapOf(card.id to card)),
                servers = listOf(BoardSource("one", "First")),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = {},
                onRetry = {}, onSave = { server, edited, target -> saved = listOf(server, edited.id, target) },
                onAddNote = { _, _, _ -> }, onResolve = { _, _, _, _ -> }, onResolveDuplicate = { _, _, _ -> },
            )
        }
        rule.onNodeWithText("Phone task").performClick()
        rule.onNodeWithText("Edit card").performClick()
        rule.onNodeWithTag("board-target").performClick()
        rule.onNodeWithTag("board-target-one").performClick()
        rule.onNodeWithText("Save card").performClick()
        rule.runOnIdle { assertEquals(listOf(null, "a", "one"), saved) }
    }

    @Test fun aDuplicateShowsAnExplicitLinkChoice() {
        val local = BoardCard("local", "Write draft")
        val remote = BoardCard("remote", "Write draft")
        var selected: List<String?> = emptyList()
        rule.setContent {
            BoardScreen(
                state = BoardState(phone = mapOf(local.id to local), servers = mapOf("one" to ServerBoard(
                    entries = mapOf(remote.id to remote),
                    baseline = mapOf(remote.id to remote),
                    duplicateCandidates = mapOf(local.id to listOf(remote.id)),
                ))),
                servers = listOf(BoardSource("one", "First")),
                onMenu = {}, onBack = {}, onRefresh = {}, onSync = {},
                onRetry = {}, onSave = { _, _, _ -> }, onAddNote = { _, _, _ -> },
                onResolve = { _, _, _, _ -> }, onResolveDuplicate = { server, phone, target ->
                    selected = listOf(server, phone, target)
                },
            )
        }
        rule.onNodeWithTag("board-tab-server-one").performClick()
        rule.onNodeWithText("Conflicts to resolve").assertExists()
        rule.onNodeWithText("Create separately").assertExists()
        rule.runOnIdle { assertEquals(emptyList<String?>(), selected) }
        rule.onNodeWithText("Link to Write draft").performClick()
        rule.runOnIdle { assertEquals(listOf("one", "local", "remote"), selected) }
    }

}
