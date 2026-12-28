package com.billmongan.herdrdroid.transcript

import org.json.JSONArray
import org.json.JSONObject

/** One thing in a conversation, as the chat screen draws it. [key] stays the same across reads. */
sealed interface Item {
    val key: String
}

data class UserItem(override val key: String, val text: String, val sending: Boolean = false) : Item
/** [ends]: the log says the agent's turn ended with it (2.3.0; Claude only). */
data class TextItem(override val key: String, val text: String, val ends: Boolean = false) : Item
data class ThinkItem(override val key: String, val text: String, val ms: Long?) : Item
data class NoteItem(override val key: String, val text: String) : Item

/**
 * An attachment in the conversation: an image or any other file or blob. It lives inside the
 * agent's log ([logFile], [logOffset], [logIndex], a JSON array of block indexes), in OpenCode's
 * blob table ([blobDb], [blobHash]), or as a file on the computer ([path]). Its bytes are fetched
 * only when it is shown or opened. Images are drawn in the chat; other files get a card with
 * Download and Share. [user] marks one you attached.
 */
data class ImageItem(
    override val key: String,
    val logFile: String? = null,
    val logOffset: Long = 0,
    val logIndex: String? = null,
    val path: String? = null,
    val mime: String = "image/png",
    val kb: Int = 0,
    val user: Boolean = false,
    val blobDb: String? = null,
    val blobHash: String? = null,
    val name: String? = null,
) : Item {
    val isImage get() = mime.startsWith("image/") && !mime.contains("svg")
    val label get() = name ?: path?.substringAfterLast('/') ?: if (isImage) "image" else "attachment"
}

enum class ToolState { RUNNING, OK, ERROR }

/** The before and after of an edit, for the diff card. */
data class DiffData(val path: String?, val old: String, val new: String)

data class ToolItem(
    override val key: String,
    val id: String?,
    val name: String,
    val title: String,
    val kind: String,
    val input: String?,
    val diff: DiffData?,
    val patch: String?,
    val out: String?,
    val state: ToolState,
    /** The file the call read or wrote, so it can be opened, saved or shared. */
    val path: String? = null,
    /** An image file the call produced, shown in the chat. */
    val image: String? = null,
    /** Files the call handed to the user (SendUserFile), shown in the chat as attachments. */
    val attach: List<String> = emptyList(),
    /** 2.3.1: the lines about tests in the part of the output that [out] leaves out; null when it leaves nothing out. */
    val tests: String? = null,
    /** 2.3.1: the command's exit status, only where the agent's log gives it. */
    val exit: Int? = null,
) : Item

/** A MIME type from a file name, for attachments known only by path. */
fun mimeFor(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "bmp" -> "image/bmp"
    "svg" -> "image/svg+xml"
    "pdf" -> "application/pdf"
    "html", "htm" -> "text/html"
    "md" -> "text/markdown"
    "csv" -> "text/csv"
    "json" -> "application/json"
    "zip" -> "application/zip"
    "apk" -> "application/vnd.android.package-archive"
    "txt", "log", "py", "kt", "ts", "js", "sh", "yaml", "yml", "toml" -> "text/plain"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    else -> "application/octet-stream"
}

/** What one read of an agent's log returned. */
data class TranscriptRead(
    val ok: Boolean,
    val why: String?,
    val cursor: String,
    val reset: Boolean,
    val more: Boolean,
    val title: String?,
    val items: List<JSONObject>,
    /** The computer's clock when it answered, in epoch ms (1.4.3); 0 when the reader didn't say. */
    val hostNow: Long = 0L,
    /** The computer's UTC offset in minutes (2.1.4), for times an agent draws on its screen; null when the reader didn't say. */
    val hostTz: Int? = null,
    /** 2.2.0: the session the pane's terminal is really in, when the reader found it. */
    val live: LiveSession? = null,
)

/**
 * 2.2.0 (the user: "the pane should match the actual terminal session in use"): the session the reader
 * found the pane's agent in. [ref] is its log file, or [sid] in [db] for OpenCode and Hermes; [how]
 * says where it was read ("claude-pid", "codex-open", ..., or "herdr" for herdr's agent_session).
 * [herdrStale]: the agent's own record names another session than herdr's agent_session, [herdrSid].
 * [terminal]: the pane's terminal when the report was read.
 */
data class LiveSession(val sid: String?, val ref: String?, val db: String?, val how: String, val herdrStale: Boolean, val herdrSid: String? = null, val terminal: String? = null) {
    companion object {
        fun parse(o: JSONObject?): LiveSession? = o?.let {
            LiveSession(
                sid = it.optString("sid").takeIf { s -> !it.isNull("sid") && s.isNotBlank() },
                ref = it.optString("ref").takeIf { s -> !it.isNull("ref") && s.isNotBlank() },
                db = it.optString("db").takeIf { s -> !it.isNull("db") && s.isNotBlank() },
                how = it.optString("how").ifBlank { "unknown" },
                herdrStale = it.optBoolean("herdr_stale"),
                herdrSid = it.optString("herdr").takeIf { s -> !it.isNull("herdr") && s.isNotBlank() },
            )
        }
    }

    /** Whether past session [ref] (a log file, or an id in a database) is this one. */
    fun isSession(ref: String, db: String?): Boolean = if (db != null) sid == ref else this.ref == ref
}

object Transcript {
    fun parseRead(json: String): TranscriptRead {
        val o = JSONObject(json)
        if (!o.optBoolean("ok")) {
            return TranscriptRead(false, o.optString("why").ifBlank { null }, "", false, false, null, emptyList())
        }
        val arr: JSONArray = o.optJSONArray("items") ?: JSONArray()
        return TranscriptRead(
            ok = true,
            why = null,
            cursor = (o.optJSONObject("cur") ?: JSONObject()).toString(),
            reset = o.optBoolean("reset"),
            more = o.optBoolean("more"),
            title = o.optString("title").takeIf { !o.isNull("title") && it.isNotBlank() },
            items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) },
            hostNow = o.optLong("now", 0L),
            hostTz = if (o.has("tz") && !o.isNull("tz")) o.optInt("tz") else null,
            live = LiveSession.parse(o.optJSONObject("live")),
        )
    }

    /**
     * 2.2.0: [cursor] with the pane and herdr's session id added, so the reader follows the session the
     * terminal is in. A pinned cursor (the history view) is left alone; it stays on its session.
     * [chain]: the sessions the pane was seen in, so the chat can go on above this one's start (2.2.32).
     */
    fun withLive(cursor: String, paneId: String, herdrSession: String?, chain: List<String> = emptyList()): String = runCatching {
        val o = if (cursor.isBlank()) JSONObject() else JSONObject(cursor)
        if (o.has("pin") || o.has("pin_sid")) return cursor
        o.put("pane", paneId)
        if (!herdrSession.isNullOrBlank()) o.put("hsid", herdrSession)
        if (chain.isNotEmpty()) o.put("chain", JSONArray(chain))
        o.toString()
    }.getOrDefault(cursor)

    /** How many item times a chat keeps (1.4.3); the oldest go first past it. */
    const val MAX_TIMES = 3000

    /**
     * [times] with a time for every item that has none (1.4.3, the user: "you do know the time ... so you
     * can maintain that time yourself"): the app's own clock, [seenAt] (when it first saw the item, on
     * the computer's clock), but never later than the next item that already has a time, so items
     * that appear above known ones (Load earlier, a session read again) stay older than them. Times
     * already known (from the log, or seen before) never change.
     */
    fun stampSeen(times: Map<String, Long>, items: List<Item>, seenAt: Long, readKeys: Set<String>? = null): Map<String, Long> {
        if (items.all { times[it.key] != null || (readKeys != null && it.key !in readKeys) }) return times
        val out = HashMap(times)
        var next = Long.MAX_VALUE
        for (i in items.indices.reversed()) {
            val k = items[i].key
            val t = out[k]
            if (t != null) { next = minOf(next, t); continue }
            // Only items this read brought (1.4.3): one kept from before has no time to make up.
            if (readKeys != null && k !in readKeys) continue
            val mine = minOf(seenAt, if (next == Long.MAX_VALUE) seenAt else next - 1)
            out[k] = mine
            next = mine
        }
        return capped(out, items)
    }

    /**
     * [m] within [MAX_TIMES]: every loaded item's time is kept, then the newest of the rest (1.4.3, from
     * review: dropping by age alone lost the times of loaded items, and of ones Load earlier brings back).
     */
    private fun capped(m: Map<String, Long>, items: List<Item>): Map<String, Long> {
        if (m.size <= MAX_TIMES) return m
        val loaded = items.mapTo(HashSet()) { it.key }
        val keep = m.filterKeys { it in loaded }
        return keep + m.filterKeys { it !in loaded }.entries.sortedByDescending { it.value }.take(maxOf(0, MAX_TIMES - keep.size)).associate { it.key to it.value }
    }

    /**
     * [seen] with the time the app first saw each item it hasn't seen before (1.4.3, the user: "new
     * messages should go below it even if we don't know the timestamp"), on the computer's clock. In a
     * [bulk] read (the log read from the start, or Load earlier) an item may be history the app never
     * showed, so it takes its log time if that is earlier, and none without one; an item above ones
     * already seen stays older than them. In a live read it takes [seenAt] itself, the moment it arrived.
     */
    fun markSeen(seen: Map<String, Long>, items: List<Item>, readKeys: Set<String>, logTimes: Map<String, Long>, seenAt: Long, bulk: Boolean): Map<String, Long> {
        // Only the items this read brought: one kept from before 1.4.3 has no first-seen time and
        // stays without one (it is not assumed new) until a read from the start brings it again.
        if (items.none { it.key in readKeys && seen[it.key] == null }) return seen
        val out = HashMap(seen)
        var next = Long.MAX_VALUE
        for (i in items.indices.reversed()) {
            val k = items[i].key
            val t = out[k]
            if (t != null) { next = minOf(next, t); continue }
            if (k !in readKeys) continue
            // History read in bulk (from the start, or Load earlier) was not seen arriving: it takes its
            // log time, and with none it stays without a first-seen time (1.4.3, from review: stamping it
            // "now" put it after questions settled long before).
            var mine = if (bulk) (logTimes[k]?.let { minOf(seenAt, it) } ?: continue) else seenAt
            if (bulk && next != Long.MAX_VALUE) mine = minOf(mine, next - 1)
            out[k] = mine
            next = minOf(next, mine)
        }
        return capped(out, items)
    }

    /** Where the part of the log a read brought begins: the file, an earlier session's perhaps, and the offset in it (2.2.32). */
    fun startOf(cursor: String): Pair<String?, Long> = runCatching {
        val o = JSONObject(cursor)
        o.optString("from").ifBlank { o.optString("file") }.ifBlank { null } to o.optLong("start", -1L)
    }.getOrDefault(null to -1L)

    /** An item's key in a log kept as lines: the session's id when it is an earlier one's, and the line's offset. */
    private val LINE_KEY = Regex("""(?:([\w-]+):)?[cqxpgokmf](\d+)(?:\.\d+)*""")

    /**
     * Where Load earlier reads up to: [start] in [file]. A chat kept on the phone without its oldest items
     * has no [start], and could never be read further back; its first line's key says where that is (2.2.32).
     * That line is read again, since only some of its items may be kept.
     */
    fun earlierPoint(items: List<Item>, cursor: String, file: String?, start: Long): Pair<String, Long>? {
        if (file == null) return null
        if (start > 0) return file to start
        val lines = items.asSequence().mapNotNull { LINE_KEY.matchEntire(it.key)?.destructured }.map { (sid, off) -> sid to off.toLong() }
        val (sid, first) = lines.firstOrNull() ?: return null
        val at = if (sid.isEmpty()) runCatching { JSONObject(cursor).optString("file") }.getOrDefault("") else file.takeIf { sid in it }.orEmpty()
        val end = lines.takeWhile { it.first == sid }.firstOrNull { it.second > first }?.second ?: first
        return if (at.isBlank() || first <= 0) null else at to end
    }

    /** The cursor of a Load earlier read of [file] up to [start], in the chat [live] reads (its pin fields kept). */
    fun earlierCursor(file: String, start: Long, live: String, chain: List<String>): String {
        val l = runCatching { JSONObject(live) }.getOrNull()
        val o = JSONObject().put("file", file).put("earlier", start).put("pin", l?.optString("pin")?.ifBlank { null } ?: file)
        for (k in listOf("pin_sid", "db")) l?.optString(k)?.ifBlank { null }?.let { o.put(k, it) }
        if (chain.isNotEmpty() && l?.has("pin") != true) o.put("chain", JSONArray(chain))
        l?.optString("file")?.ifBlank { null }?.let { o.put("live", it) }
        return o.toString()
    }

    /** Which session and file a cursor reads (1.4.3): a reset to another one starts its times afresh. */
    fun sessionOf(cursor: String): String = runCatching {
        val o = JSONObject(cursor)
        listOf("file", "sid", "db", "pin", "pin_sid").joinToString("|") { o.optString(it) }
    }.getOrDefault("")

    /**
     * [m] without the keys whose item a reset replaced with a different one (1.4.3, from review: a
     * rewritten or shrunk log reuses keys like "g3" for new messages, which must not inherit the old
     * ones' times). Keys the new read doesn't carry (history outside it) are kept.
     */
    fun keptAcrossReset(m: Map<String, Long>, before: List<Item>, after: List<Item>): Map<String, Long> {
        val old = before.associateBy { it.key }
        val changed = after.filter { n -> old[n.key]?.let { it != n } ?: false }.mapTo(HashSet()) { it.key }
        return if (changed.isEmpty()) m else m.filterKeys { it !in changed }
    }

    /** The keys of a read's raw items. */
    fun keysOf(raw: List<JSONObject>): Set<String> = raw.mapNotNull { it.optString("k").ifEmpty { null } }.toHashSet()

    fun keysOfItems(items: List<Item>): Set<String> = items.mapTo(HashSet()) { it.key }

    /** Each raw item's time ("ts", epoch ms on the computer's clock) by key, where the log has one (1.4.3). */
    fun timesOf(raw: List<JSONObject>): Map<String, Long> =
        raw.mapNotNull { j -> j.optString("k").ifEmpty { null }?.let { k -> j.optLong("ts", 0L).takeIf { it > 0 }?.let { k to it } } }.toMap()

    /**
     * Each raw item's time to show on it, by key (2.1.4): its record's time ("ts") where the log has one,
     * otherwise a time the reader found in the agent's other files ("at": Grok's updates and rewind
     * points, Kiro's turn ends). Only for labels: questions are still placed by [timesOf] alone.
     */
    fun labelTimesOf(raw: List<JSONObject>): Map<String, Long> =
        raw.mapNotNull { j ->
            j.optString("k").ifEmpty { null }?.let { k ->
                (j.optLong("ts", 0L).takeIf { it > 0 } ?: j.optLong("at", 0L).takeIf { it > 0 })?.let { k to it }
            }
        }.toMap()

    /**
     * [shown] with a time for every item that has no label of its own (2.1.4, the user: "make sure all panes
     * do in chat"): the time the app first saw it ([first], [stampSeen]'s times) where there is one;
     * for history read in bulk, which the app never saw arrive, the time of the nearest item above it
     * that has one (its turn's prompt, say), else no later than the item below it, else [now]. A time
     * once given never changes, so the chat shows the same time after a reload; an agent's own time,
     * when one turns up later, is shown instead ([labels] go first, see [shownTimes]).
     */
    fun stampShown(shown: Map<String, Long>, items: List<Item>, labels: Map<String, Long>, first: Map<String, Long>, now: Long): Map<String, Long> {
        if (items.all { labels[it.key] != null || shown[it.key] != null }) return shown
        val out = HashMap(shown)
        fun known(k: String) = labels[k] ?: out[k]
        val below = LongArray(items.size)
        var next = 0L
        for (i in items.indices.reversed()) {
            below[i] = next
            known(items[i].key)?.let { next = it }
        }
        var prev = 0L
        for ((i, it) in items.withIndex()) {
            val k = it.key
            val have = known(k)
            if (have != null) { prev = have; continue }
            val t = first[k] ?: when {
                prev > 0 -> prev
                below[i] > 0 -> minOf(now, below[i] - 1)
                else -> now
            }
            out[k] = t
            prev = t
        }
        return capped(out, items)
    }

    /** The time each item shows (2.1.4): its own label where it has one, otherwise the one [stampShown] gave it. */
    fun shownTimes(labels: Map<String, Long>, shown: Map<String, Long>): Map<String, Long> =
        if (shown.isEmpty()) labels else shown + labels

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

    /** Turns one raw item into a display item; a tool result is handled by [merge]. */
    fun toItem(j: JSONObject): Item? {
        val k = j.optString("k")
        return when (j.optString("t")) {
            "user" -> UserItem(k, j.optString("text"))
            "text" -> TextItem(k, j.optString("text"), j.optBoolean("ends"))
            "think" -> ThinkItem(k, j.optString("text"), if (j.isNull("ms")) null else j.optLong("ms").takeIf { it > 0 })
            "note" -> NoteItem(k, j.optString("text"))
            "image" -> {
                val src = j.optJSONObject("src")
                ImageItem(
                    key = k,
                    logFile = src?.optString("file")?.ifEmpty { null },
                    logOffset = src?.optLong("off") ?: 0,
                    logIndex = src?.optJSONArray("idx")?.toString(),
                    path = j.str("path"),
                    mime = j.optString("mime").ifBlank { "image/png" },
                    kb = j.optInt("kb"),
                    user = j.optBoolean("user"),
                    blobDb = src?.optString("db")?.ifEmpty { null },
                    blobHash = src?.optString("hash")?.ifEmpty { null },
                    name = j.str("name"),
                )
            }
            "tool" -> {
                val d = j.optJSONObject("diff")
                ToolItem(
                    key = k,
                    id = j.str("id"),
                    name = j.optString("name"),
                    title = j.optString("title").ifBlank { j.optString("name") },
                    kind = j.optString("kind").ifBlank { "other" },
                    input = j.str("input"),
                    diff = d?.let { DiffData(it.str("path"), it.optString("old"), it.optString("new")) },
                    patch = j.str("patch"),
                    out = j.str("out"),
                    state = when (j.optString("state")) {
                        "ok" -> ToolState.OK
                        "err" -> ToolState.ERROR
                        else -> ToolState.RUNNING
                    },
                    path = j.str("path"),
                    image = j.str("image"),
                    attach = j.optJSONArray("attach")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).ifBlank { null } } }.orEmpty(),
                    tests = if (j.has("tests")) j.optString("tests") else null,
                    exit = if (j.has("exit")) j.optInt("exit") else null,
                )
            }
            else -> null
        }
    }

    /**
     * Folds new raw items into the list. An item with a key already present replaces it in place
     * (OpenCode and Hermes rewrite a reply while it streams); a tool result fills in the call it
     * answers. Results for calls that fell outside the window shown are dropped.
     */
    fun merge(prev: List<Item>, raw: List<JSONObject>, reset: Boolean): List<Item> {
        val list = if (reset) mutableListOf() else prev.toMutableList()
        val index = HashMap<String, Int>(list.size * 2)
        list.forEachIndexed { i, it -> index[it.key] = i }
        for (j in raw) {
            if (j.optString("t") == "result") {
                val ref = j.optString("ref").ifEmpty { null } ?: continue
                val at = list.indexOfLast { it is ToolItem && it.id == ref }
                if (at >= 0) {
                    val t = list[at] as ToolItem
                    val err = j.optBoolean("err")
                    list[at] = t.copy(out = if (j.isNull("out")) t.out else j.optString("out"), state = if (err) ToolState.ERROR else ToolState.OK,
                        tests = if (j.has("tests")) j.optString("tests") else null, exit = if (j.has("exit")) j.optInt("exit") else null)
                }
                continue
            }
            val item = toItem(j) ?: continue
            // One card per tool call (1.3.0, from a code review): Copilot logs a call both in its
            // message's toolRequests and again at tool.execution_start, under different keys. The
            // second fills in the first, so the result lands on the card that is shown.
            if (item is ToolItem && item.id != null && index[item.key] == null) {
                val same = list.indexOfLast { it is ToolItem && it.id == item.id }
                if (same >= 0) {
                    val t = list[same] as ToolItem
                    list[same] = t.copy(input = t.input ?: item.input, name = t.name.ifBlank { item.name }, title = t.title.ifBlank { item.title })
                    continue
                }
            }
            val at = index[item.key]
            if (at != null) {
                val old = list[at]
                // A re-sent call keeps the output it already has.
                list[at] = if (item is ToolItem && old is ToolItem && item.out == null && old.out != null) {
                    item.copy(out = old.out, state = old.state, tests = old.tests, exit = old.exit)
                } else {
                    item
                }
            } else {
                index[item.key] = list.size
                list += item
            }
        }
        return list
    }

    /** Text to copy or share for an item. */
    fun plain(item: Item): String = when (item) {
        is UserItem -> item.text
        is TextItem -> item.text
        is ThinkItem -> item.text
        is NoteItem -> item.text
        is QuestionItem -> QuestionLog.plain(item)
        is ImageItem -> item.path ?: "[image]"
        is ToolItem -> buildString {
            append(item.title)
            item.input?.let { append("\n\n").append(it) }
            item.patch?.let { append("\n\n").append(it) }
            item.diff?.let { append("\n\n--- before\n").append(it.old).append("\n+++ after\n").append(it.new) }
            item.out?.let { append("\n\n").append(it) }
        }
    }
}

/** The items of the session the pane is in, without an earlier one's shown above the divider (2.2.32). */
fun List<Item>.thisSession(): List<Item> =
    indexOfLast { it is NoteItem && it.key.startsWith("new:") }.let { if (it < 0) this else drop(it + 1) }

/**
 * The chat broken into turns for drawing: your message, then everything the agent did in reply.
 * The agent's tool calls and reasoning between two pieces of its text are gathered into one
 * collapsible "activity" row, the way the commercial chat apps show work in progress.
 */
sealed interface Row {
    val key: String
}

/** Skip activity and other inserts without copying the rest of the conversation. */
internal fun List<Row>.nextMessageAfter(index: Int): Item? {
    for (i in index + 1 until size) {
        val item = (this[i] as? OneRow)?.item
        if (item is UserItem || item is TextItem) return item
    }
    return null
}

data class OneRow(val item: Item) : Row {
    override val key get() = item.key
}

data class ActivityRow(override val key: String, val items: List<Item>) : Row {
    val tools get() = items.filterIsInstance<ToolItem>()
    val running get() = tools.any { it.state == ToolState.RUNNING }
    val failed get() = tools.count { it.state == ToolState.ERROR }
}

fun rowsOf(items: List<Item>): List<Row> {
    val rows = mutableListOf<Row>()
    val run = mutableListOf<Item>()
    fun flush() {
        if (run.isEmpty()) return
        rows += if (run.size == 1 && run[0] is ThinkItem) OneRow(run[0]) else ActivityRow("act:" + run.first().key, run.toList())
        run.clear()
    }
    val produced = mutableListOf<ImageItem>()
    for (it in items) {
        if (it is ToolItem || it is ThinkItem) {
            run += it
            // An image file a tool wrote is shown in the chat after that stretch of work.
            if (it is ToolItem && it.image != null && it.state == ToolState.OK) {
                produced += ImageItem("img:" + it.key, path = it.image, mime = mimeFor(it.image))
            }
            if (it is ToolItem) {
                it.attach.forEachIndexed { i, f ->
                    produced += ImageItem("att:${it.key}:$i", path = f, mime = mimeFor(f), name = f.substringAfterLast('/'))
                }
            }
        } else {
            flush()
            produced.forEach { p -> rows += OneRow(p) }
            produced.clear()
            rows += OneRow(it)
        }
    }
    flush()
    produced.forEach { p -> rows += OneRow(p) }
    return rows
}
