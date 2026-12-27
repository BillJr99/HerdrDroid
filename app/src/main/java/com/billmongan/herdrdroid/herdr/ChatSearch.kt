package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.transcript.CachedChat
import com.billmongan.herdrdroid.transcript.TextItem
import com.billmongan.herdrdroid.transcript.UserItem
import org.json.JSONArray
import org.json.JSONObject

/** 2.3.1, "Search chats": one message that holds the words. [key] is the one the chat gives it.
 * [session] is set for a hit in an earlier session, to open it read-only. */
data class FoundMessage(val paneId: String, val key: String, val at: Long?, val fromYou: Boolean, val snippet: String,
    val session: PastSession? = null)

/** What the second, earlier-sessions pass searched and where it stopped. */
data class PastSearched(val searched: Int, val total: Int, val stopped: Int, val cut: String?, val agy: Boolean)

/**
 * What one server's search found. [older]: panes with more that was not searched or not listed; [unread]: panes that
 * were not searched at all, and why. [capped]: there were more than the program sends. [past]: the earlier-sessions pass.
 */
data class FoundChats(
    val hits: List<FoundMessage>,
    val older: List<String> = emptyList(),
    val unread: List<Pair<String, String>> = emptyList(),
    val capped: Boolean = false,
    val past: PastSearched? = null,
)

object ChatSearch {
    const val MIN = 3
    const val PER_PANE = 10
    const val MOST = 100
    const val PAST_MOST = 50
    private const val BEFORE = 60
    private const val AFTER = 100

    /** The program's argument. Base64, so the words arrive as typed and are never part of the shell's command. */
    fun ask(query: String, panes: List<Pane>, past: Boolean = false): String {
        val list = JSONArray(panes.map { JSONObject().put("id", it.id).put("agent", it.agent).put("cwd", it.cwd).putOpt("sid", it.namedSession) })
        return java.util.Base64.getEncoder().encodeToString(JSONObject().put("q", query).put("panes", list)
            .apply { if (past) put("past", true) }.toString().toByteArray(Charsets.UTF_8))
    }

    fun parse(json: String): FoundChats {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: throw HerdrError("The server's answer could not be read.", 0)
        if (!o.optBoolean("ok")) throw HerdrError(o.optString("why").ifBlank { "The search failed." }.let(::redactSecrets), 0)
        fun <T> each(name: String, f: (JSONArray, Int) -> T): List<T> = o.optJSONArray(name)?.let { a -> List(a.length()) { f(a, it) } }.orEmpty()
        val past = o.optJSONObject("past")?.let { p ->
            PastSearched(p.optInt("searched"), p.optInt("total"), p.optInt("stopped"),
                p.optString("cut").takeIf { !p.isNull("cut") && it.isNotBlank() }, p.optBoolean("agy"))
        }
        return FoundChats(
            each("hits") { a, i ->
                val h = a.getJSONObject(i)
                val ref = h.optString("ref")
                val session = ref.takeIf { it.isNotBlank() }?.let {
                    PastSession(it, h.optString("db").takeIf { !h.isNull("db") && it.isNotBlank() },
                        h.optLong("when"), h.optString("title").takeIf { !h.isNull("title") && it.isNotBlank() }?.let(::redactSecrets), 0)
                }
                val at = h.optLong("ts").takeIf { it > 0 } ?: session?.whenSec?.times(1000)?.takeIf { it > 0 }
                FoundMessage(h.getString("pane"), h.getString("k"), at, h.optString("who") == "user",
                    redactSecrets(h.optString("before") + h.optString("match") + h.optString("after")), session)
            },
            each("more") { a, i -> a.getString(i) },
            each("unread") { a, i -> a.getJSONObject(i).let { it.optString("pane") to redactSecrets(it.optString("why")) } },
            o.optBoolean("capped"),
            past,
        )
    }

    /** [snippet] without its marks for bold and code, unless [query] is found only with them. */
    fun plain(snippet: String, query: String): String = snippet.replace(MARKS, "").replace("  ", " ").trim().takeIf { mark(it, query) != null || mark(snippet, query) == null } ?: snippet
    private val MARKS = Regex("```\\w*|\\*\\*|`")

    /** Where [query] stands in [snippet], to mark it; null when masking took it away. */
    fun mark(snippet: String, query: String): IntRange? {
        val q = query.replace('\n', ' ')
        val i = snippet.indexOf(q, ignoreCase = true)
        return if (i < 0 || q.isEmpty()) null else i until i + q.length
    }

    /** The same search over the phone's copy of one chat, newest first. The second value: more matched than are listed. */
    fun inKept(query: String, paneId: String, chat: CachedChat): Pair<List<FoundMessage>, Boolean> {
        val hits = ArrayList<FoundMessage>()
        for (item in chat.items.asReversed()) {
            val (text, fromYou) = when (item) {
                is UserItem -> if (item.sending) continue else item.text to true
                is TextItem -> item.text to false
                else -> continue
            }
            val masked = redactSecrets(text)
            val i = masked.indexOf(query, ignoreCase = true)
            if (i < 0) continue
            if (hits.size >= PER_PANE) return hits to true
            val cut = masked.substring(maxOf(0, i - BEFORE), minOf(masked.length, i + query.length + AFTER)).replace('\n', ' ')
            hits += FoundMessage(paneId, item.key, chat.logTimes[item.key], fromYou, cut)
        }
        return hits to false
    }
}

/** Searches the current chat log of each of [panes] with the chat's own reader. Only reads. */
internal suspend fun Herdr.findChats(query: String, panes: List<Pane>, script: ByteArray, past: Boolean = false): FoundChats {
    val connection = connectionIdentity ?: throw HerdrError("Not connected.", -1)
    val command = "$PYZ __find__ ${shq(ChatSearch.ask(query, panes, past))}"
    val r = commands?.input(command, z(script), connection) ?: ssh.execInputNow(command, z(script), 40, connection)
    if (r.exit == 127) throw HerdrError("This needs Python 3, which is not on this server.", r.exit)
    if (r.out.isBlank()) throw HerdrError(r.err.trim().lines().lastOrNull { it.isNotBlank() }?.let(::redactSecrets) ?: "The search didn't finish.", r.exit)
    return ChatSearch.parse(r.out)
}
