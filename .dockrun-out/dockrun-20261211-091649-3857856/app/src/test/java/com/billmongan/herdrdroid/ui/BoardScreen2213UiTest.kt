package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.Server
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.board.BoardSetupKind
import com.billmongan.herdrdroid.board.BoardSetupStatus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.13: the Board page lists every saved server without a board, with its state and action. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class BoardScreen2213UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val rows = listOf(
        BoardSetupRow("fresh", "Fresh", "editor", BoardSetupKind.NO_PLUGIN),
        BoardSetupRow("linked", "Linked", "editor", BoardSetupKind.PLUGIN_NO_BOARD),
        BoardSetupRow("stored", "Stored", "editor", BoardSetupKind.EXISTING_STORE),
        BoardSetupRow("core", "Core", "editor", BoardSetupKind.CORE),
        BoardSetupRow("away", "Away", "editor", BoardSetupKind.OFFLINE),
    )

    private fun show(
        setupRows: List<BoardSetupRow>, setups: MutableList<BoardSetupRow> = mutableListOf(),
        refreshes: MutableList<List<String>> = mutableListOf(), sources: List<BoardSource> = emptyList(),
        dismissed: MutableList<String> = mutableListOf(),
    ) {
        rule.setContent {
            BoardScreen(
                servers = sources, state = sources.associate { it.id to BoardServer(it.id + "-store") },
                onMenu = {}, onBack = {}, onRefresh = { refreshes += it },
                onDetail = { _, _ -> null }, onCreate = { _, _ -> },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                setupRows = setupRows, onSetup = { setups += it }, onDismissSetup = { dismissed += it },
            )
        }
    }

    @Test fun everyBoardlessServerShowsItsStateAndOnlyRealActions() {
        show(rows)
        rule.onNodeWithText("Servers without a board").assertExists()
        rule.onNodeWithText("No servers have the Board plugin.").assertDoesNotExist()
        rule.onNodeWithTag("board-setup-state-fresh").assertTextEquals("No Board plugin")
        rule.onNodeWithTag("board-setup-state-linked").assertTextEquals("Plugin installed, no board")
        rule.onNodeWithTag("board-setup-state-stored").assertTextEquals("Existing board found")
        rule.onNodeWithTag("board-setup-fresh").assertTextEquals("Install plugin and create board")
        rule.onNodeWithTag("board-setup-linked").assertTextEquals("Create board")
        rule.onNodeWithTag("board-setup-stored").assertTextEquals("Use existing board")
        rule.onNodeWithTag("board-setup-state-core").assertTextEquals(BoardSetupKind.CORE.label)
        rule.onNodeWithTag("board-setup-state-away").assertTextEquals(BoardSetupKind.OFFLINE.label)
        rule.onNodeWithTag("board-setup-core").assertDoesNotExist()
        rule.onNodeWithTag("board-setup-away").assertDoesNotExist()
    }

    @Test fun eachActionAsksForConfirmationBeforeRunning() {
        val setups = mutableListOf<BoardSetupRow>()
        show(rows, setups)
        rule.onNodeWithTag("board-setup-stored").performClick()
        rule.onNodeWithText("Use existing board?").assertExists()
        rule.onNodeWithText("nothing is overwritten or reinitialized", substring = true).assertExists()
        rule.runOnIdle { assertEquals(emptyList<BoardSetupRow>(), setups) }
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Use existing board?").assertDoesNotExist()
        rule.runOnIdle { assertEquals(emptyList<BoardSetupRow>(), setups) }

        for ((id, title) in listOf("stored" to "Use existing board?", "fresh" to "Install plugin and create board?",
            "linked" to "Create board?")) {
            rule.onNodeWithTag("board-setup-$id").performClick()
            rule.onNodeWithText(title).assertExists()
            rule.onNodeWithTag("board-setup-confirm").performClick()
        }
        rule.runOnIdle { assertEquals(listOf("stored", "fresh", "linked"), setups.map { it.id }) }
    }

    @Test fun aConfirmationRunsTheOfferTheDialogShowed() {
        val connection = Any()
        val setups = mutableListOf<BoardSetupRow>()
        val shown = mutableStateOf(listOf(BoardSetupRow("s", "S", "editor", BoardSetupKind.NO_PLUGIN, connection = connection)))
        rule.setContent {
            BoardScreen(
                servers = emptyList(), state = emptyMap(), onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null }, onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> },
                onResolve = { _, _, _ -> }, setupRows = shown.value, onSetup = { setups += it },
            )
        }
        rule.onNodeWithTag("board-setup-s").performClick()
        rule.onNodeWithText("Install plugin and create board?").assertExists()
        // The server now offers to use its existing board while the dialog is still open.
        rule.runOnIdle { shown.value = listOf(BoardSetupRow("s", "S", "editor", BoardSetupKind.EXISTING_STORE, connection = connection)) }
        rule.onNodeWithText("Install plugin and create board?").assertExists()
        rule.onNodeWithTag("board-setup-confirm").performClick()
        // What reaches the view model is the offer that was confirmed, so it can reject a changed offer.
        rule.runOnIdle {
            assertEquals(listOf(BoardSetupKind.NO_PLUGIN), setups.map { it.kind })
            assertEquals(listOf(connection), setups.map { it.connection })
        }
    }

    @Test fun progressReplacesTheActionAndAFinishedSetupCanBeDismissed() {
        val dismissed = mutableListOf<String>()
        show(listOf(
            BoardSetupRow("fresh", "Fresh", "editor", BoardSetupKind.NO_PLUGIN,
                BoardSetupStatus("Checking Herdr and its plugin inventory", running = true)),
            BoardSetupRow("stored", "Stored", "editor", BoardSetupKind.EXISTING_STORE,
                BoardSetupStatus("Verified the existing board (348 cards). Open Board to use it.")),
        ), dismissed = dismissed)
        rule.onNodeWithText("Checking Herdr and its plugin inventory").assertExists()
        rule.onNodeWithTag("board-setup-fresh").assertDoesNotExist()
        rule.onNodeWithText("Verified the existing board (348 cards). Open Board to use it.").assertExists()
        rule.onNodeWithText("Dismiss").performClick()
        rule.runOnIdle { assertEquals(listOf("stored"), dismissed) }
    }

    @Test fun boardsAndBoardlessServersShareThePageAndRefresh() {
        val refreshes = mutableListOf<List<String>>()
        show(listOf(rows[2]), refreshes = refreshes, sources = listOf(BoardSource("home", "Home", online = true)))
        rule.onNodeWithTag("board-server-home").assertExists()
        rule.onNodeWithTag("board-setup-row-stored").assertExists()
        rule.onNodeWithTag("board-refresh").performClick()
        rule.runOnIdle { assertEquals(listOf(setOf("home", "stored")), refreshes.map { it.toSet() }) }
        // A server tab shows only that board; the boardless servers stay on All.
        rule.onNodeWithTag("board-server-home").performClick()
        rule.onNodeWithText("Servers without a board").assertDoesNotExist()
    }

    @Test fun savedBoardTakesPrecedenceOverCreateOffer() {
        val refreshes = mutableListOf<List<String>>()
        show(
            listOf(rows[1], rows[0]), refreshes = refreshes,
            sources = listOf(BoardSource("linked", "Linked", online = false)),
        )
        rule.onNodeWithTag("board-server-linked").assertExists()
        rule.onNodeWithTag("board-setup-row-linked").assertDoesNotExist()
        rule.onNodeWithTag("board-setup-linked").assertDoesNotExist()
        rule.onNodeWithTag("board-setup-fresh").assertExists()
        rule.onNodeWithTag("board-refresh").performClick()
        rule.runOnIdle { assertEquals(listOf(listOf("linked", "fresh")), refreshes) }
    }

    @Test fun withNothingAtAllThePageSaysSo() {
        show(emptyList())
        rule.onNodeWithText("No servers have the Board plugin.").assertExists()
    }

    @Test fun aSavedServerThatIsNotConnectedIsListedNotHidden() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(name = "Sample", host = "example.invalid", port = 22, user = "editor", herdrPath = "herdr")
        try {
            vm.saveServer(server)
            rule.runOnIdle {
                assertEquals(listOf(BoardSetupRow(server.id, server.label, "editor", BoardSetupKind.OFFLINE)), vm.boardSetupRows())
                // Nothing to set up yet, so the Board page stays out of the menu.
                assertEquals(false, vm.boardPageAvailable)
            }
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun anOfferThatIsNoLongerCurrentShowsNoButton() {
        show(listOf(BoardSetupRow("fresh", "Fresh", "editor", BoardSetupKind.NO_PLUGIN, actionable = false)))
        rule.onNodeWithTag("board-setup-state-fresh").assertExists()
        rule.onNodeWithTag("board-setup-fresh").assertDoesNotExist()
    }
}
