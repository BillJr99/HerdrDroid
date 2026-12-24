package com.billmongan.herdrdroid.herdr

import org.json.JSONArray
import org.json.JSONObject

/** A model as OpenCode names it: which OpenCode on the server ("" for the usual one), the provider and the model. */
data class ModelRef(val store: String, val provider: String, val model: String)

/** The sum of some replies of one model. [tier]: the largest price step their prompts went over. [uncosted]: replies OpenCode noted no cost for. */
data class UseRow(
    val store: String, val provider: String, val model: String, val tier: Long, val requests: Long,
    val input: Long, val output: Long, val reasoning: Long, val cacheRead: Long, val cacheWrite: Long,
    val cost: Double, val uncosted: Long,
) {
    val tokens: Long get() = input + output + reasoning + cacheRead + cacheWrite
}

/** The use of one step of the chart; [dir] null is every folder. */
data class UseStep(val at: Long, val dir: String?, val row: UseRow)

/** When a provider last answered, and when it last said that a spend limit was reached; 0 for never. */
data class ProviderSaid(val store: String, val provider: String, val okAt: Long, val hitAt: Long)

/** What a server's OpenCode logs said at [at]: numbers and names, never text. */
data class OpenCodeUse(
    val at: Long, val windows: Map<String, List<UseRow>>, val series: List<UseStep>, val step: Long,
    val panes: Map<String, ModelRef> = emptyMap(), val providers: List<ProviderSaid> = emptyList(),
    val stores: Int = 1, val unread: List<String> = emptyList(), val cut: Boolean = false,
    /** Panes whose screen shows the provider's limit text, and since when. */
    val screenHits: Map<String, Long> = emptyMap(),
) {
    /** Why there is no use to show, or null. */
    val problem: String? get() = when {
        stores == 0 -> "No use to read: this server has no OpenCode log in the usual place."
        unread.size >= stores -> "No use to read: " + when (unread.first()) {
            "layout" -> "this version of OpenCode keeps its log in a way the app does not know."
            "slow" -> "OpenCode's log took too long to read."
            else -> "OpenCode's log could not be opened."
        }
        else -> null
    }
}

/** The window of the use that shows without a limit. */
internal const val DAY_WINDOW = "24h"

/**
 * Every way a provider is known to say that a spend limit was reached. 2.3.1: no real one has been seen yet, so these
 * only match a plain statement that has both the limit's name and that it was reached. This is the only list: the server
 * compares the error field of a reply with it, and the phone the end of a pane's screen. Both read it, so keep to what
 * Java and Python understand alike.
 */
internal val SPEND_LIMIT_PATTERNS = listOf(
    """\bspend(?:ing)?[ -]limit\b[^.!?]{0,60}\b(?:reached|exceeded|hit|used up)\b""",
    """\b(?:reached|exceeded|hit|over|used up)\b[^.!?]{0,40}\bspend(?:ing)?[ -]limit\b""",
)

/** Words that turn such a sentence into something else when they stand before its end: advice, a condition, or a limit that is not reached. */
internal const val SPEND_LIMIT_NOT = """\b(?:not|never|until|unless|if|when|once|before|after|avoid|could|would|might|may|will)\b|n't\b"""

private val SPEND_LIMIT = SPEND_LIMIT_PATTERNS.map { Regex(it, RegexOption.IGNORE_CASE) }
private val SPEND_LIMIT_UNLESS = Regex(SPEND_LIMIT_NOT, RegexOption.IGNORE_CASE)
private val SENTENCE = Regex("""(?<=[.!?])\s+""")
private val LINE_FRAME = Regex("""^[\s│┃|╹╻▌▐█■●•✗✘×⚠!]+|[\s│┃|]+$""")

/** A line of its own that says so. A longer line, or a quoted one, is an agent writing about a limit. */
internal fun saysSpendLimit(line: String): Boolean {
    val text = line.replace(LINE_FRAME, "").replace(Regex("""\s+"""), " ")
    return text.length in 1..160 && text.none { it in "\"`“”" } && text.split(SENTENCE).any { part ->
        // What stands after the limit's own words, such as when it resets, does not undo them.
        val hit = SPEND_LIMIT.firstNotNullOfOrNull { it.find(part) }
        hit != null && '?' !in part && !SPEND_LIMIT_UNLESS.containsMatchIn(part.take(hit.range.last + 1))
    }
}

/** Whether the end of an OpenCode pane's screen shows the provider's limit text. */
internal fun spendLimitOnScreen(tail: String): Boolean = tail.lines().any(::saysSpendLimit)

/** What to ask of the server at [nowMs]: the sums of the last day and of each limit's window, and steps for the charts. */
internal fun openCodeRequest(settings: UseSettings, panes: List<Pane>, nowMs: Long): JSONObject {
    val day = nowMs - 86_400_000L
    val windows = JSONArray().put(JSONObject().put("id", DAY_WINDOW).put("from", day))
    var longest = 86_400_000L
    for (l in settings.limits) {
        val start = l.startsAt(nowMs)
        windows.put(JSONObject().put("id", l.id).put("from", start).put("store", l.target.store)
            .put("provider", l.target.provider).put("model", l.target.model).put("dir", l.target.dir))
        // The chart's oldest point needs the whole window before it.
        longest = maxOf(longest, l.freeAfter(nowMs) - nowMs, nowMs - start)
    }
    val span = PLOT_MS + longest
    return JSONObject().put("now", nowMs).put("windows", windows)
        .put("tiers", JSONArray(settings.prices.mapNotNull { it.above }.distinct()))
        .put("series", JSONObject().put("from", nowMs - span).put("step", if (span <= 45 * 86_400_000L) 3_600_000L else 6 * 3_600_000L))
        .put("panes", JSONArray(panes.map { JSONObject().put("id", it.id).put("dir", it.cwd).put("sid", it.namedSession) }))
        .put("limit", JSONArray(SPEND_LIMIT_PATTERNS)).put("not", SPEND_LIMIT_NOT)
}

/** The program's reply to [request], or null when it isn't one. Names stay as they are, to match; [LimitTarget.name] masks them for the screen. */
internal fun parseOpenCodeUse(reply: String, request: JSONObject): OpenCodeUse? = runCatching {
    val o = JSONObject(reply.trim())
    require(o.getInt("v") == 1)
    fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }
    fun JSONArray.name(i: Int) = getString(i)
    fun row(a: JSONArray, i: Int) = UseRow(a.name(i), a.name(i + 1), a.name(i + 2), a.getLong(i + 3), a.getLong(i + 4), a.getLong(i + 5),
        a.getLong(i + 6), a.getLong(i + 7), a.getLong(i + 8), a.getLong(i + 9), a.getDouble(i + 10), a.getLong(i + 11))
    val windows = o.getJSONObject("windows")
    val panes = o.getJSONObject("panes")
    OpenCodeUse(
        request.getLong("now"),
        windows.keys().asSequence().associateWith { id -> windows.getJSONArray(id).arrays().map { row(it, 0) } },
        o.getJSONArray("series").arrays().map { UseStep(it.getLong(0), if (it.isNull(1)) null else it.getString(1), row(it, 2)) },
        request.getJSONObject("series").getLong("step"),
        panes.keys().asSequence().associateWith { id -> panes.getJSONArray(id).let { ModelRef(it.name(0), it.name(1), it.name(2)) } },
        o.getJSONArray("providers").arrays().map { ProviderSaid(it.name(0), it.name(1), it.getLong(2), it.getLong(3)) },
        o.getInt("stores"), o.getJSONArray("unread").arrays().map { it.getString(1) }, o.optBoolean("cut"),
    )
}.getOrNull()

private const val USE_REPLY_LIMIT = 4 * 1024 * 1024

/** Runs the reader from memory on the server; null without an answer. Nothing is written there and no pane is touched. */
internal suspend fun Herdr.readOpenCodeUse(program: ByteArray, settings: UseSettings, panes: List<Pane>, nowMs: Long): OpenCodeUse? {
    val request = openCodeRequest(settings, panes, nowMs)
    val r = pollInput("$PY -I - ${shq(request.toString())}", program, timeoutSeconds = 40)
    return r.out.takeIf { r.exit == 0 && it.length <= USE_REPLY_LIMIT }?.let { parseOpenCodeUse(it, request) }
}
