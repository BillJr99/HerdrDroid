package com.billmongan.herdrdroid.board

import org.json.JSONArray
import org.json.JSONObject

internal enum class BoardCommand(val wire: String) {
    Info("info"), Locate("locate"), List("list"), Get("get"), Changes("changes"), Wait("wait"),
    Create("create"), Update("update"), Note("note"),
}

internal fun interface BoardTransport {
    suspend fun request(command: BoardCommand, body: JSONObject): JSONObject
}

internal fun boardPluginRoot(response: JSONObject): String? =
    response.optJSONObject("result")?.objects("plugins")?.filter {
        it.opt("plugin_id") == "herdrdroid.board" && it.opt("enabled") == true
    }?.singleOrNull()?.string("plugin_root")?.takeIf { path ->
        path.startsWith("/") && path.length > 1 && path.length < 4096 && path.none(Char::isISOControl)
    }

internal fun JSONObject.string(key: String): String? = opt(key) as? String
internal fun JSONObject.objects(key: String): List<JSONObject> =
    optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
internal fun JSONObject.strings(key: String): List<String> =
    optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()

internal val boardStatuses = listOf("backlog", "doing", "review", "waiting", "waiting-on-user", "blocked", "done")

/** The text a person sees for a status key. The key itself stays the stored and API value. */
internal fun boardStatusLabel(key: String): String = when (if (key == LEGACY_WAITING_STATUS) "waiting-on-user" else key) {
    "waiting-on-user" -> "Needs User"
    "waiting" -> "Waiting"
    "blocked" -> "Blocked"
    else -> key.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** Singular/plural count label for board UI: "1 card", "3 cards", "Waiting on 2 items". */
internal fun boardCountLabel(count: Int, noun: String) = "$count ${noun}${if (count != 1) "s" else ""}"

/** A board column's accessibility description: "Waiting column, 1 card". */
internal fun boardColumnDescription(label: String, count: Int) = "$label column, ${boardCountLabel(count, "card")}"

/** The status a 2.2.12 app and a pre-1.1.0 plugin called "waiting-on-user". */
internal const val LEGACY_WAITING_STATUS = "waiting-on-bill"

/** The second queue column ("todo") earlier apps and plugins used; 2.2.14 files those cards under "backlog". */
internal const val LEGACY_TODO_STATUS = "todo"

/** Rewrites a legacy status in place, so a cached or fetched card shows and filters as the current one. */
internal fun JSONObject.normalizeBoardStatus(): JSONObject = apply {
    val current = when (opt("status")) {
        LEGACY_WAITING_STATUS -> "waiting-on-user"
        LEGACY_TODO_STATUS -> "backlog"
        else -> null
    }
    if (current != null) put("status", current)
}

internal data class BoardCard(val data: JSONObject) {
    init { data.normalizeBoardStatus() }
    val id: String = data.string("id")?.takeIf(String::isNotBlank) ?: error("Board card has no ID.")
    val title: String get() = data.string("title").orEmpty()
    val status: String get() = data.string("status").orEmpty()
    val owner: String get() = data.string("owner").orEmpty()
    val rev: String? get() = data.string("rev")
    val incarnation: String = data.string("incarnation")?.takeIf(String::isNotBlank) ?: "legacy"
    val dependsOn: List<String> get() = data.strings("depends_on")
    val waitingOn: List<String> get() = data.strings("waiting_on")
    val notes: List<JSONObject> get() = data.objects("notes")
}

internal data class BoardSnapshot(val rev: String?, val cards: List<BoardCard>)
internal data class BoardChanges(
    val rev: String?, val cards: List<BoardCard>, val removed: List<String>,
    val resync: Boolean, val unchanged: Boolean,
)
internal data class BoardDetail(val card: BoardCard, val dependents: List<BoardCard>, val dependencies: List<BoardCard>, val history: List<JSONObject>)
internal class BoardFailure(val code: String, message: String, val current: BoardCard?, val base: BoardCard?) : Exception(message)

internal class BoardEndpoint(private val transport: BoardTransport) {
    private var storeId: String? = null
    suspend fun locate(expectedRoot: String) {
        val result = request(BoardCommand.Locate, JSONObject())
        check(result.string("plugin_root") == expectedRoot)
        check(result.string("store")?.startsWith("/") == true)
    }

    suspend fun info(): String {
        val result = request(BoardCommand.Info, JSONObject())
        check(result.opt("interface_version") == 1) { "Unsupported Board plugin version." }
        return result.getString("store_id").also {
            check(it.isNotBlank())
            storeId = it
        }
    }

    suspend fun snapshot(): BoardSnapshot {
        // A cursor cannot be followed across a concurrent change. Retry the whole list if needed.
        repeat(3) {
            val cards = linkedMapOf<String, BoardCard>()
            val seen = mutableSetOf<String>()
            var cursor: String? = null
            var rev: String? = null
            do {
                val body = JSONObject().put("limit", 250)
                cursor?.let { body.put("cursor", it) }
                val reply = try {
                    request(BoardCommand.List, body)
                } catch (failure: BoardFailure) {
                    if (failure.code != "stale_cursor") throw failure
                    return@repeat
                }
                val pageRev = reply.revision()
                if (cursor != null && rev != pageRev) return@repeat
                rev = pageRev
                for (item in reply.objects("cards").map(::BoardCard)) cards[item.id] = item
                cursor = reply.string("next_cursor")?.takeIf(String::isNotBlank)
                if (cursor != null) check(seen.size < 200 && seen.add(cursor)) { "Invalid Board page cursor." }
            } while (cursor != null)
            if (cursor == null) return BoardSnapshot(rev, cards.values.toList())
        }
        error("The board changed while it was being read. Try again.")
    }

    suspend fun changes(sinceRev: String?, wait: Boolean = false): BoardChanges {
        val body = JSONObject().put("since_rev", sinceRev ?: JSONObject.NULL)
        if (wait) body.put("timeout_s", 25)
        val reply = request(if (wait) BoardCommand.Wait else BoardCommand.Changes, body)
        return BoardChanges(
            reply.revision(), reply.objects("cards").map(::BoardCard), reply.strings("removed"),
            reply.optBoolean("resync"), reply.optBoolean("unchanged"),
        )
    }

    suspend fun get(id: String): BoardDetail {
        val reply = request(BoardCommand.Get, JSONObject().put("id", id))
        // "dependencies" is new in 2.2.16; older plugins omit it, so default to none.
        val dependencies = reply.optJSONArray("dependencies")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        return BoardDetail(
            BoardCard(reply.getJSONObject("card")),
            reply.objects("dependents").map(::BoardCard),
            dependencies.map(::BoardCard),
            reply.objects("history"),
        )
    }

    suspend fun create(fields: JSONObject, token: String): BoardCard =
        write(BoardCommand.Create, JSONObject(fields.toString()).put("by", "Phone").put("client_id", token))

    suspend fun update(id: String, rev: String, fields: JSONObject, token: String, incarnation: String? = null): BoardCard =
        write(BoardCommand.Update, JSONObject().put("id", id).put("base_rev", rev).put("set", fields)
            .put("by", "Phone").put("mutation_id", token).put("incarnation", incarnation))

    suspend fun note(id: String, body: String, token: String, incarnation: String? = null): BoardCard =
        write(BoardCommand.Note, JSONObject().put("id", id).put("text", body)
            .put("by", "Phone").put("mutation_id", token).put("incarnation", incarnation))

    private suspend fun write(command: BoardCommand, body: JSONObject): BoardCard =
        BoardCard(request(command, body).getJSONObject("card"))

    private fun JSONObject.revision(): String? {
        val value = get("rev")
        if (value == JSONObject.NULL) return null
        return (value as? String)?.takeIf(String::isNotBlank) ?: error("Invalid Board revision.")
    }

    private suspend fun request(command: BoardCommand, body: JSONObject): JSONObject {
        storeId?.let { body.put("expected_store_id", it) }
        val reply = transport.request(command, body)
        if (reply.opt("ok") == true) return reply
        val error = reply.getJSONObject("error")
        throw BoardFailure(
            error.getString("code"), error.getString("message"),
            reply.optJSONObject("current")?.let(::BoardCard), reply.optJSONObject("base")?.let(::BoardCard),
        )
    }
}

internal fun stringArray(values: List<String>): JSONArray = JSONArray(values)
