package com.billmongan.herdrdroid.away

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.OffsetDateTime

/** 2.3.10: the handoff lines, from the Board cache alone. */
@RunWith(AndroidJUnit4::class)
class Handoff2310Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val visit = OffsetDateTime.parse("2026-12-28T09:00:00Z").toInstant().toEpochMilli()
    private fun at(hour: Int) = "2026-12-28T%02d:00:00Z".format(hour)

    private fun card(
        id: String, updated: String? = null, status: String = "doing", owner: String = "",
        next: String = "", state: String = "", notes: String = "", title: String = "Card $id",
        created: String? = null,
    ) = BoardCard(JSONObject().put("id", id).put("title", title).put("status", status).put("owner", owner)
        .put("next", next).put("state", state).put("resume_notes", notes).apply {
            updated?.let { put("updated", it) }
            created?.let { put("created", it) }
        })

    private fun board(label: String, available: Boolean = true, replaced: Boolean = false, vararg cards: BoardCard) =
        HandoffBoard(label, "server-$label", BoardServer("store-$label", cards = cards.associateBy { it.id },
            loaded = true, available = available, replaced = replaced))

    private fun lines(boards: List<HandoffBoard>, since: Long = visit, many: Boolean = false, open: (String) -> Unit = {}) =
        handoffLines(boards, since, many, { "23:10" }, open)

    @Test fun changedCardsAreNewestFirstWithOwnerStateAndNext() {
        val rows = lines(listOf(board("Alpha", cards = *arrayOf(
            card("a", at(10), owner = "omp", next = "wait for review"),
            card("b", at(11), status = "blocked"),
        ))))
        assertEquals(listOf("Card b · Blocked · 23:10", "Card a · owner omp · Doing · next: wait for review · 23:10"),
            rows.map { it.text })
        assertEquals(listOf(true, false), rows.map { it.urgent })
        assertEquals(listOf("Open board", "Open board"), rows.map { it.opens })
    }

    @Test fun aCardFromBeforeTheVisitIsLeftOut() {
        val rows = lines(listOf(board("Alpha", cards = *arrayOf(card("old", at(8)), card("new", at(10))))),
            since = OffsetDateTime.parse("2026-12-28T09:30:00Z").toInstant().toEpochMilli())
        assertEquals(listOf("Card new · Doing · 23:10"), rows.map { it.text })
    }

    @Test fun aCardWhoseTimesCannotBeReadIsLeftOut() {
        assertTrue(lines(listOf(board("Alpha", cards = *arrayOf(card("no-time", "not a time"))))).isEmpty())
    }

    @Test fun aCardWithNoReadableUpdatedFallsBackToCreated() {
        val rows = lines(listOf(board("Alpha", cards = *arrayOf(card("new", created = at(10))))))
        assertEquals(listOf("Card new · Doing · 23:10"), rows.map { it.text })
    }

    @Test fun aCreatedFallbackFromBeforeTheVisitIsLeftOut() {
        val rows = lines(
            listOf(board("Alpha", cards = *arrayOf(card("old", created = at(8)), card("new", created = at(10))))),
            since = OffsetDateTime.parse("2026-12-28T09:30:00Z").toInstant().toEpochMilli(),
        )
        assertEquals(listOf("Card new · Doing · 23:10"), rows.map { it.text })
    }

    @Test fun anOfflineBoardSaysSoInsteadOfListingOldCards() {
        val off = lines(listOf(board("Alpha", available = false, cards = *arrayOf(card("a", at(10))))))
        assertEquals(listOf("Board for Alpha is offline"), off.map { it.text })
        assertTrue(off.single().urgent)
        val replaced = lines(listOf(board("Beta", replaced = true, cards = *arrayOf(card("a", at(10))))))
        assertEquals(listOf("Board for Beta is offline"), replaced.map { it.text })
    }

    @Test fun missingFieldsAreLeftOutAndTheLaterOnesFillIn() {
        val blank = lines(listOf(board("Alpha", cards = *arrayOf(card("a", at(10), title = "")))))
        assertEquals(listOf("a · Doing · 23:10"), blank.map { it.text })
        val state = lines(listOf(board("Alpha", cards = *arrayOf(card("a", at(10), state = "Waiting on Bill")))))
        assertEquals(listOf("Card a · Doing · next: Waiting on Bill · 23:10"), state.map { it.text })
        val notes = lines(listOf(board("Alpha", cards = *arrayOf(card("a", at(10), notes = "Pick up\nwhere it stopped")))))
        assertEquals(listOf("Card a · Doing · next: Pick up · 23:10"), notes.map { it.text })
    }

    @Test fun everyServerIsNamedWhenThereIsMoreThanOne() {
        val rows = lines(listOf(board("Alpha", cards = *arrayOf(card("a", at(10)))),
            board("Beta", cards = *arrayOf(card("b", at(11))))), many = true)
        assertEquals(listOf("Beta: Card b · Doing · 23:10", "Alpha: Card a · Doing · 23:10"), rows.map { it.text })
    }

    @Test fun onlyTheNewestCardsFitAndATapOpensThatServersBoard() {
        val many = (1..25).map { card("c$it", at(10 + (it % 10))) }
        val opened = mutableListOf<String>()
        val rows = lines(listOf(board("Alpha", cards = *many.toTypedArray())), open = { opened += it })
        assertEquals(20, rows.size)
        rows.forEach { it.open?.invoke() }
        assertEquals(List(20) { "server-Alpha" }, opened)
    }

    @Test fun eachBoardOpensItsOwnBoard() {
        val opened = mutableListOf<String>()
        val rows = lines(listOf(board("Alpha", cards = *arrayOf(card("a", at(10)))),
            board("Beta", cards = *arrayOf(card("b", at(11))))), many = true, open = { opened += it })
        rows.reversed().forEach { it.open?.invoke() }
        assertEquals(listOf("server-Alpha", "server-Beta"), opened)
    }
}
