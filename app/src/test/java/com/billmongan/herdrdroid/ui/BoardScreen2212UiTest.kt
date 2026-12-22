package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardDetail
import com.billmongan.herdrdroid.board.BoardEdit
import com.billmongan.herdrdroid.board.BoardEditKind
import com.billmongan.herdrdroid.board.BoardServer
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class BoardScreen2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun pullingOnTheListRefreshesAllThenOnlyTheSelectedBoard() {
        val refreshes = mutableListOf<List<String>>()
        val first = card("sketch", "Sketch layout", "doing")
        val second = card("review", "Review layout", "review")
        val done = card("complete", "Build layout", "done")
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First"), BoardSource("two", "Second")),
                state = mapOf(
                    "one" to BoardServer("first-store", cards = mapOf(first.id to first)),
                    "two" to BoardServer("second-store", cards = mapOf(second.id to second, done.id to done)),
                ),
                onMenu = {}, onBack = {}, onRefresh = { refreshes += it },
                onDetail = { _, _ -> null }, onCreate = { _, _ -> },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }

        rule.onNodeWithText(first.title).assertExists()
        rule.onNodeWithText(second.title).assertExists()
        rule.onNodeWithTag("board-list").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(setOf("one", "two")), refreshes.map { it.toSet() }) }

        rule.onNodeWithTag("board-server-two").performClick()
        rule.onNodeWithText(first.title).assertDoesNotExist()
        rule.onNodeWithText(second.title).assertExists()
        rule.onNodeWithTag("board-list").performTouchInput { swipeDown() }
        rule.runOnIdle { assertEquals(listOf(setOf("one", "two"), setOf("two")), refreshes.map { it.toSet() }) }

        rule.onNodeWithTag("board-status-filter").performClick()
        rule.onNodeWithText("Doing").performClick()
        rule.onNodeWithText(done.title).assertDoesNotExist()
        rule.onNodeWithTag("board-status-filter").performClick()
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText(second.title).assertDoesNotExist()
        rule.onNodeWithText(done.title).assertExists()
    }

    @Test fun tappingADependentOpensItsDetailOnTheSameBoard() {
        val opened = mutableListOf<Pair<String, String>>()
        val primary = card("sketch", "Sketch layout", "doing")
        val dependent = card("review", "Review the layout", "review")
        dependent.data.put("depends_on", JSONArray(listOf(primary.id)))
        val details = mapOf(
            primary.id to BoardDetail(primary, listOf(dependent), emptyList(), emptyList()),
            dependent.id to BoardDetail(dependent, emptyList(), emptyList(), emptyList()),
        )
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to BoardServer("first-store", cards = mapOf(primary.id to primary))),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { server, id ->
                    opened += server to id
                    details[id]
                },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> },
                onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }

        rule.onNodeWithText(primary.title).performClick()
        rule.onNodeWithText(dependent.title, substring = true).performClick()
        rule.runOnIdle {
            assertEquals(listOf("one" to primary.id, "one" to dependent.id), opened)
        }
        rule.onNodeWithText("Back to card").performClick()
        rule.onNodeWithText(primary.title).assertExists()
        rule.onNodeWithText("Blocking").assertExists()
    }

    @Test fun aLiveUnlinkRemovesTheDependentWithoutChangingTheOpenCard() {
        val primary = card("sketch", "Sketch layout", "doing")
        val dependent = card("review", "Review the layout", "review")
        dependent.data.put("depends_on", JSONArray(listOf(primary.id)))
        val current = mutableStateOf(BoardServer("first-store", loaded = true,
            cards = listOf(primary, dependent).associateBy(BoardCard::id)))
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = mapOf("one" to current.value),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> BoardDetail(primary, listOf(dependent), emptyList(), emptyList()) },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }
        rule.onNodeWithText(primary.title).performClick()
        rule.onNodeWithText(dependent.title).assertExists()
        rule.runOnIdle {
            current.value = current.value.copy(cards = current.value.cards +
                (dependent.id to card(dependent.id, dependent.title, dependent.status)))
        }
        rule.onNodeWithText(dependent.title).assertDoesNotExist()
        rule.onNodeWithText(primary.title).assertExists()
    }

    @Test fun newerCachedTitleWinsDuringRefreshAndFailedRefreshKeepsFullDetail() {
        val old = card("item", "Original title", "doing").withRev("a")
        val newer = card("item", "Current title", "doing").withRev("b")
        val notes = JSONArray().put(JSONObject().put("text", "Previously loaded full note"))
        val full = BoardCard(JSONObject(old.data.toString()).put("notes", notes))
        val state = mutableStateOf(boardWith(old))
        val refresh = CompletableDeferred<BoardDetail?>()
        rule.setContent {
            DetailBoard(state.value, onDetail = { _, _ ->
                if (state.value.cards.getValue("item").rev == old.rev)
                    BoardDetail(full, emptyList(), emptyList(), listOf(JSONObject().put("subject", "Initial card edit")))
                else refresh.await()
            })
        }
        rule.onNodeWithText(old.title).performClick()
        rule.onNodeWithText("Previously loaded full note").assertExists()
        rule.runOnIdle { state.value = boardWith(newer) }
        rule.onNodeWithText(newer.title).assertExists()
        rule.onNodeWithText(old.title).assertDoesNotExist()
        rule.runOnIdle { refresh.complete(null) }
        rule.onNodeWithText(newer.title).assertExists()
        rule.onNodeWithText("Previously loaded full note").assertExists()
        rule.onNodeWithText("Initial card edit", substring = true).assertExists()
    }

    @Test fun conflictShowsReadableValuesBeforeLongHistoryAndResolvesOnThisBoard() {
        val base = card("item", "Old title", "doing").withRev("a")
        val current = card("item", "Server title", "doing").withRev("b")
        val conflict = BoardEdit(
            "conflict-token", BoardEditKind.Update, current.id, base.rev,
            JSONObject().put("title", "Phone title"), issue = "Card changed", current = current, base = base, conflict = true,
        )
        val resolved = mutableListOf<Triple<String, String, Boolean>>()
        rule.setContent {
            DetailBoard(
                boardWith(current).copy(edits = listOf(conflict)),
                onDetail = { _, _ -> BoardDetail(current, emptyList(), emptyList(), List(40) { JSONObject().put("subject", "History item ${it + 1}") }) },
                onResolve = { server, token, keep -> resolved += Triple(server, token, keep) },
            )
        }
        rule.onNodeWithText(current.title).performClick()
        rule.onNodeWithText("Conflicting edit").assertExists()
        rule.onNodeWithText("Phone Title: Phone title").assertExists()
        rule.onNodeWithText("Server Title: Server title").assertExists()
        rule.onNodeWithText("Original Title: Old title").assertExists()
        rule.onNodeWithText("Keep phone change").performClick()
        rule.runOnIdle { assertEquals(listOf(Triple("one", conflict.token, true)), resolved) }
    }

    @Test fun replacedStoreShowsDiscardForAnOrdinaryQueuedEditOnTheList() {
        val current = card("item", "Original card", "doing").withRev("a")
        val edit = BoardEdit("queued-edit", BoardEditKind.Note, current.id, null,
            JSONObject().put("text", "Queued note"))
        val resolved = mutableListOf<Triple<String, String, Boolean>>()
        rule.setContent {
            DetailBoard(boardWith(current).copy(edits = listOf(edit), replaced = true), onDetail = { _, _ -> null },
                onResolve = { server, token, keep -> resolved += Triple(server, token, keep) })
        }
        rule.onNodeWithText("Change for the original board").assertExists()
        rule.onNodeWithText("Keep phone change").assertDoesNotExist()
        rule.onNodeWithText("Retry change").assertDoesNotExist()
        rule.onNodeWithText("New card").assertDoesNotExist()
        rule.onNodeWithText("Discard change").performClick()
        rule.runOnIdle { assertEquals(listOf(Triple("one", edit.token, false)), resolved) }
    }

    @Test fun sameIdReplacementDoesNotShowTheEarlierCardsLoadedDetails() {
        val original = card("item", "Original", "doing").withRev("a").withIncarnation("original-card")
        val replacement = card("item", "Replacement", "doing").withRev("a").withIncarnation("replacement-card")
        val oldDetail = BoardCard(JSONObject(original.data.toString())
            .put("notes", JSONArray().put(JSONObject().put("text", "Previous card note"))))
        val state = mutableStateOf(boardWith(original))
        rule.setContent {
            DetailBoard(state.value, onDetail = { _, _ ->
                if (state.value.cards.getValue("item").incarnation == original.incarnation)
                    BoardDetail(oldDetail, emptyList(), emptyList(), emptyList())
                else null
            })
        }
        rule.onNodeWithText(original.title).performClick()
        rule.onNodeWithText("Previous card note").assertExists()
        rule.runOnIdle { state.value = boardWith(replacement) }
        rule.onNodeWithText(replacement.title).assertExists()
        rule.onNodeWithText("Previous card note").assertDoesNotExist()
    }

    @Test fun anIncarnationConflictOnlyOffersDiscardEvenWhenTheNewCardHasARevision() {
        val current = card("item", "Replacement card", "doing").withRev("b").withIncarnation("replacement-card")
        val edit = BoardEdit("note-token", BoardEditKind.Note, current.id, null,
            JSONObject().put("text", "Draft note"), issue = "The original card is gone.", current = current,
            conflict = true, incarnation = "original-card", hardConflict = true)
        val resolved = mutableListOf<Boolean>()
        rule.setContent {
            DetailBoard(boardWith(current).copy(edits = listOf(edit)), onDetail = { _, _ -> null },
                onResolve = { _, _, keep -> resolved += keep })
        }
        rule.onNodeWithText(current.title).performClick()
        rule.onNodeWithText("Change for an earlier card").assertExists()
        rule.onNodeWithText("This card was recreated on the server.").assertExists()
        rule.onNodeWithText("Phone Text: Draft note").assertExists()
        rule.onNodeWithText("Keep phone change").assertDoesNotExist()
        rule.onNodeWithText("Retry change").assertDoesNotExist()
        rule.onNodeWithText("Discard change").performClick()
        rule.runOnIdle { assertEquals(listOf(false), resolved) }
    }

    // Exercise each editor path at both widths. Use native text layout at 420dp.
    @Test @Config(qualifiers = "w320dp-h1100dp")
    fun aBenchDraftPrefillsTheEditorAndSaveCreatesOneCard() = checkDraftSave()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aBenchDraftPrefillsTheEditorAndSaveCreatesOneCardAt420dp() = checkDraftSave()

    private fun checkDraftSave() {
        val created = mutableListOf<Pair<String, JSONObject>>()
        val fields = com.billmongan.herdrdroid.diag.benchCardDraft(
            com.billmongan.herdrdroid.diag.BenchFailure(
                "HerdrDroid", "B02", "HerdrDroid", "chat", 3L, "answer not delivered", "2.2.20", "local-safe",
            )
        )
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First")),
                state = mapOf("one" to BoardServer("first-store")),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null },
                onCreate = { server, f -> created += server to f },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                draft = com.billmongan.herdrdroid.diag.BenchDraft("one", fields),
                onDraftDone = {},
            )
        }
        rule.waitForIdle()
        // The toolbar and the dialog share the same title. Check the draft contents below.
        rule.onAllNodesWithText("New card").onFirst().assertExists()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle {
            assertEquals(1, created.size)
            assertEquals("one", created.single().first)
            val saved = created.single().second
            assertEquals("HerdrDroid bench B02 failed on 2.2.20", saved.optString("title"))
            assertEquals("Bench case B02 (HerdrDroid) failed on 2.2.20 (local-safe).", saved.optString("requested"))
            assertEquals("Reproduce B02 on the device, fix, then re-run it.", saved.optString("goal"))
            assertEquals("Reproduce B02 on the device, fix, then re-run bench case B02.", saved.optString("next"))
            assertEquals("backlog", saved.optString("state"))
            assertTrue(saved.optString("resume_notes").contains("bench herdrdroid b02"))
            assertTrue(saved.optString("resume_notes").contains("answer not delivered"))
        }
    }

    @Test @Config(qualifiers = "w320dp-h1100dp")
    fun aBenchDraftCancelCreatesNoCardAndClearsTheDraft() = checkDraftCancel()

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aBenchDraftCancelCreatesNoCardAndClearsTheDraftAt420dp() = checkDraftCancel()

    private fun checkDraftCancel() {
        val created = mutableListOf<Pair<String, JSONObject>>()
        var done = 0
        val fields = com.billmongan.herdrdroid.diag.benchCardDraft(
            com.billmongan.herdrdroid.diag.BenchFailure(
                "HerdrDroid", "B02", "HerdrDroid", "chat", 3L, "answer not delivered", "2.2.20", "local-safe",
            )
        )
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First")),
                state = mapOf("one" to BoardServer("first-store")),
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null },
                onCreate = { server, f -> created += server to f },
                onEdit = { _, _, _ -> }, onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
                draft = com.billmongan.herdrdroid.diag.BenchDraft("one", fields),
                onDraftDone = { done++ },
            )
        }
        rule.waitForIdle()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle {
            assertTrue(created.isEmpty())
            assertEquals(1, done)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anOpenNewCardEditorIsNotReboundToADifferentStore() = checkStoreSwitch()

    @Test
    @Config(qualifiers = "w320dp-h1100dp")
    fun anOpenNewCardEditorIsNotReboundToADifferentStoreAt320dp() = checkStoreSwitch()

    private fun checkStoreSwitch() {
        val current = mutableStateOf(mapOf("one" to BoardServer("first-store")))
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = current.value,
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> },
                onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }
        rule.onNodeWithText("New card").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Save").assertExists()
        // A different store for the same server must not silently rebind the open editor.
        rule.runOnIdle { current.value = mapOf("one" to BoardServer("second-store")) }
        rule.waitForIdle()
        rule.onNodeWithText("Save").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aNewCardTapBeforeTheStoreLoadsOpensOnceItArrives() = checkStoreArrival()

    @Test
    @Config(qualifiers = "w320dp-h1100dp")
    fun aNewCardTapBeforeTheStoreLoadsOpensOnceItArrivesAt320dp() = checkStoreArrival()

    private fun checkStoreArrival() {
        val current = mutableStateOf(mapOf<String, BoardServer>())
        rule.setContent {
            BoardScreen(
                servers = listOf(BoardSource("one", "First", online = true)),
                state = current.value,
                onMenu = {}, onBack = {}, onRefresh = {},
                onDetail = { _, _ -> null },
                onCreate = { _, _ -> }, onEdit = { _, _, _ -> },
                onNote = { _, _, _ -> }, onResolve = { _, _, _ -> },
            )
        }
        // The store is still absent, so the editor captures a null storeId.
        rule.onNodeWithText("New card").performClick()
        rule.runOnIdle { current.value = mapOf("one" to BoardServer("first-store")) }
        rule.waitForIdle()
        // The editor refreshed its storeId and opened.
        rule.onNodeWithText("Save").assertExists()
    }

    @Composable
    private fun DetailBoard(
        board: BoardServer,
        onDetail: suspend (String, String) -> BoardDetail?,
        onResolve: (String, String, Boolean) -> Unit = { _, _, _ -> },
    ) = BoardScreen(
        servers = listOf(BoardSource("one", "First", online = true)),
        state = mapOf("one" to board), onMenu = {}, onBack = {}, onRefresh = {},
        onDetail = onDetail, onCreate = { _, _ -> }, onEdit = { _, _, _ -> }, onNote = { _, _, _ -> },
        onResolve = onResolve,
    )

    private fun boardWith(card: BoardCard) = BoardServer("sample-board", cards = mapOf(card.id to card))

    private fun BoardCard.withRev(prefix: String) = BoardCard(JSONObject(data.toString()).put("rev", prefix.repeat(40)))

    private fun BoardCard.withIncarnation(id: String) = BoardCard(JSONObject(data.toString()).put("incarnation", id))

    private fun card(id: String, title: String, status: String) = BoardCard(
        JSONObject().put("id", id).put("title", title).put("status", status).put("owner", "editor"),
    )
}
