package com.billmongan.herdrdroid.transcript

import com.billmongan.herdrdroid.diag.DiagLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One agent's chat kept on the phone: what it showed, where its log was read up to ([cursor]),
 * where the shown part begins ([start] in [file]) and which agent it belongs to. Going back to the
 * agent shows these items at once, then reads only what was added after [cursor] (1.2.9, the user:
 * "Let's cache better so that we don't have to re-pull so much").
 */
data class CachedChat(
    val items: List<Item>,
    val cursor: String,
    val more: Boolean,
    val title: String?,
    val start: Long = -1L,
    val file: String? = null,
    val agent: String? = null,
    /** Each item's time on the computer's clock, by key, where its log has one (1.4.3: questions are placed by it). */
    val times: Map<String, Long> = emptyMap(),
    /** When the app first saw each item, on the computer's clock (1.4.3: newer messages always go below an answered question). */
    val seen: Map<String, Long> = emptyMap(),
    /** Recorded event times for labels, not the estimates used to place questions. */
    val logTimes: Map<String, Long> = emptyMap(),
    /** The time shown on each item with no label of its own (2.1.4, [Transcript.stampShown]); kept so it doesn't change on reload. */
    val shown: Map<String, Long> = emptyMap(),
    /** The session herdr named for the pane when this was kept (2.2.32); a copy for another one is not shown. */
    val session: String? = null,
    /** The pane's terminal and a digest of the computer it was read on (2.2.32); what tells it apart with no session. */
    val terminal: String? = null,
    val host: String? = null,
)

/** The open chat's generous in-memory limits (2.3.5 step 2): past these, older items leave memory. */
const val OPEN_CHAT_MAX_ITEMS = 1200
const val OPEN_CHAT_MAX_CHARS = 1_600_000

/**
 * Rough in-memory weight of one item (2.3.5 step 3 H3): its key plus its text fields, never JSON.
 * A message still being sent and a question kept beside the chat report their text but are never
 * counted against a limit (see [isUncounted]).
 */
fun Item.memSize(): Int = key.length + when (this) {
    is UserItem -> text.length
    is TextItem -> text.length
    is ThinkItem -> text.length
    is NoteItem -> text.length
    is QuestionItem -> parts.sumOf { it.question.length + it.details.sumOf(String::length) +
        (it.command?.length ?: 0) + it.options.sumOf(String::length) + (it.answer?.length ?: 0) +
        it.descriptions.sumOf { d -> d?.length ?: 0 } }
    is ImageItem -> (logFile?.length ?: 0) + (logIndex?.length ?: 0) + (path?.length ?: 0) + mime.length
    is ToolItem -> name.length + title.length + kind.length + (id?.length ?: 0) + (input?.length ?: 0) +
        (diff?.let { (it.path?.length ?: 0) + it.old.length + it.new.length } ?: 0) +
        (patch?.length ?: 0) + (out?.length ?: 0) + (path?.length ?: 0) + (image?.length ?: 0) +
        attach.sumOf(String::length) + (tests?.length ?: 0)
}

/** Items trimming must never drop even past a limit: a message still being sent, or a question. */
private fun Item.isUncounted(): Boolean = (this is UserItem && sending) || this is QuestionItem

/**
 * The newest items within [maxItems] and [maxChars], weighed with [memSize] (2.3.5 step 3 H3:
 * length fields only, no JSON). Uncounted items are always kept and never counted: trimming must
 * not drop unsent text. Null when nothing was left out.
 */
fun takeNewestWithin(items: List<Item>, maxItems: Int, maxChars: Int): List<Item>? {
    if (items.size <= maxItems) {
        var chars = 0
        for (it in items) chars += it.memSize()
        if (chars <= maxChars) return null
    }
    val keep = ArrayList<Item>()
    var count = 0
    var chars = 0
    // Once the first counted item is dropped, older counted items go too even if they fit:
    // keeping them would leave a hole in the middle. Only uncounted items are still kept.
    var full = false
    for (it in items.asReversed()) {
        if (it.isUncounted()) {
            keep += it
            continue
        }
        if (full) continue
        val n = it.memSize()
        if (count >= maxItems || (chars + n > maxChars && count > 0)) {
            // Past the limit: this item goes, but the scan goes on for an older unsent
            // message (2.3.5 review 2 L1); nothing older may fill its place (review 2 B).
            full = true
            continue
        }
        keep += it
        chars += n
        count++
    }
    keep.reverse()
    return if (keep.size == items.size) null else keep
}

/**
 * This chat held to the phone copy's limits (2.3.5 step 2): the newest items that fit
 * [ChatCodec.MAX_ITEMS] and [ChatCodec.MAX_CHARS], with more set and the shown start forgotten,
 * so "earlier" is never read across a gap. Every known time stays, like the phone copy, so an
 * item trimmed here and read again later keeps its first-seen time.
 */
fun CachedChat.coercedToPhoneLimits(): CachedChat {
    val kept = takeNewestWithin(items, ChatCodec.MAX_ITEMS, ChatCodec.MAX_CHARS) ?: return this
    return copy(items = kept, more = true, start = -1L)
}

/**
 * This chat with one read of its log folded in: new items are added by key, so a read that
 * overlaps what is kept adds nothing twice; a reset (another session or file, or a log that shrank)
 * replaces it all.
 */
fun CachedChat.withRead(r: TranscriptRead, seenAt: Long = System.currentTimeMillis()): CachedChat {
    val (from, start) = Transcript.startOf(r.cursor)
    // Times are kept across a reset of the same session (1.4.3): an item seen before keeps the time it
    // was first seen. Another session or file starts afresh, since its keys start over (from review).
    val same = !r.reset || Transcript.sessionOf(cursor) == Transcript.sessionOf(r.cursor)
    val fresh = if (r.reset) Transcript.merge(emptyList(), r.items, true) else emptyList()
    val oldTimes = if (!same) emptyMap() else if (r.reset) Transcript.keptAcrossReset(times, items, fresh) else times
    val oldSeen = if (!same) emptyMap() else if (r.reset) Transcript.keptAcrossReset(seen, items, fresh) else seen
    val recorded = Transcript.timesOf(r.items)
    val labels = Transcript.labelTimesOf(r.items)
    val logged = oldTimes + recorded
    val oldLogTimes = if (!same) emptyMap() else if (r.reset) Transcript.keptAcrossReset(logTimes, items, fresh) else logTimes
    val oldShown = if (!same) emptyMap() else if (r.reset) Transcript.keptAcrossReset(shown, items, fresh) else shown
    val next = if (r.reset) CachedChat(Transcript.merge(emptyList(), r.items, true), r.cursor, r.more, r.title ?: title,
        start, from, agent, logged, session = session, terminal = terminal, host = host)
    else copy(items = if (r.items.isEmpty()) items else Transcript.merge(items, r.items, false), cursor = r.cursor, title = r.title ?: title,
        times = logged)
    // A bulk read (from the start) makes up no times: only a live read's new items take the app's clock.
    val nextTimes = if (r.reset) next.times else Transcript.stampSeen(next.times, next.items, seenAt, Transcript.keysOf(r.items))
    val nextLabels = (oldLogTimes + labels).filterKeys(Transcript.keysOfItems(next.items)::contains)
    return next.copy(times = nextTimes,
        seen = Transcript.markSeen(oldSeen, next.items, Transcript.keysOf(r.items), logged, seenAt, bulk = r.reset),
        logTimes = nextLabels,
        shown = Transcript.stampShown(oldShown, next.items, nextLabels, nextTimes, seenAt))
}

/** Turns a [CachedChat] into the JSON kept on the phone and back. The items use the reader's own format. */
object ChatCodec {
    /** The newest items kept on the phone per pane, and their size in characters. */
    const val MAX_ITEMS = 300
    const val MAX_CHARS = 400_000
    /** A tool's output kept on the phone, in characters (the whole output is read again when needed). */
    const val MAX_OUT = 8_000

    /** The raw item [Transcript.toItem] reads back as [item]. A message still being sent is not kept. */
    fun toJson(item: Item): JSONObject? = when (item) {
        is UserItem -> if (item.sending) null else JSONObject().put("t", "user").put("k", item.key).put("text", item.text)
        is TextItem -> JSONObject().put("t", "text").put("k", item.key).put("text", item.text).putOpt("ends", item.ends.takeIf { it })
        is NoteItem -> JSONObject().put("t", "note").put("k", item.key).put("text", item.text)
        // Questions are kept in their own file beside the chat (ChatStore.saveQuestions), not among the log's items.
        is QuestionItem -> null
        is ThinkItem -> JSONObject().put("t", "think").put("k", item.key).put("text", item.text).putOpt("ms", item.ms)
        is ImageItem -> {
            val src = JSONObject().putOpt("file", item.logFile).put("off", item.logOffset)
                .putOpt("idx", item.logIndex?.let { runCatching { JSONArray(it) }.getOrNull() })
                .putOpt("db", item.blobDb).putOpt("hash", item.blobHash)
            JSONObject().put("t", "image").put("k", item.key).put("src", src).putOpt("path", item.path).put("mime", item.mime)
                .put("kb", item.kb).put("user", item.user).putOpt("name", item.name)
        }
        is ToolItem -> JSONObject().put("t", "tool").put("k", item.key).putOpt("id", item.id).put("name", item.name)
            .put("title", item.title).put("kind", item.kind).putOpt("input", item.input)
            .putOpt("diff", item.diff?.let { JSONObject().putOpt("path", it.path).put("old", it.old).put("new", it.new) })
            .putOpt("patch", item.patch)
            .putOpt("out", item.out?.let { if (it.length > MAX_OUT) it.take(MAX_OUT) + "\n…" else it })
            .put("state", when (item.state) { ToolState.OK -> "ok"; ToolState.ERROR -> "err"; ToolState.RUNNING -> "run" })
            .putOpt("path", item.path).putOpt("image", item.image).putOpt("tests", item.tests).putOpt("exit", item.exit)
            .putOpt("attach", item.attach.takeIf { it.isNotEmpty() }?.let { JSONArray(it) })
    }

    /**
     * The newest items that fit [MAX_ITEMS] and [MAX_CHARS]. When older ones are left out the copy
     * says there is more and forgets where the shown part began, so "earlier" is never read across
     * a gap; [Transcript.earlierPoint] finds the place again.
     */
    fun encode(c: CachedChat): String {
        val keep = ArrayList<JSONObject>()
        var chars = 0
        var dropped = false
        for (it in c.items.asReversed()) {
            val j = toJson(it) ?: continue
            c.logTimes[it.key]?.let { at -> j.put("ts", at) }
            val n = j.toString().length
            if (keep.size >= MAX_ITEMS || (chars + n > MAX_CHARS && keep.isNotEmpty())) { dropped = true; break }
            keep += j
            chars += n
        }
        keep.reverse()
        // Every known time is kept, not only the kept items' (1.4.3): an item trimmed here and read
        // again later (Load earlier) keeps its first-seen time.
        val times = JSONObject().also { t -> c.times.forEach { (k, v) -> t.put(k, v) } }
        val seen = JSONObject().also { t -> c.seen.forEach { (k, v) -> t.put(k, v) } }
        val shown = JSONObject().also { t -> c.shown.forEach { (k, v) -> t.put(k, v) } }

        return JSONObject().put("v", 1).put("items", JSONArray(keep)).put("cursor", c.cursor).put("times", times).put("seen", seen)
            .put("shown", shown)
            .put("more", c.more || dropped).putOpt("title", c.title)
            .put("start", if (dropped) -1L else c.start).putOpt("file", c.file).putOpt("agent", c.agent).putOpt("session", c.session)
            .putOpt("terminal", c.terminal).putOpt("host", c.host).toString()
    }

    fun decode(s: String): CachedChat? = runCatching {
        val o = JSONObject(s)
        if (o.optInt("v") != 1) return null
        val arr = o.getJSONArray("items")
        val raw = (0 until arr.length()).map { arr.getJSONObject(it) }
        CachedChat(
            items = Transcript.merge(emptyList(), raw, true),
            cursor = o.getString("cursor"),
            more = o.optBoolean("more"),
            title = if (o.isNull("title")) null else o.optString("title").ifBlank { null },
            start = o.optLong("start", -1L),
            file = if (o.isNull("file")) null else o.optString("file").ifBlank { null },
            agent = if (o.isNull("agent")) null else o.optString("agent").ifBlank { null },
            session = o.optString("session").ifBlank { null },
            terminal = o.optString("terminal").ifBlank { null },
            host = o.optString("host").ifBlank { null },
            times = o.optJSONObject("times")?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) }.filterValues { it > 0 } }.orEmpty(),
            seen = o.optJSONObject("seen")?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) }.filterValues { it > 0 } }.orEmpty(),
            logTimes = Transcript.timesOf(raw),
            shown = o.optJSONObject("shown")?.let { t -> t.keys().asSequence().associateWith { t.optLong(it) }.filterValues { it > 0 } }.orEmpty(),
        )
    }.getOrNull()
}

/**
 * The chats kept in the app's private storage, one sealed file per server and pane (sealed with a
 * key in the Android Keystore; nothing is ever written on the computer). The oldest files go once
 * all of them pass [maxTotal] bytes. A file that can't be opened is kept or set aside, never deleted (1.3.2).
 */
class ChatStore(
    private val dir: File,
    private val seal: (ByteArray, ByteArray?) -> ByteArray,
    private val open: (ByteArray, ByteArray?) -> ByteArray,
    /** True for a file already bound to its pane (ChatVault's "HDv3"); others are bound at their next load. */
    private val bound: (ByteArray) -> Boolean = { true },
    /** 2.2.33: 64 MB, from 8, so every agent's chat of several servers fits. */
    private val maxTotal: Long = 64L * 1024 * 1024,
    /** A chat not saved for this long is removed (2.2.32). Question histories are not. */
    private val maxAgeMs: Long = 30L * 24 * 60 * 60 * 1000,
) {
    /** For callers (and tests) whose seal takes no associated data. */
    constructor(dir: File, seal: (ByteArray) -> ByteArray, open: (ByteArray) -> ByteArray, maxTotal: Long = 8L * 1024 * 1024) :
        this(dir, { b: ByteArray, _: ByteArray? -> seal(b) }, { b: ByteArray, _: ByteArray? -> open(b) }, { true }, maxTotal)

    // 1.4.1 (from a code review): names end in a SHA-256 prefix of the ids, not a 32-bit hash two ids
    // could share, and each seal carries the server id, pane id and kind as associated data, so a
    // file put in another pane's place fails to open instead of showing that pane's chat.
    private fun clean(s: String) = s.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("")
    private fun sha(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }.take(16)
    private fun part(s: String) = clean(s).take(24) + "-" + sha(s)
    private fun prefix(serverId: String) = part(serverId) + "__"
    private fun file(serverId: String, paneId: String) = File(dir, prefix(serverId) + part(paneId) + ".chat")
    /** A pane's question history (1.3.0), beside its chat, sealed the same way and counted in the same total. */
    private fun qfile(serverId: String, paneId: String) = File(dir, prefix(serverId) + part(paneId) + ".q")
    private fun aad(serverId: String, paneId: String, kind: String) = "herdrdroid|$kind|$serverId|$paneId".toByteArray(Charsets.UTF_8)

    // The 1.2.9 to 1.4.0 names (no associated data): read, moved to the new name, and removed only
    // after the new copy was read back.
    private fun oldPart(s: String) = clean(s).take(40) + "-" + Integer.toHexString(s.hashCode())
    private fun oldPrefix(serverId: String) = oldPart(serverId) + "__"
    private fun oldFile(serverId: String, paneId: String, ext: String) = File(dir, oldPrefix(serverId) + oldPart(paneId) + ext)
    private fun ofServer(f: File, serverId: String) = f.name.startsWith(prefix(serverId)) || f.name.startsWith(oldPrefix(serverId))

    private fun kept(f: File) = f.isFile && (f.name.endsWith(".chat") || f.name.endsWith(".q"))

    @Synchronized fun save(serverId: String, paneId: String, chat: CachedChat): Boolean =
        runCatching {
            dir.mkdirs()
            writeKept(file(serverId, paneId), oldFile(serverId, paneId, ".chat"), ChatCodec.encode(chat).toByteArray(Charsets.UTF_8), aad(serverId, paneId, "chat"))
        }.onFailure { DiagLog.log("chat", "a kept chat wasn't saved (${it.javaClass.simpleName}); the previous copy stays") }
            .getOrDefault(false)


    /**
     * The kept files whose contents this process loaded (returned to the app) or wrote and read back
     * (1.4.1). A save only writes over, or removes, a file in this set: anything else may hold a
     * newer chat the app never saw, so it is kept.
     */
    private val trusted = HashSet<String>()

    /**
     * Saves [plain] as [f] (1.4.1, from three rounds of code review), never over a copy the app hasn't
     * read:
     *  - an existing [f] whose contents this process never loaded or wrote is left alone (nothing is
     *    written; the in-memory chat stays and is saved once the file has been loaded);
     *  - the new seal is written beside [f] and read back there, and only a copy that opens to [plain]
     *    is moved onto [f] in one atomic step; otherwise the temporary file goes and [f] is untouched;
     *  - [old] (the 1.4.0 name) is removed only when it opens and holds the same text, or when its
     *    contents were what the app loaded, or when it is older than the [f] this save replaced.
     */
    private fun writeKept(f: File, old: File, plain: ByteArray, ad: ByteArray): Boolean {
        val existed = f.isFile
        if (existed && f.name !in trusted) {
            DiagLog.log("chat", "a kept file the app hasn't read yet wasn't written over; it is saved once that file has been loaded")
            return false
        }
        val before = if (existed) f.lastModified() else 0L
        if (!swapIn(f, plain, ad)) {
            DiagLog.log("chat", "a save didn't read back the same; the kept file stays as it was")
            return false
        }
        trusted += f.name
        if (old.isFile) {
            val o = openPlain(old, null)
            if (o != null && (o.contentEquals(plain) || old.name in trusted || (existed && old.lastModified() <= before))) {
                old.delete(); trusted -= old.name
            }
        }
        trim(keep = f)
        return true
    }

    /**
     * Seals [plain] into a temporary file beside [f], reads it back there, and only when it opens to
     * [plain] moves it onto [f] in one atomic step (1.4.1, from code review). False, with [f] as it
     * was, otherwise. The temporary file is the app's own and goes either way.
     */
    private fun swapIn(f: File, plain: ByteArray, ad: ByteArray): Boolean {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        try {
            tmp.writeBytes(seal(plain, ad))
            val back = runCatching { open(tmp.readBytes(), ad) }.getOrNull()
            if (back == null || !back.contentEquals(plain)) return false
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            return true
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * Opens a kept file. Null when it can't be opened now. Only a file that is damaged for certain
     * (its seal fails to authenticate) is moved to unreadable/ (1.3.2); locked, invalidated, a missing
     * key or a read error keep it where it is.
     */
    private fun openPlain(f: File, ad: ByteArray?): ByteArray? = try { open(f.readBytes(), ad) } catch (e: Exception) {
        if (com.billmongan.herdrdroid.store.Vaults.badSeal(e)) setAside(f)
        null
    }

    /**
     * A pane's file, decoded. The new name first: when it opens, a leftover under the old name is
     * removed (the new one is newer or the same), and a file not yet bound to its pane is sealed
     * again with its data. Otherwise the old name: it is opened without associated data, written
     * under the new name and seal, read back, and only then removed. A failure at any step keeps
     * the old file, so the next load tries again.
     */
    private fun <T> loadPane(serverId: String, paneId: String, kind: String, ext: String, f: File, decode: (String) -> T?): T? {
        val ad = aad(serverId, paneId, kind)
        val legacy = oldFile(serverId, paneId, ext)
        if (f.isFile) {
            val bytes = runCatching { f.readBytes() }.getOrNull()
            val plain = bytes?.let { openPlain(f, ad) }
            val v = plain?.let { p -> runCatching { decode(String(p, Charsets.UTF_8)) }.getOrNull() }
            if (plain != null && v == null) setAside(f)
            if (v != null) {
                trusted += f.name
                // An old copy is removed only when it opens and holds the same, or something older
                // than the new file (1.4.1, from a code review: a guard that lasted one call).
                if (legacy.isFile) {
                    val o = openPlain(legacy, null)
                    if (o != null && (o.contentEquals(plain) || legacy.lastModified() <= f.lastModified())) legacy.delete()
                }
                // Bound to its pane through the same read-back swap (1.4.1, from code review).
                if (!bound(bytes!!)) runCatching { swapIn(f, plain, ad) }
                return v
            }
            // The new file can't be used now (locked, a read error, damaged): an old copy, if there
            // is one, is read instead, and nothing is removed (1.4.1, from a code review).
            if (f.isFile) {
                if (!legacy.isFile) return null
                val o = openPlain(legacy, null) ?: return null
                return runCatching { decode(String(o, Charsets.UTF_8)) }.getOrNull()?.also { trusted += legacy.name }
            }
        }
        if (!legacy.isFile) return null
        val plain = openPlain(legacy, null) ?: return null
        val v = runCatching { decode(String(plain, Charsets.UTF_8)) }.getOrNull()
        if (v == null) { setAside(legacy); return null }
        trusted += legacy.name
        runCatching {
            // Read back before it takes the new name: only a copy that opens to the same text
            // replaces the old one, and the old one goes only after that.
            if (swapIn(f, plain, ad)) { trusted += f.name; legacy.delete(); trusted -= legacy.name }
        }.onFailure { DiagLog.log("chat", "a kept chat wasn't moved to its new name yet (${it.javaClass.simpleName}); the old copy stays") }
        return v
    }

    /**
     * A file that can't be opened goes to unreadable/, never deleted (1.3.2): a key replaced after
     * the old one was invalidated can't open it, but it is still the user's only copy. Removing the
     * server clears that folder with the rest.
     */
    private fun setAside(f: File) {
        val bin = File(dir, "unreadable").apply { mkdirs() }
        if (!f.renameTo(File(bin, f.name))) DiagLog.log("chat", "a file that can't be opened stays where it is")
    }

    /** [taken]: whether the caller still waits for it. If not, the app has not seen this copy, and no save may go over it until [adopted]. */
    @Synchronized fun load(serverId: String, paneId: String, taken: () -> Boolean = { true }): CachedChat? {
        val f = file(serverId, paneId)
        val names = listOf(f, oldFile(serverId, paneId, ".chat"))
        names.forEach { if (it.isFile && tooOld(it)) it.delete() }
        val had = names.map { it.name }.filter { it in trusted }.toSet()
        val chat = loadPane(serverId, paneId, "chat", ".chat", f) { ChatCodec.decode(it) }
        if (!taken()) {
            unseen[f.name] = names.map { it.name }.filter { it in trusted && it !in had }.toSet()
            trusted -= unseen.getValue(f.name)
        }
        return chat
    }

    /** By chat file: the names a load nobody waited for would have made [trusted]. */
    private val unseen = HashMap<String, Set<String>>()

    /** The app took what a late [load] gave. */
    @Synchronized fun adopted(serverId: String, paneId: String) { unseen.remove(file(serverId, paneId).name)?.let { trusted += it } }

    private fun tooOld(f: File) = System.currentTimeMillis() - f.lastModified() > maxAgeMs

    /** True when the pane has a question history on the phone, whether or not it can be opened now (1.3.2). */
    @Synchronized fun hasQuestions(serverId: String, paneId: String): Boolean =
        qfile(serverId, paneId).isFile || oldFile(serverId, paneId, ".q").isFile

    @Synchronized fun saveQuestions(serverId: String, paneId: String, qs: List<QuestionItem>) {
        runCatching {
            // Never an empty list over a history (1.3.2): clearing one is remove()'s job, not a save's.
            if (qs.isEmpty()) return@runCatching
            dir.mkdirs()
            writeKept(qfile(serverId, paneId), oldFile(serverId, paneId, ".q"), QuestionLog.encode(qs).toByteArray(Charsets.UTF_8), aad(serverId, paneId, "q"))
        }.onFailure { DiagLog.log("chat", "a question history wasn't saved (${it.javaClass.simpleName}); the previous copy stays") }
    }

    @Synchronized fun loadQuestions(serverId: String, paneId: String): List<QuestionItem>? =
        loadPane(serverId, paneId, "q", ".q", qfile(serverId, paneId)) { QuestionLog.decode(it) }

    /** Removes the pane's chat. Its question history goes too, unless [questions] is false (the agent's log was only re-read). */
    @Synchronized fun remove(serverId: String, paneId: String, questions: Boolean = true): Boolean {
        val chat = file(serverId, paneId)
        val oldChat = oldFile(serverId, paneId, ".chat")
        val chatGone = (!chat.exists() || chat.delete()) && (!oldChat.exists() || oldChat.delete())
        if (questions) { qfile(serverId, paneId).delete(); oldFile(serverId, paneId, ".q").delete() }
        return chatGone
    }

    /** The server's pane list and screens as last seen, in one file (2.2.33). They can always be read again, so a save writes over any copy. */
    private fun screensFile(serverId: String) = File(dir, prefix(serverId) + "screens.scr")

    @Synchronized fun saveScreens(serverId: String, json: String): Boolean =
        runCatching { swapIn(screensFile(serverId), json.toByteArray(Charsets.UTF_8), aad(serverId, "", "screens")) }
            .onFailure { DiagLog.log("chat", "the kept screens weren't saved (${it.javaClass.simpleName})") }.getOrDefault(false)

    /** Null when there are none, when they can't be opened now, or when they are too old to be worth showing. */
    @Synchronized fun loadScreens(serverId: String): String? {
        val f = screensFile(serverId)
        if (f.isFile && tooOld(f)) f.delete()
        return if (!f.isFile) null else runCatching { String(open(f.readBytes(), aad(serverId, "", "screens")), Charsets.UTF_8) }.getOrNull()
    }

    private fun cached(f: File) = f.isFile && (f.name.endsWith(".chat") || f.name.endsWith(".scr"))

    /** What [clearCache] would free. */
    @Synchronized fun cacheBytes(): Long = dir.listFiles()?.filter(::cached)?.sumOf { it.length() } ?: 0L

    /** Removes every kept chat and screen: all can be read again. Question histories are only on the phone, and stay. */
    @Synchronized fun clearCache() { dir.listFiles()?.filter(::cached)?.forEach { it.delete() } }

    @Synchronized fun removeServer(serverId: String) {
        dir.listFiles()?.filter { ofServer(it, serverId) }?.forEach { it.delete() }
        File(dir, "unreadable").listFiles()?.filter { ofServer(it, serverId) }?.forEach { it.delete() }
    }

    /** Removes the server's files for every pane not in [keep] (closed panes). */
    @Synchronized fun keepOnly(serverId: String, keep: Collection<String>) {
        val names = keep.flatMap { listOf(file(serverId, it).name, qfile(serverId, it).name, oldFile(serverId, it, ".chat").name, oldFile(serverId, it, ".q").name) }.toSet()
        dir.listFiles()?.filter { ofServer(it, serverId) && kept(it) && it.name !in names }?.forEach { it.delete() }
    }

    /**
     * Keeps the kept chats under [maxTotal], oldest first. Only chat files under the current names
     * go: a chat can be read again from the agent's log. Question histories (only on the phone),
     * files under the 1.4.0 names and the file just saved ([keep]) are never trimmed (1.4.1, from
     * code review).
     */
    private fun trim(keep: File? = null) {
        val files = dir.listFiles()?.filter { kept(it) }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (f in files) {
            total += f.length()
            if ((total > maxTotal && !isOldName(f.name) || tooOld(f)) && f.name.endsWith(".chat") && f.name != keep?.name) f.delete()
        }
    }

    /** A name in the 1.2.9 to 1.4.0 form: its parts end in a short hex hash, not a 16-digit SHA-256 prefix. */
    private fun isOldName(name: String) = !Regex("""-[0-9a-f]{16}__.*-[0-9a-f]{16}\.(chat|q)$""").containsMatchIn(name)
}
