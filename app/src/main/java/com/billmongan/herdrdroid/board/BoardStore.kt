package com.billmongan.herdrdroid.board

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

private const val BOARD_WATCH_REPLAY_INTERVAL_MS = 25_000L

internal enum class BoardEditKind { Create, Update, Note }

internal data class BoardEdit(
    val token: String,
    val kind: BoardEditKind,
    val id: String?,
    val rev: String?,
    val fields: JSONObject,
    val issue: String? = null,
    val current: BoardCard? = null,
    val base: BoardCard? = null,
    val conflict: Boolean = false,
    val attempted: Boolean = false,
    val incarnation: String? = null,
    val hardConflict: Boolean = false,
) {
    fun json() = JSONObject().put("token", token).put("kind", kind.name).put("id", id)
        .put("rev", rev).put("fields", fields).put("issue", issue).put("current", current?.data)
        .put("base", base?.data).put("conflict", conflict).put("attempted", attempted)
        .put("incarnation", incarnation).put("hardConflict", hardConflict)

    companion object {
        fun parse(o: JSONObject) = BoardEdit(o.getString("token"), BoardEditKind.valueOf(o.getString("kind")),
            o.string("id"), o.string("rev"), o.getJSONObject("fields").normalizeBoardStatus(), o.string("issue"),
            o.optJSONObject("current")?.let(::BoardCard), o.optJSONObject("base")?.let(::BoardCard),
            o.optBoolean("conflict"), o.optBoolean("attempted"),
            o.string("incarnation"), o.optBoolean("hardConflict"))
    }
}

internal data class BoardServer(
    val storeId: String,
    val rev: String? = null,
    val cards: Map<String, BoardCard> = emptyMap(),
    val edits: List<BoardEdit> = emptyList(),
    val loaded: Boolean = false,
    val lastSync: Long? = null,
    val available: Boolean = true,
    val replaced: Boolean = false,
) {
    fun pendingIssueIds(): Set<String> = edits.mapNotNullTo(mutableSetOf()) { edit ->
        edit.id.takeIf { edit.issue != null }
    }

    fun json() = JSONObject().put("store", storeId).put("rev", rev)
        .put("loaded", loaded).put("lastSync", lastSync).put("available", available).put("replaced", replaced)
        .put("cards", JSONArray(cards.values.map { it.data })).put("edits", JSONArray(edits.map { it.json() }))

    companion object {
        fun parse(o: JSONObject) = BoardServer(o.getString("store"), o.string("rev"),
            o.objects("cards").map(::BoardCard).associateBy(BoardCard::id), o.objects("edits").map(BoardEdit::parse),
            o.optBoolean("loaded"), (o.opt("lastSync") as? Number)?.toLong(), o.optBoolean("available", true),
            o.optBoolean("replaced"))
    }
}

/** Cache and replay queue. Mutations run on the UI dispatcher and persist before being exposed. */
internal class BoardStore(load: () -> String? = { null }, private val save: (String) -> Unit = {}) {
    private val mutable = MutableStateFlow(load()?.let { raw ->
        runCatching {
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { BoardServer.parse(json.getJSONObject(it)) }
        }.getOrNull()
    }.orEmpty())
    val state = mutable.asStateFlow()

    fun forget(server: String) = replace(mutable.value - server)

    fun connected(server: String, storeId: String): Boolean {
        val current = mutable.value[server]
        if (current == null || current.storeId != storeId && current.edits.isEmpty()) {
            set(server, BoardServer(storeId))
            return true
        }
        if (current.storeId != storeId) {
            markReplaced(server)
            return false
        }
        if (!current.available || current.replaced) set(server, current.copy(available = true, replaced = false))
        return true
    }

    fun markUnavailable(server: String) = update(server) { it.copy(available = false) }

    /** Preserve the operation and its conflict information in case its original store reconnects. */
    fun markReplaced(server: String) = update(server) { it.copy(available = true, replaced = true) }

    fun markSynced(server: String, millis: Long) = update(server) { it.copy(lastSync = millis) }

    fun snapshot(server: String, snapshot: BoardSnapshot, syncedAt: Long? = null) = update(server) {
        it.copy(rev = snapshot.rev, loaded = true, cards = snapshot.cards.associateBy(BoardCard::id),
            lastSync = syncedAt ?: it.lastSync)
    }

    fun changes(server: String, delta: BoardChanges, syncedAt: Long? = null) = update(server) {
        it.copy(rev = delta.rev, cards = it.cards - delta.removed.toSet() + delta.cards.associateBy(BoardCard::id),
            lastSync = syncedAt ?: it.lastSync)
    }

    fun queueCreate(server: String, fields: JSONObject): String =
        enqueue(server, BoardEditKind.Create, null, null, null, fields)

    fun queueUpdate(server: String, card: BoardCard, fields: JSONObject): String =
        enqueue(server, BoardEditKind.Update, card.id, checkNotNull(card.rev), card.incarnation, fields)

    fun queueNote(server: String, card: BoardCard, text: String): String =
        enqueue(server, BoardEditKind.Note, card.id, null, card.incarnation, JSONObject().put("text", text))

    private fun enqueue(
        server: String, kind: BoardEditKind, id: String?, rev: String?, incarnation: String?, fields: JSONObject,
    ): String {
        check(server in mutable.value)
        val token = UUID.randomUUID().toString()
        update(server) {
            check(!it.replaced) { "The server's board was replaced." }
            it.copy(edits = orderForReplay(it.edits + BoardEdit(token, kind, id, rev, JSONObject(fields.toString()),
                incarnation = incarnation)))
        }
        return token
    }

    private fun orderForReplay(edits: List<BoardEdit>): List<BoardEdit> {
        val perCard = edits.filter { it.id != null }.groupBy(BoardEdit::id).mapValues { (_, queue) ->
            val notes = mutableListOf<BoardEdit>()
            buildList {
                for (edit in queue) {
                    if (edit.kind == BoardEditKind.Note && !edit.attempted && edit.issue == null) {
                        notes += edit
                    } else {
                        // A note that might already be on the server must be retried in its original position.
                        if (edit.kind == BoardEditKind.Note) {
                            addAll(notes)
                            notes.clear()
                        }
                        add(edit)
                    }
                }
                addAll(notes)
            }.iterator()
        }
        // Preserve the slots occupied by each card, so unrelated cards remain independent.
        return edits.map { edit -> perCard[edit.id]?.next() ?: edit }
    }

    fun replayDueAfterWatch(server: String, now: Long, lastAttemptAt: Long): Boolean {
        if (now - lastAttemptAt < BOARD_WATCH_REPLAY_INTERVAL_MS) return false
        val board = mutable.value[server]?.takeIf { it.available && !it.replaced } ?: return false
        return board.edits.any { board.canReplay(it) }
    }

    private fun BoardServer.canReplay(edit: BoardEdit): Boolean =
        edit.issue == null && (edit.id == null || edits.takeWhile { it.token != edit.token }.none { it.id == edit.id })

    suspend fun flush(server: String, endpoint: BoardEndpoint, canContinue: () -> Boolean = { true }) {
        if (!canContinue()) return
        update(server) { it.copy(edits = orderForReplay(it.edits)) }
        val initial = mutable.value[server] ?: return
        for (token in initial.edits.map(BoardEdit::token)) {
            val board = mutable.value[server]?.takeIf { it.storeId == initial.storeId && !it.replaced } ?: return
            val edit = board.edits.firstOrNull { it.token == token }?.takeIf { board.canReplay(it) } ?: continue
            if (!canContinue()) return
            try {
                if (edit.kind == BoardEditKind.Note && !edit.attempted) {
                    update(server) {
                        it.copy(edits = it.edits.map { queued ->
                            if (queued.token == token) queued.copy(attempted = true) else queued
                        })
                    }
                }
                val accepted = when (edit.kind) {
                    BoardEditKind.Create -> endpoint.create(edit.fields, edit.token)
                    BoardEditKind.Update -> endpoint.update(checkNotNull(edit.id), checkNotNull(edit.rev),
                        edit.fields, edit.token, edit.incarnation)
                    BoardEditKind.Note -> endpoint.note(checkNotNull(edit.id), edit.fields.getString("text"),
                        edit.token, edit.incarnation)
                }
                update(server) {
                    if (it.storeId != initial.storeId || it.edits.none { item -> item.token == token }) it
                    else it.copy(edits = it.edits.filterNot { item -> item.token == token }.map { queued ->
                        if (queued.id == edit.id && queued.kind == BoardEditKind.Update && queued.rev == edit.rev &&
                            queued.incarnation == edit.incarnation &&
                            (accepted.incarnation == (edit.incarnation ?: "legacy")) && accepted.rev != null)
                            queued.copy(rev = accepted.rev)
                        else queued
                    })
                }
            } catch (e: BoardFailure) {
                if (e.code == "store_changed") throw e
                if (e.code == "frozen") {
                    // This refusal did not post the note. Keep an earlier ambiguous attempt pinned.
                    if (edit.kind == BoardEditKind.Note && !edit.attempted) update(server) { state ->
                        if (state.storeId != initial.storeId) state
                        else state.copy(edits = state.edits.map { if (it.token == token) it.copy(attempted = false) else it })
                    }
                    return
                }
                val hardConflict = e.code in setOf("incarnation_required", "incarnation_mismatch") ||
                    (e.code == "conflict" && e.current != null &&
                        e.current.incarnation != (edit.incarnation ?: e.base?.incarnation ?: "legacy"))
                update(server) {
                    if (it.storeId != initial.storeId) it
                    else it.copy(edits = it.edits.map { item ->
                        if (item.token == token) item.copy(issue = e.message, current = e.current, base = e.base,
                            conflict = hardConflict || e.code in setOf("conflict", "unknown_id", "not_found"),
                            hardConflict = hardConflict) else item
                    })
                }
            }
        }
    }

    fun resolve(server: String, token: String, keepPhone: Boolean) = update(server) { board ->
        board.copy(edits = board.edits.mapNotNull { edit ->
            if (edit.token != token) edit
            else if (board.replaced) edit.takeIf { keepPhone }
            else if (edit.issue == null) edit
            else if (!keepPhone) null
            else if (edit.hardConflict || (edit.conflict && edit.current?.rev == null)) edit
            else edit.copy(token = UUID.randomUUID().toString(), rev = edit.current?.rev ?: edit.rev,
                issue = null, current = null, base = null, conflict = false, attempted = false)
        })
    }

    private fun set(server: String, value: BoardServer) = replace(mutable.value + (server to value))

    private fun update(server: String, operation: (BoardServer) -> BoardServer) {
        mutable.value[server]?.let { set(server, operation(it)) }
    }

    private fun replace(boards: Map<String, BoardServer>) {
        if (boards == mutable.value) return
        val json = JSONObject()
        boards.forEach { (key, value) -> json.put(key, value.json()) }
        save(json.toString())
        mutable.value = boards
    }
}
