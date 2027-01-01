package com.billmongan.herdrdroid.herdr

/** One usage limit, normalized to the percent used. */
data class QuotaItem(val label: String, val usedPercent: Double, val resets: String?,
    /** The model group whose allowance this window belongs to (Antigravity: "gemini-shared", "claude-gpt-shared"), or null. */
    val group: String? = null,
    /** 2.3.0: this window was estimated between two readings; [realPercent] keeps the last real figure for holds. */
    val estimated: Boolean = false,
    val realPercent: Double? = null,
    /** 2.3.1: a percent of a limit the user set ([ManualLimit]); [realPercent] is 0 unless that limit may hold a pane. */
    val manual: Boolean = false,
    /** 2.3.5 (hd235-usage): the window's length in seconds, when the reading or the label says it. Needed for pace. */
    val durationSeconds: Long? = null,
    /** Latest observed reset of this allowance, in epoch milliseconds. Only used for display. */
    val observedReset: Long? = null,
    /**
     * 2.3.24: the window pace is measured against, when the provider and the label do not give both ends
     * ([PaceWindow]). Resolved from the agent's known default or earlier resets and kept on the phone.
     */
    val pace: PaceWindow? = null)

/** The model and reasoning effort read from an agent's own screen; either may be unknown. */
data class PaneInfo(val model: String?, val effort: String?)

/**
 * Claude Code's /model picker: the current choice carries a ✔ ("1. Default (recommended) ✔ Fable
 * 5.2", or "2. Opus 5.5 ✔ For complex work…"), and the effort sits below ("◐ Medium effort").
 */
fun claudeModelScreen(screen: String): PaneInfo {
    val lines = screen.lines()
    val picked = lines.lastNotNullOfOrNull { Regex("""^\s*[❯>]?\s*\d+\.\s+(.+?)\s*✔\s*(.*?)\s*$""").find(it) }
    val model = picked?.let { m ->
        val name = m.groupValues[1].trim()
        val rest = m.groupValues[2].trim()
        if (name.startsWith("Default", true) && rest.isNotBlank() && rest.length <= 24) rest else name
    }
    val effort = lines.lastNotNullOfOrNull { Regex("""(?i)\b(low|medium|high|xhigh|max)\s+effort\b""").find(it) }
        ?.groupValues?.get(1)?.lowercase()
    return PaneInfo(model, effort)
}

private inline fun <T, R : Any> List<T>.lastNotNullOfOrNull(f: (T) -> R?): R? {
    for (i in indices.reversed()) f(this[i])?.let { return it }
    return null
}

/** What one agent reported, and when. */
data class QuotaReading(val at: Long, val items: List<QuotaItem>,
    /** Only a last known reading (2.2.32, [lastKnown]): it shows with its age, and neither holds a pane nor skips one. */
    val past: Boolean = false,
    /** The server it was read on when that isn't the pane's own (2.2.32): shown with that name, never as the pane's own figure. */
    val from: String? = null,
    /** The server it was read on can't be reached now, so it shows its age however new it is (2.2.32). */
    val offline: Boolean = false,
    /** 2.3.0: this figure was estimated between two real readings; shown italic and never used to hold a pane. */
    val estimated: Boolean = false) {
    /** It says what this pane's account has used now, so it can hold the pane or skip it. */
    internal val own: Boolean get() = !past && from == null

    /** The limit closest to running out, which is the one worth showing on a card. */
    val tightest: QuotaItem? get() = items.filterNot { it.isContextGauge() }.maxByOrNull { it.usedPercent }

    /**
     * The percent the server list shows: the highest of the agent's *real* usage windows (weekly,
     * daily, hourly, per-model, credits), never a session or context figure (the user, 2026-12-15).
     * "Current session" with no reset is this session's spend, not a plan limit (with one it is the 5-hour limit, 2.2.33), and a per-pane context gauge is
     * not the account's quota at all; both would make two panes of one account disagree.
     *
     * The filter is English-label and known-shape only: a row labelled exactly "Current session" (with no reset) or "This session", a label carrying
     * "context", or a token gauge ("9.8k/202k"), is dropped. Any other real window, whatever it is
     * called, is kept and the highest wins; a window worded in another language is therefore read
     * as-is rather than silently dropped.
     */
    // Only the exact session-row labels are dropped (the user, 2026-12-15): "Current session" (Claude's screen) and "This session".
    // A broader match would also drop a real window that merely mentions the word; widen SESSION_LABELS only for a real screen.
    val plan: QuotaItem?
        get() = pickPlan(items.filterNot { it.isContextGauge() || it.isSessionSpend() }, { it.group }, { it.usedPercent })

    /** Each model group's fullest window, for a provider with more than one group; empty otherwise (2.2.20). */
    val groupPercents: Map<String, Double>
        get() = groupMaxima(items.filterNot { it.isContextGauge() || it.isSessionSpend() }, { it.group }, { it.usedPercent })

    /**
     * What this reading still says at [nowMs] (2.2.20): a limit whose reset has passed since is unknown again, and
     * after two days the whole reading is, whatever it was. Null when nothing is left.
     */
    internal fun current(nowMs: Long): QuotaReading? {
        if (nowMs - at > READING_MAX_AGE_MS) return null
        val seen = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
        val left = items.filterNot { i -> i.resets?.let { resetTime(it, seen) }?.let { it.toInstant().toEpochMilli() <= nowMs } == true }
        return copy(items = left, past = false).takeIf { left.isNotEmpty() }
    }

    /** [current], else the plan last read, marked [past]; null when there was none or it is over two weeks old. */
    internal fun lastKnown(nowMs: Long): QuotaReading? =
        current(nowMs) ?: copy(past = true).takeIf { plan != null && nowMs - at <= LAST_KNOWN_MAX_AGE_MS }
}

/** The last real percent behind an estimate, for every hold, alert and notice comparison (2.3.0). */
internal fun QuotaItem.realUsedPercent(): Double = if (estimated || manual) realPercent ?: usedPercent else usedPercent

/** This reading with every estimated window put back to its last real percent, for holds and notices (2.3.0). */
internal fun QuotaReading.real(): QuotaReading = copy(
    items = items.map { i -> if (i.estimated || i.manual) i.copy(usedPercent = i.realUsedPercent(), estimated = false, realPercent = null, manual = false) else i },
    estimated = false,
)

/** A relative reset label: "in 4h 12m", "6d 21h", "in 2 days". */
private val RELATIVE_RESET = Regex("""^(?:in\s+)?((?:\d{1,6}\s*(?:d|days?|h|hrs?|hours?|m|mins?|minutes?)\s*)+)$""", RegexOption.IGNORE_CASE)
private val RESET_PART = Regex("""(\d+)\s*([a-z]+)""", RegexOption.IGNORE_CASE)
private val CLOCK_SECONDS = Regex("""\d{1,2}:\d{2}:\d{2}""")
private val CLOCK_PART = Regex("""(?i)\d{1,2}:\d{2}|\d{1,2}\s*[ap]\.?m\.?""")
private val MINUTE_PART = Regex("""(?i)\d+\s*(?:m|min|mins|minute|minutes)\b""")
private val DATE_ONLY = Regex("""(?i)^(?:[a-z]{3,9}\.?\s+\d{1,2}(?:st|nd|rd|th)?(?:,?\s+\d{4})?|\d{4}-\d{2}-\d{2})$""")

/** The span of reset times a label can name, read at [at]: [earliest, latest), or null when unreadable.
 *  Providers truncate a relative label to its smallest unit: the Hermes screen fixture pairs "in 6d 21h"
 *  with an absolute "2026-11-18 06:04 EST" and was committed 2026-11-11 13:44 UTC, a 6d 21h 20m gap
 *  floored to the hour. So "in 4h" is [t+4h, t+5h), "2h 15m" is [t+2h15m, t+2h16m), "5d" is
 *  [t+5d, t+6d), and a clock time is its minute (2.3.24). */
internal fun resetSpan(reset: String, at: Long): LongArray? {
    var text = reset.trim().removePrefix("Resets").removePrefix("resets").trim().removePrefix(":").removePrefix("at").trim()
    Regex("""\(([^)]+)\)""").find(text)?.let { m ->
        if (runCatching { java.time.ZoneId.of(m.groupValues[1].trim()) }.isSuccess) text = text.removeRange(m.range).trim()
    }
    RELATIVE_RESET.find(text)?.let { m ->
        var millis = 0L
        var step = 0L
        RESET_PART.findAll(m.groupValues[1]).forEach { p ->
            val n = p.groupValues[1].toLong()
            val unit = when (p.groupValues[2].lowercase().first()) {
                'd' -> 86_400_000L
                'h' -> 3_600_000L
                else -> 60_000L
            }
            millis += n * unit
            if (step == 0L || unit < step) step = unit
        }
        if (step > 0L) {
            val start = at + millis
            return longArrayOf(start, start + step)
        }
    }
    val start = resetMillis(reset, at) ?: return null
    val step = when {
        CLOCK_SECONDS.containsMatchIn(text) -> 1_000L
        CLOCK_PART.containsMatchIn(text) -> 60_000L
        DATE_ONLY.matches(text) -> 86_400_000L
        else -> 60_000L
    }
    return longArrayOf(start, start + step)
}

/** Whether a label names its reset to the minute (minutes or a clock time), so ten minutes of slack apply. */
internal fun isPreciseReset(reset: String): Boolean =
    MINUTE_PART.containsMatchIn(reset) || CLOCK_PART.containsMatchIn(reset)

/** Whether two reset texts name the same window (2.3.0; 2.3.24): their spans, each read at its own time,
 *  overlap, or are separated by at most ten minutes when both labels are precise and by at most one
 *  minute otherwise. */
internal fun sameResetTime(left: String?, atLeft: Long, right: String?, atRight: Long): Boolean {
    if (left == null || right == null) return left == right
    val a = resetSpan(left, atLeft) ?: return left == right
    val b = resetSpan(right, atRight) ?: return left == right
    if (a[0] < b[1] && b[0] < a[1]) return true
    val gap = if (a[1] <= b[0]) b[0] - a[1] else a[0] - b[1]
    val slack = if (isPreciseReset(left) && isPreciseReset(right)) 10 * 60_000L else 60_000L
    return gap > 0 && gap <= slack
}

internal fun resetMillis(reset: String, at: Long): Long? =
    runCatching { java.time.Instant.parse(reset).toEpochMilli() }.getOrNull()
        ?: resetTime(reset, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))?.toInstant()?.toEpochMilli()

/** Some providers are read once a day, so one missed reading still shows (with its age) and a second does not. */
internal const val READING_MAX_AGE_MS = 48 * 3_600_000L

/** Older than this a figure says nothing, even with its age: it is what a version long replaced once saved. */
private const val LAST_KNOWN_MAX_AGE_MS = 14 * 86_400_000L

/** What these readings still say at [nowMs] ([QuotaReading.current]); an agent with nothing left is dropped. */
internal fun Map<String, QuotaReading>.current(nowMs: Long): Map<String, QuotaReading> =
    mapNotNull { (key, r) -> r.current(nowMs)?.let { key to it } }.toMap()

/** What was last read of each agent ([QuotaReading.lastKnown]). */
internal fun Map<String, QuotaReading>.lastKnown(nowMs: Long): Map<String, QuotaReading> =
    mapNotNull { (key, r) -> r.lastKnown(nowMs)?.let { key to it } }.toMap()

/** A session or context gauge cannot supersede a usable plan window, even if read later. */
internal fun QuotaReading.supersedes(previous: QuotaReading?, nowMs: Long): Boolean {
    if (previous == null || previous.at > nowMs + 5 * 60_000L) return true
    val hasPlan = current(nowMs)?.plan != null
    val hadPlan = previous.current(nowMs)?.plan != null
    return if (hasPlan != hadPlan) hasPlan else at > previous.at
}

internal fun Map<String, QuotaReading>.withNewest(new: Map<String, QuotaReading>, nowMs: Long): Map<String, QuotaReading> =
    this + new.filter { (key, r) -> r.supersedes(this[key], nowMs) }

/**
 * The same reading with the computer's zone ([offsetMinutes] east of UTC, null when not known) added to a reset that
 * names a date and a time but no zone ("December 22, 12:44"): the computer wrote it in its own time, not the phone's.
 */
internal fun QuotaReading.resetsInZone(offsetMinutes: Int?): QuotaReading = if (offsetMinutes == null) this else copy(items = items.map { i ->
    val named = i.resets?.trim()?.takeIf { it.matches(DATE_AND_TIME) } ?: return@map i
    i.copy(resets = "$named (GMT${java.time.ZoneOffset.ofTotalSeconds(offsetMinutes * 60).id.removeSuffix("Z")})")
})

private val DATE_AND_TIME = Regex("""[A-Za-z]{3,9} \d{1,2},? \d{1,2}:\d{2}""")

/** Short name of the window a limit's label tells of ("week", "5h", "Gemini week"); null when it doesn't say. */
internal fun quotaWindowName(label: String): String? {
    fun has(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(label)
    val days = Regex("\\b(\\d+)[ -]?days?\\b", RegexOption.IGNORE_CASE).find(label)?.groupValues?.get(1)
    val length = when {
        has("week|\\b7[ -]?day") -> "week"
        has("\\b5[ -]?h|five[ -]hour") || isFiveHourLabel(label) || WINDOW_FIVE_HOUR.matches(label) -> "5h"
        has("month") -> "month"
        days != null && days != "1" -> "$days days"
        days == "1" || has("\\b(day|daily)\\b") -> "day"
        has("window$") -> "window"
        else -> return null
    }
    val models = when {
        has("claude") && has("gpt") -> "Claude/GPT"
        else -> Regex("\\b(gemini|opus|sonnet|haiku|fable)\\b", RegexOption.IGNORE_CASE).find(label)?.value?.replaceFirstChar { it.uppercase() }
    }
    return listOfNotNull(models, length).joinToString(" ")
}

/** A context-window figure or token gauge: never a usage limit, so it neither shows nor holds a pane. */
private val SESSION_LABELS = setOf("current session", "this session")

/**
 * The session row: the exact label, or the parser's "Heading · label" form, and nothing wider. A provider-prefixed
 * "anthropic Current session" (ompUsage) is therefore kept: no omp window is known by that name, and a wider rule
 * would drop real windows such as "Weekly current session".
 */
private fun isSessionLabel(label: String): Boolean = label.substringAfterLast(" · ").trim().lowercase() in SESSION_LABELS

/**
 * 2.2.33: on a plan with a 5-hour limit, Claude's "Current session" row is that limit, and it says when it resets.
 * Without a reset it is only what this session spent.
 */
private fun isFiveHourLabel(label: String): Boolean = label.substringAfterLast(" · ").trim().equals("current session", true)

private fun QuotaItem.isSessionSpend() = isSessionLabel(label) && !(isFiveHourLabel(label) && resets != null)

/** A real plan window that can be estimated between two readings; a context gauge or session spend never is (2.3.0). */
internal fun QuotaItem.isEstimableWindow() = !isContextGauge() && !isSessionSpend()

private fun QuotaItem.isContextGauge() = isContextGaugeLabel(label)

/**
 * Windows that share an allowance form a group; a provider can have several (Antigravity: Gemini, and Claude with GPT).
 * Each group is as full as its fullest window, and the provider is as full as the group with the most room, since the
 * agent can switch to a model there. A window with no group counts in every group. One group, or none: the fullest window.
 */
internal fun <T> groupMaxima(windows: List<T>, group: (T) -> String?, percent: (T) -> Double): Map<String, Double> {
    val names = windows.mapNotNull(group).distinct()
    if (names.size < 2) return emptyMap()
    val shared = windows.filter { group(it) == null }
    return names.associateWith { g -> (windows.filter { group(it) == g } + shared).maxOf(percent) }
}

/** The window that stands for the provider: the fullest one in its roomiest group, else the fullest of all. */
internal fun <T> pickPlan(windows: List<T>, group: (T) -> String?, percent: (T) -> Double): T? {
    val maxima = groupMaxima(windows, group, percent)
    if (maxima.isEmpty()) return windows.maxByOrNull(percent)
    val roomiest = maxima.minByOrNull { it.value }!!.key
    return windows.filter { group(it) == roomiest || group(it) == null }.maxByOrNull(percent)
}

/**
 * The window the title bar and the agent lists show for a pane on [model] (2.2.20): with several model groups, the fullest
 * window of that model's group (null when the model is unknown); with one group or none, the same as [QuotaReading.plan].
 */
internal fun QuotaReading.planForModel(model: String?): QuotaItem? {
    if (groupPercents.isEmpty()) return plan
    val group = quotaGroupOfModel(model) ?: return null
    return items.filterNot { it.isContextGauge() || it.isSessionSpend() }
        .filter { it.group == group || it.group == null }.maxByOrNull { it.usedPercent }
}

/** The real plan windows that apply to [model]: that model's group for grouped providers, else all real windows. */
internal fun QuotaReading.itemsForModel(model: String?): List<QuotaItem> {
    val active = items.filterNot { it.isContextGauge() || it.isSessionSpend() }
    if (groupPercents.isEmpty()) return active
    val group = quotaGroupOfModel(model) ?: return active
    return active.filter { it.group == group || it.group == null }
}

/** "Gemini" for "gemini-shared", "Claude and GPT" for "claude-gpt-shared"; any other group by its own name. */
internal fun quotaGroupName(group: String): String = when (group) {
    "gemini-shared" -> "Gemini"
    "claude-gpt-shared" -> "Claude and GPT"
    else -> group.removeSuffix("-shared").replace('-', ' ').replaceFirstChar { it.uppercase() }
}

private val ORCHESTRATOR_PREFIX = Regex("""^orchestrator\s+·\s+""", RegexOption.IGNORE_CASE)

/** The group the model named on an agent's screen belongs to ("Gemini 4 Neon", "Claude Sonnet 5.5", "GPT-6"), or null. */
internal fun quotaGroupOfModel(model: String?): String? {
    val name = model?.trim()?.replaceFirst(ORCHESTRATOR_PREFIX, "") ?: return null
    return when (name.lowercase().takeWhile { it.isLetter() }) {
        "gemini", "orchestrator" -> "gemini-shared"
        "claude", "gpt" -> "claude-gpt-shared"
        else -> null
    }
}

/**
 * When a model group is full while another has room, which one is full and which has room (2.2.20). With [model], only
 * when that model is in a full group; null when the provider has one group, none is full, or none has room.
 */
internal fun quotaGroupNote(reading: QuotaReading?, model: String? = null, threshold: Double = CrossServerNotice.DEFAULT_QUOTA_THRESHOLD.toDouble()): String? {
    val groups = reading?.takeIf { it.own }?.groupPercents?.takeIf { it.isNotEmpty() } ?: return null
    val room = groups.entries.filter { it.value < threshold }.sortedBy { it.value }
    val full = groups.entries.filter { it.value >= threshold }.sortedByDescending { it.value }
    if (room.isEmpty() || full.isEmpty()) return null
    val mine = quotaGroupOfModel(model)
    if (mine != null && full.none { it.key == mine }) return null
    val on = full.firstOrNull { it.key == mine } ?: full.first()
    val has = room.joinToString(", ") { "${quotaGroupName(it.key)} (${it.value.toInt()}% used)" }
    return "${quotaGroupName(on.key)} is full (${on.value.toInt()}% used); $has has room."
}

/**
 * The one predicate for "this label is a context gauge", shared by [QuotaReading] and [parseQuota].
 * It names the gauge shapes ("Context window", "Current context", "ctx ...", a token count over a
 * token limit) instead of any label containing "context", so a real quota window such as
 * "Context-aware weekly limit" is kept.
 */
internal fun isContextGaugeLabel(label: String): Boolean = CONTEXT_GAUGE.containsMatchIn(label) || TOKEN_GAUGE.containsMatchIn(label)

private val CONTEXT_GAUGE = Regex("""(?i)^\s*(?:current\s+)?context(?:\s+(?:window|used|left|usage|length|remaining))?\s*:?\s*$|\bcontext\s+(?:window|used|left|usage|length)\b|\bctx\b""")

/**
 * How one kind of agent reports its usage limits without a model call: a slash command its own
 * program answers, and the keys that close the answer afterward. Profiles are chosen by the agent
 * herdr reports for a pane, never by pane id, so a pane that changes agents gets the right one.
 */
data class QuotaProfile(
    val agents: Set<String>,
    val command: String,
    val closeKeys: List<String>,
    val waitMillis: Long,
    /** A percentage with no "used" or "left" beside it means the amount left (Antigravity's bars). */
    val bareMeansLeft: Boolean = false,
    /**
     * The agent opens its usage screen even while it is working, without interrupting the work
     * (checked for Claude Code). Other agents are asked only when idle or done.
     */
    val whileWorking: Boolean = false,
    /**
     * A hint shown by a modal usage screen. This is not sufficient to authorize any key.
     */
    val openMarker: Regex? = null,
    /**
     * A command that shows what the footer does not: Claude's /model (model and effort) or Hermes's
     * /reasoning (effort). [parseInfo] reads its screen.
     */
    val infoCommand: String? = null,
    val parseInfo: ((String) -> PaneInfo)? = null,
    /**
     * How often to check. Agents whose usage screen closes without a trace are checked more often;
     * agents that print their usage into the conversation stay at 30 minutes to keep it uncluttered.
     */
    val everyMinutes: Int = 30,
    /**
     * A shell command that reports usage without touching the pane (Oh My Pi: `omp usage --json`).
     * When set, [command] is not typed anywhere and [parseCli] reads the command's output.
     */
    val cliCommand: String? = null,
    val parseCli: ((String) -> List<QuotaItem>)? = null,
    /**
     * The provider this agent's account is listed under in the server's saved quota report (2.2.20). The report is
     * read when the agent has no source of its own ([cliCommand], [screenUsage]) or that one gave nothing.
     */
    val reportProvider: String? = null,
    /**
     * The account has several model groups whose figures differ (Antigravity). With no known model
     * such an account shows nothing rather than another group's figure.
     */
    val groupedModels: Boolean = false,
    /**
     * Usage the agent always shows on its own screen (Mistral Vibe's footer gauge). When set, the
     * pane's screen is only read, nothing is typed, and the agent's status doesn't matter.
     */
    val screenUsage: ((String) -> List<QuotaItem>)? = null,
) {
    /** The account's figure can only have come from the server's saved quota report. */
    internal val reportOnly: Boolean get() = reportProvider != null && cliCommand == null && screenUsage == null
    internal val hasPassiveSource: Boolean get() = (cliCommand != null && parseCli != null) || screenUsage != null || reportProvider != null

    /** Minimum normal interval for this source, before considering its windows. */
    internal fun everyMs(inFront: Boolean): Long = (if (inFront && reportProvider != null && !reportOnly) 1 else everyMinutes) * 60_000L
}

internal suspend fun Herdr.withReportFallback(profile: QuotaProfile, live: QuotaReading?): QuotaReading? {
    val provider = profile.reportProvider ?: return live
    if (live != null && provider != "vibe") return live
    val saved = try {
        savedReport()?.let { com.billmongan.herdrdroid.quota.savedReportReading(it, provider) }
    } catch (e: HerdrError) {
        if (live == null) throw e
        null
    }
    return live?.withVibeReset(saved) ?: saved
}

/** Vibe's live gauge has no clock. Use only a recent reset for the same plan. */
internal fun QuotaReading.withVibeReset(saved: QuotaReading?): QuotaReading {
    val gauge = items.singleOrNull() ?: return this
    if (gauge.label != "Vibe usage" || gauge.resets != null || saved == null ||
        at - saved.at !in 0L..com.billmongan.herdrdroid.quota.QUOTA_REPORT_MAX_AGE_MS) return this
    val window = saved.items.singleOrNull() ?: return this
    if (!window.label.startsWith("Vibe ") || gauge.usedPercent < window.usedPercent) return this
    val reset = window.resets ?: return this
    val until = runCatching { java.time.Instant.parse(reset) }.getOrNull() ?: return this
    if (!until.isAfter(java.time.Instant.ofEpochMilli(at))) return this
    val duration = window.durationSeconds ?: windowLengthMs(window.label, until.toEpochMilli(),
        java.time.ZoneId.systemDefault())?.div(1000)
    return copy(items = listOf(gauge.copy(resets = reset, durationSeconds = duration)))
}

/**
 * Mistral Vibe's footer: "~/agents/vibe      usage ▏      0% · ctx ▎   9.81k/202k". The gauge is
 * the plan's usage; the context gauge after it is not a limit.
 */
fun vibeFooterUsage(screen: String): List<QuotaItem> {
    val line = screen.lines().lastOrNull { Regex("""\busage\s""").containsMatchIn(it) && it.contains("ctx") } ?: return emptyList()
    val m = Regex("""\busage\s*[▏▎▍▌▋▊▉█▇\s]*?(\d{1,3}(?:\.\d+)?)\s*%""").find(line) ?: return emptyList()
    val pct = m.groupValues[1].toDoubleOrNull() ?: return emptyList()
    return listOf(QuotaItem("Vibe usage", pct.coerceIn(0.0, 100.0), null))
}

/**
 * `muse usage --json` (Muse Code 1.4.20, 1.4.5): `{"allowance": {"tier", "window": {"usedPercent",
 * "resetsAtMs"}, "weekly": {...}}, "reason", "schemaVersion": 1}`. With no data yet ("reason":
 * "server_sent_no_usage") there is no allowance, and the card shows no usage.
 */
fun museUsage(json: String): List<QuotaItem> {
    val root = try {
        org.json.JSONObject(json.trim())
    } catch (_: org.json.JSONException) {
        json.lineSequence().map(String::trim).filter { it.startsWith("{") }.lastOrNull()?.let { line ->
            try { org.json.JSONObject(line) } catch (_: org.json.JSONException) { null }
        } ?: return emptyList()
    }
    val a = root.optJSONObject("allowance") ?: return emptyList()
    val out = mutableListOf<QuotaItem>()
    for ((key, label) in listOf("window" to "Muse window", "weekly" to "Muse weekly")) {
        val w = a.optJSONObject(key) ?: continue
        if (!w.has("usedPercent")) continue
        val used = w.optDouble("usedPercent")
        if (used.isNaN()) continue
        val resets = w.optLong("resetsAtMs", 0L).takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).toString() }
        // Keep the stable labels shared with saved history and the native quota report.
        out += QuotaItem(label, used.coerceIn(0.0, 100.0), resets, durationSeconds = parsedDurationSeconds(label))
    }
    return out
}

internal const val SAVED_QUOTA_REPORT_COMMAND = "python3 -B ~/.hermes/scripts/subscription_quota_entrypoint.py --report"

/**
 * `omp usage --json`: `{reports: [{provider, limits: [{label, window: {label, resetLabel, resetsAt},
 * amount: {usedFraction, used, limit, remainingFraction}}]}]}`. Accounts signed in to Oh My Pi
 * itself report here; providers reached through pi-openai-compat (llmproxy) do not, so with none
 * signed in this is empty and the card simply shows no usage.
 */
fun ompUsage(json: String): List<QuotaItem> {
    val root = org.json.JSONObject(json.trim())
    val reports = root.optJSONArray("reports") ?: return emptyList()
    val out = mutableListOf<QuotaItem>()
    for (i in 0 until reports.length()) {
        val rep = reports.optJSONObject(i) ?: continue
        val provider = rep.optString("provider")
        val limits = rep.optJSONArray("limits") ?: continue
        for (j in 0 until limits.length()) {
            val l = limits.optJSONObject(j) ?: continue
            val a = l.optJSONObject("amount") ?: continue
            val used = when {
                a.has("usedFraction") -> a.optDouble("usedFraction") * 100
                a.has("remainingFraction") -> (1 - a.optDouble("remainingFraction")) * 100
                a.has("used") && a.optDouble("limit", 0.0) > 0 -> a.optDouble("used") / a.optDouble("limit") * 100
                else -> continue
            }
            if (used.isNaN()) continue
            val w = l.optJSONObject("window")
            val label = listOf(provider, l.optString("label").ifBlank { w?.optString("label").orEmpty() })
                .filter { it.isNotBlank() }.joinToString(" ")
            val resets = w?.optString("resetLabel")?.ifBlank { null }
                ?: w?.optLong("resetsAt", 0L)?.takeIf { it > 0 }?.let {
                    java.text.SimpleDateFormat("MMM d, h:mma", java.util.Locale.US).format(java.util.Date(it))
                }
            out += QuotaItem(label.ifBlank { "Usage" }, used.coerceIn(0.0, 100.0), resets)
        }
    }
    return out
}

/** Recognize the live Claude usage panel without treating a shared Esc hint as proof. */
internal fun claudeUsageOpen(screen: String): Boolean = claudeUsageFrame(screen) != null

private fun overlayLines(screen: String) = forPhone(screen).lines().takeLast(60)
    .map { it.trim().trim('│', '┃', '|').trim() }.filter { it.isNotEmpty() }

private fun claudeUsageFrame(screen: String): List<String>? {
    val lines = overlayLines(screen)
    val footer = lines.indexOfLast { CLAUDE_USAGE_CLOSE.containsMatchIn(it) }
    if (footer < 0 || lines.drop(footer + 1).any { it.any(Char::isLetterOrDigit) || CLAUDE_INPUT.containsMatchIn(it) }) return null
    val top = lines.take(footer).indexOfLast { CLAUDE_USAGE_SECTION.matches(it) }
    if (top < 0) return null
    val body = lines.subList(top + 1, footer)
    val header = lines.take(top).indexOfLast { CLAUDE_USAGE_HEADER.matches(it) }
    val frame = lines.subList(if (header >= 0) header else top, footer + 1)
    if (body.any { !CLAUDE_USAGE_ROW.matches(it) } || frame.dropLast(1).any { CLAUDE_USAGE_CLOSE.matches(it) || CLAUDE_INPUT.containsMatchIn(it) || CLAUDE_OPTION.containsMatchIn(it) || it.endsWith("?") }) return null
    if (header < 0 && body.none { CLAUDE_USAGE_DETAIL.containsMatchIn(it) }) return null
    return frame
}

private val CLAUDE_USAGE_CLOSE = Regex("""^(?:press )?esc(?: to (?:cancel|close|exit|dismiss|go back))?(?:\s*(?:[·•]|$).*)?$""", RegexOption.IGNORE_CASE)
private val CLAUDE_USAGE_HEADER = Regex("""(?:Settings\s+)?Status\s+Config\s+Usage(?:\s+Stats)?""", RegexOption.IGNORE_CASE)
private val CLAUDE_USAGE_SECTION = Regex("""(?:Current session|Current week(?:\s+\([^)]*\))?|Usage credits|Extra usage|Usage limits)(?:\s+·\s+Resets .+)?""", RegexOption.IGNORE_CASE)
private val CLAUDE_USAGE_ROW = Regex("""(?:[\p{So}\p{Pd}▀-▟↓↑─━\s]*\d+(?:\.\d+)?%\s+(?:used|left)|Resets\s+[^?]+|Loading(?:\.{3}|…)?|\([^()]+\)|[▀-▟↓↑─━\s]+)""", RegexOption.IGNORE_CASE)
private val CLAUDE_USAGE_DETAIL = Regex("""\d+(?:\.\d+)?%\s+(?:used|left)|\bresets\b|\bloading\b""", RegexOption.IGNORE_CASE)
private val CLAUDE_INPUT = Regex("""^[❯›>]""")
private val CLAUDE_OPTION = Regex("""^\d+[.)]\s""")

/**
 * Only known live layouts may authorize an explicit Escape. For Claude that is its usage panel, or
 * (2.1.4) its /btw side-question panel ([claudeBtwOverlay]), which Esc closes the same way.
 */
internal fun dismissibleUsageFrame(agent: String?, visible: String): List<String>? =
    exactUsageFrame(agent, visible) ?: infoPanelOn(agent, visible)?.takeIf { it.known }?.frame

/**
 * The exact layouts known in 2.1.4 and 2.1.5. 2.2.1: kept as positive evidence for [infoPanelOn],
 * which also recognizes the other informational panels structurally, for every agent.
 */
internal fun exactUsageFrame(agent: String?, visible: String): List<String>? = when (agent) {
    "claude" -> claudeUsageFrame(visible)?.takeIf { frame ->
        CLAUDE_USAGE_HEADER.matches(frame.first()) && frame.drop(1).dropLast(1).all {
            CLAUDE_USAGE_SECTION.matches(it) || CLAUDE_USAGE_ROW.matches(it) ||
                it == "Session" || CLAUDE_USAGE_COST.matches(it)
        }
    } ?: claudeBtwOverlay(visible)?.let { listOf("/btw " + it.question) + it.body }
    "kiro" -> {
        val lines = overlayLines(visible)
        val top = lines.indexOfLast { it == "/usage" }
        lines.drop(top.coerceAtLeast(0)).takeIf { top >= 0 && KIRO_USAGE.matches(it.joinToString("\n")) }
    }
    "grok" -> grokUsageFrame(visible)
    "agy" -> agyUsageFrame(visible)
    else -> null
}

/**
 * Grok 1.0.92's session/usage dialog (2.1.4): a light box drawn over the chat whose last row is
 * "Tab switch  |  ↑/↓ scroll  |  c copy session ID  |  Esc close", with Grok's own composer box and
 * shortcut hint still drawn under it. The box may sit to the right of chat text, so its rows are
 * found by the column of the footer's left border. Below the box only blank rows, Grok's composer
 * box (empty: a draft is never under it) and its "Shift+Tab:mode" hint may follow.
 */
private fun grokUsageFrame(visible: String): List<String>? {
    val rows = stripAnsi(visible).lines().map { it.trimEnd() }.takeLast(60)
    val footerAt = rows.indexOfLast { GROK_USAGE_FOOTER.containsMatchIn(it) }
    if (footerAt < 0) return null
    val footerRow = rows[footerAt]
    val hit = GROK_USAGE_FOOTER.find(footerRow) ?: return null
    val col = footerRow.lastIndexOf('│', hit.range.first)
    if (col < 0 || footerRow.substring(col + 1, hit.range.first).isNotBlank()) return null
    val right = footerRow.indexOf('│', hit.range.last + 1)
    if (right < 0 || footerRow.substring(hit.range.last + 1, right).isNotBlank()) return null
    fun at(row: String, c: Char) = row.length > col && row[col] == c
    val bottomAt = (footerAt + 1 until rows.size).firstOrNull { rows[it].isNotBlank() } ?: return null
    val bottom = rows[bottomAt]
    if (!at(bottom, '└') || bottom.length <= right || bottom[right] != '┘' || bottom.substring(col + 1, right).any { it != '─' }) return null
    var topAt = -1
    for (i in footerAt - 1 downTo 0) {
        val r = rows[i]
        if (at(r, '┌')) { topAt = i; break }
        if (!at(r, '│') || r.length <= right || r[right] != '│') return null
    }
    if (topAt < 0 || rows[topAt].length <= right || rows[topAt][right] != '┐') return null
    // Nothing but Grok's own chrome under the box: an empty composer and its hint line.
    val under = rows.drop(bottomAt + 1).map { it.trim() }.filter { it.isNotEmpty() }
    if (!under.all { it.startsWith('╭') || it.startsWith('╰') || GROK_EMPTY_COMPOSER.matches(it) || it.startsWith("Shift+Tab:mode") }) return null
    return rows.subList(topAt, bottomAt + 1).map { it.substring(col.coerceAtMost(it.length)).trim() }
}

private val GROK_USAGE_FOOTER = Regex("""Tab switch\s+[|│]\s+↑/↓ scroll\s+[|│]\s+c copy session ID\s+[|│]\s+Esc close""")
private val GROK_EMPTY_COMPOSER = Regex("""^│\s*❯\s*│$""")

/**
 * Antigravity's usage screen (2.1.4): limits read as bare percentages over its scroll footer
 * "↑/↓ Scroll · pgup/pgdown Page · ctrl+end Bottom · ctrl+home Top · esc Close", with at most its
 * model footer under it (the layout in QuotaTest.antigravityFooterUnderDialog).
 */
private fun agyUsageFrame(visible: String): List<String>? {
    val rows = stripAnsi(visible).lines().map { it.trim() }.takeLast(60)
    val footerAt = rows.indexOfLast { it == AGY_USAGE_FOOTER }
    if (footerAt < 0) return null
    val under = rows.drop(footerAt + 1).filter { it.isNotEmpty() }
    if (under.size > 1 || under.any { !AGY_MODEL_FOOTER.matches(it) }) return null
    val body = rows.subList(0, footerAt)
    if (parseQuota(body.joinToString("\n"), bareMeansLeft = true).isEmpty()) return null
    return rows.subList((footerAt - 20).coerceAtLeast(0), footerAt + 1)
}

private const val AGY_USAGE_FOOTER = "↑/↓ Scroll · pgup/pgdown Page · ctrl+end Bottom · ctrl+home Top · esc Close"
private val AGY_MODEL_FOOTER = Regex("""^[^│·]+·\s*(?:minimal|low|medium|high|xhigh|max)$""")

/**
 * The usage dialogs the app may open and must close (2.1.4): the agents whose usage command in
 * [QuotaProfiles] draws a modal screen that Esc closes. Codex's /status, Copilot's and Hermes's
 * /usage print into the conversation and leave nothing open.
 */
internal val USAGE_DIALOG_AGENTS = setOf("claude", "kiro", "grok", "agy")

/** True when [text], sent to [agent], is that agent's usage command, which opens its usage dialog. */
internal fun opensUsageDialog(agent: String?, text: String): Boolean {
    val a = agent?.let(::canonicalAgent) ?: return false
    if (a !in USAGE_DIALOG_AGENTS) return false
    val p = QuotaProfiles.forAgent(a) ?: return false
    return p.closeKeys.isNotEmpty() && text.trim().substringBefore(' ').equals(p.command, ignoreCase = true)
}

/**
 * An agent's usage dialog is drawn on [visible], in its known layout or (Grok, Antigravity) by its
 * close hint (2.1.4). For holding sends and hiding the draft card only, never for sending a key.
 */
internal fun usageScreenShown(agent: String?, visible: String): Boolean =
    dismissibleUsageFrame(agent, visible) != null || (agent in setOf("grok", "agy") && usageDialogHint(agent, visible)) ||
        infoPanelOn(agent, visible) != null

/**
 * A loose sign that an agent's usage dialog is still drawn, used only to refuse to call it closed
 * (never to send a key): its own close hint is on screen even though the strict layout didn't match.
 */
internal fun usageDialogHint(agent: String?, visible: String): Boolean {
    // 2.2.1: any informational panel that may be open, for every agent ([infoPanelOn]).
    if (infoPanelOn(agent, visible) != null) return true
    val tail = stripAnsi(visible).lines().takeLast(40).joinToString("\n")
    return when (agent) {
        "grok" -> tail.contains("c copy session ID") && tail.contains("Esc close")
        "agy" -> tail.contains("esc Close")
        "kiro" -> tail.contains("esc to close", ignoreCase = true) && tail.contains("/usage")
        "claude" -> claudeUsageOpen(tail) || tail.lines().lastOrNull { it.isNotBlank() }?.trim()?.endsWith("Esc to close") == true &&
            tail.lines().any { it.startsWith("  /btw ") }
        else -> false
    }
}

private val CLAUDE_USAGE_COST = Regex("""Total cost:\s+\$[\d,.]+""")
/**
 * Kiro's /usage panel, top to bottom. 2.1.5: the "This session: N credits" row is not always drawn
 * (a 2026-11-22 pane showed none), and without it the panel wasn't known, so it was never closed.
 */
private val KIRO_USAGE = Regex("""/usage\n─+\n(?:This session: [\d.]+ credits\n)?Estimated Usage \| resets on \d{4}-\d{2}-\d{2} \| [\w ]+\nCredits \([\d.]+ of [\d.]+ covered in plan\)\n[▀-▟ \t]+[\d.]+%\nTo manage your plan navigate to app\.kiro\.dev/account/usage\n─+\nesc to close[ \t]+Tab to switch to /context""", RegexOption.IGNORE_CASE)

/** A coarse read-only parser for usage or model screens. Not a predicate for sending keys. */
fun QuotaProfile.screenOpen(screen: String): Boolean {
    val marker = openMarker ?: return false
    val tail = screen.lines().takeLast(40).joinToString("\n")
    if (!marker.containsMatchIn(tail)) return false
    if ("claude" in agents && claudeUsageOpen(tail)) return true
    if ("claude" !in agents && parseQuota(tail, bareMeansLeft).isNotEmpty()) return true
    // The model screen counts only by its picked model (the ✔ line); "high effort" alone can
    // appear in ordinary conversation text.
    return parseInfo?.invoke(tail)?.model != null
}

object QuotaProfiles {
    /** Agents on free model routes: they have no plan of their own, so a pane's figure is never their quota (2.2.20). */
    internal val NO_PLAN = setOf("pi", "omp", "opencode", "freehand")

    internal fun noPlan(agent: String?): Boolean {
        val base = agent?.let { canonicalAgent(NUMBER_SUFFIX.replace(it.trim().lowercase(), "")) } ?: return false
        return ruleAgent(base) in NO_PLAN
    }

    /**
     * Agents checked on the computer this was built against. pi and OpenCode have no usage limit
     * to read (OpenCode's /stats is a token history), so they have no profile and are skipped.
     */
    val builtIn = listOf(
        QuotaProfile(
            // Not while working: Claude queues a command typed mid-turn and opens the screen only
            // when the turn ends, after the app has stopped watching, which left it stuck open
            // (2026-11-12). Idle panes only, like every other agent.
            // No /model: its picker could stay open when it was drawn differently than expected
            // (2026-11-12, twice). Claude's model now comes from its own session log
            // (Herdr.logModels), so nothing but /usage is ever typed into a Claude pane.
            setOf("claude"), "/usage", listOf("esc"), 3_000,
            // Newer Claude Code versions word the close hint differently.
            openMarker = Regex("""esc to (cancel|close|exit|dismiss|go back)|press esc|esc ·""", RegexOption.IGNORE_CASE),
            // Kept to recognize a model picker; never typed or closed by a usage check.
            parseInfo = ::claudeModelScreen,
            everyMinutes = 10,
            // 2.2.19 (the user: "each Claude shows a different quota"): Claude's account usage comes from the
            // server's saved quota report, read without touching any pane, so every Claude pane on the
            // server shows the same account figure. A server without the report shows no Claude usage.
            // 2.2.20: so does every other agent's with no source of its own. Until then nothing had
            // replaced the figure an old version typed /status or /usage for.
            reportProvider = "claude",
        ),
        QuotaProfile(setOf("codex"), "/status", emptyList(), 2_500, everyMinutes = 10, reportProvider = "codex"),
        QuotaProfile(setOf("copilot"), "/usage", emptyList(), 3_000, everyMinutes = 10, reportProvider = "copilot"),
        // Grok's /usage opens a session/usage dialog over the chat that only Esc closes; while it is
        // open, typed text goes nowhere (2026-11-21). The app types this only when you send it from
        // the composer, and then closes it and checks that it closed ([closeUsageAndVerify]).
        QuotaProfile(
            setOf("grok"), "/usage", listOf("esc"), 3_000,
            openMarker = Regex("Esc close", RegexOption.IGNORE_CASE), everyMinutes = 10, reportProvider = "grok",
        ),
        QuotaProfile(
            setOf("agy", "antigravity"), "/usage", listOf("esc"), 3_500,
            bareMeansLeft = true, openMarker = Regex("esc Close", RegexOption.IGNORE_CASE), everyMinutes = 10,
            reportProvider = "gemini", groupedModels = true,
        ),
        QuotaProfile(
            setOf("omp"), "", emptyList(), 0,
            cliCommand = "omp usage --json", parseCli = ::ompUsage,
        ),
        // Kiro's /usage opens a panel ("Credits (0.06 of 50 covered in plan)" over a bar and a
        // percentage) that closes with Esc; its hint is "esc to close". Checked 2026-11-13.
        QuotaProfile(
            setOf("kiro"), "/usage", listOf("esc"), 3_000,
            openMarker = Regex("esc to close", RegexOption.IGNORE_CASE), everyMinutes = 10, reportProvider = "kiro",
        ),
        // Muse Code (1.4.5): `muse usage --json` reports the plan's window and weekly allowance
        // without a model turn and without touching the pane. The launcher's update check is off for it.
        QuotaProfile(
            setOf("muse"), "", emptyList(), 0,
            cliCommand = "MUSE_NO_AUTO_UPDATE=1 muse usage --json", parseCli = ::museUsage, everyMinutes = 15,
            reportProvider = "muse",
        ),
        // Vibe keeps its usage gauge in the footer, so it is read off the screen, never typed for.
        QuotaProfile(setOf("vibe"), "", emptyList(), 0, screenUsage = ::vibeFooterUsage, everyMinutes = 10, reportProvider = "vibe"),
        QuotaProfile(
            setOf("hermes"), "/usage", emptyList(), 2_500,
            infoCommand = "/reasoning",
            everyMinutes = 30,
            parseInfo = { screen -> PaneInfo(null, Regex("""Reasoning effort:\s+(\S+)""").findAll(screen).lastOrNull()?.groupValues?.get(1)) },
        ),
    )

    /** The key quota readings are filed under, shared by every pane running that agent. */
    fun key(agent: String?): String? = forAgent(agent)?.agents?.first()

    fun forAgent(agent: String?): QuotaProfile? {
        val a = agent?.trim()?.lowercase() ?: return null
        val kind = canonicalAgent(a)
        builtIn.firstOrNull { kind in it.agents }?.let { return it }
        // A temporary herdr tab reports "claude-tmp2"; the program behind it is still claude.
        val base = canonicalAgent(NUMBER_SUFFIX.replace(kind, ""))
        if (base == "claude code" || base.substringAfterLast('/') in setOf("claude", "claude-code", "claude_code", "claudecode")) {
            return builtIn.first { "claude" in it.agents }
        }
        if (base != kind) builtIn.firstOrNull { base in it.agents }?.let { return it }
        return null
    }
}

/** What a temporary or numbered pane adds to its agent's name: "claude-tmp2", "claude2", "claude-3". */
private val NUMBER_SUFFIX = Regex("[-_]?(tmp)?\\d+$")

private const val SEP = "│┃"
private val BOX = "│┃|┌┐└┘╭╮╰╯├┤═║"
private val BAR = Regex("[█░▓▒■□▤▦▩▏▎▍▌▋▊▉━]")
private val PERCENT = Regex("""(\d{1,3}(?:\.\d+)?)\s*%""")
private val RESET_INLINE = Regex("""resets?:?\s+(?:in\s+)?([^)·•│┃]+)""", RegexOption.IGNORE_CASE)

internal val WINDOW_FIVE_HOUR = Regex("(?i)five[ -]?hour|5[ -]?hour|5h|^Muse (?:native )?window$")
internal val WINDOW_WEEK = Regex("(?i)week")
internal val WINDOW_MONTH = Regex("(?i)month")
internal val WINDOW_DAY = Regex("(?i)day|24[ -]?hour|daily")
internal val WINDOW_HOUR = Regex("(?i)hour")
private val DAY_COUNT = Regex("\\b(\\d+)[ -]?days?\\b", RegexOption.IGNORE_CASE)

/**
 * A window's length in seconds from its label, or null when the label does not say one (2.3.5 pace).
 *
 * A count of days reads the count, so "3 day limit" is three days and not one. A month is the flat
 * 30-day figure, which only the poll schedule uses; a chart or a pace word with a reset reads the
 * calendar month through [windowLengthMs].
 */
internal fun durationOf(label: String): Long? {
    val days = DAY_COUNT.find(label)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 1 }
    return when {
        WINDOW_FIVE_HOUR.containsMatchIn(label) -> 18_000L
        WINDOW_WEEK.containsMatchIn(label) -> 604_800L
        WINDOW_MONTH.containsMatchIn(label) -> 2_592_000L
        days != null -> days * 86_400L
        WINDOW_DAY.containsMatchIn(label) -> 86_400L
        WINDOW_HOUR.containsMatchIn(label) -> 3_600L
        else -> null
    }
}

/**
 * The duration a parsed reading carries: a fixed length, or null for a calendar month, whose length only
 * [windowStart] knows. A provider's explicit duration still wins in [usageWindowStart] and [paceStatus].
 */
internal fun parsedDurationSeconds(label: String): Long? = durationOf(label)?.takeIf { !WINDOW_MONTH.containsMatchIn(label) }

private fun clean(line: String) = line.trim().trim { it in BOX || it.isWhitespace() }

/**
 * True for a status bar such as Hermes's footer, which packs many fields between separators. Hermes
 * has drawn them with "│" and, since mid-November 2026, with " · " ("☤ gpt-6.1-sol · 422K/500K ·
 * [████████░░] 84% · ◷ 7.6s · ..."), so either counts.
 */
private fun isStatusBar(line: String) = line.count { it in SEP } >= 4 || line.split(" · ").size >= 5

/** A token count over a token limit ("422K/500K", "~124K/500K"): a context-window gauge, not a usage limit. */
private val TOKEN_GAUGE = Regex("""~?\d[\d.,]*\s*[KkMm]\s*(?:used\s*)?/\s*\d[\d.,]*\s*[KkMm]\b""")

/**
 * Reads usage limits out of an agent's screen. It looks for lines with a percentage and either a
 * bar or the words used, left or remaining, takes the label from the same line or the line above,
 * and a reset time from the same line or the next two. "Left" and "remaining" are turned into
 * percent used. Agents that group limits under an all-capitals heading keep that heading.
 *
 * Some agents draw their usage box over the conversation (Grok), so a screen line can hold the
 * conversation on the left and the box on the right. Each percentage is read only within the
 * column it sits in, between the box borders around it, and the label and reset lines above and
 * below are cut to the same column.
 */
fun parseQuota(text: String, bareMeansLeft: Boolean = false): List<QuotaItem> {
    val raw = text.lines()
    val found = linkedMapOf<String, QuotaItem>()
    var section: String? = null
    for ((i, line) in raw.withIndex()) {
        val whole = clean(line)
        if (line.none { it in SEP } && whole.length in 4..40 && whole.any { it.isLetter() } &&
            whole == whole.uppercase() && whole.all { it.isLetterOrDigit() || it == ' ' || it in "&/-." }
        ) {
            section = whole
            continue
        }
        if (isStatusBar(line)) continue
        // Each column of the line is read once, from its first percentage.
        val seenColumns = mutableSetOf<Int>()
        for (first in PERCENT.findAll(line)) {
        // The column around the percentage: from the border on its left to the border on its right.
        val left = line.substring(0, first.range.first).indexOfLast { it in SEP }
        if (!seenColumns.add(left)) continue
        val right = line.indexOfAny(SEP.toCharArray(), first.range.last + 1).let { if (it < 0) Int.MAX_VALUE else it }
        fun column(s: String): String {
            if (left + 1 >= s.length) return ""
            return clean(s.substring(left + 1, minOf(right, s.length)))
        }

        val seg = column(line)
        val m = PERCENT.find(seg) ?: continue
        if (m.range.first > 0 && seg[m.range.first - 1] == '~') continue
        val hasBar = BAR.containsMatchIn(seg)
        val after = seg.substring(m.range.last + 1).trim().lowercase()
        val word = after.substringBefore(' ').trim('(', ')', ',', '.')
        if (!hasBar && word !in setOf("used", "left", "remaining")) continue

        val before = seg.substring(0, m.range.first).let { b ->
            val cut = b.indexOfFirst { BAR.matches(it.toString()) || it == '[' }
            (if (cut >= 0) b.substring(0, cut) else b).trim().trimEnd(':').trim()
        }
        // A narrow screen wraps the label over lines above the bar ("Current week (all models) ·
        // Resets Nov 19, 7:59am" then "(UTC)"): join up to four lines back, skipping bar lines,
        // stopping at a blank line or another percentage.
        var wrapped: String? = null
        val label = before.ifBlank {
            val parts = mutableListOf<String>()
            var k = i - 1
            while (k >= maxOf(0, i - 4)) {
                val c = column(raw[k])
                if (PERCENT.containsMatchIn(c)) break
                if (c.isBlank()) { if (parts.isNotEmpty()) break; k--; continue }
                if (!BAR.containsMatchIn(c) || c.any { it.isLetter() }) parts.add(0, c)
                k--
            }
            // Nearest line first; join the one above it only when the nearest is a wrapped tail
            // ("(UTC)", a lower-case continuation).
            val near = parts.lastOrNull().orEmpty().trim()
            val fragment = near.startsWith("(") || near.firstOrNull()?.isLowerCase() == true
            val joined = (if (fragment && parts.size > 1) parts[parts.size - 2] + " " + near else near).replace(Regex("\\s+"), " ").trim()
            wrapped = joined
            joined.substringBefore(" · Resets").substringBefore(" Resets ").substringBefore(" · resets").trim().trimEnd(':', '·', ' ')
                .takeIf { it.isNotBlank() && it.length <= 60 && !it.endsWith(".") }
        } ?: continue
        // Context-window gauges are not usage limits.
        if (label.length > 60 || isContextGaugeLabel(label)) continue

        val pct = m.groupValues[1].toDoubleOrNull() ?: continue
        val remaining = when (word) {
            "left", "remaining" -> true
            "used" -> false
            else -> label.contains("remaining", true) || label.contains(" left", true) || bareMeansLeft
        }
        val used = (if (remaining) 100.0 - pct else pct).coerceIn(0.0, 100.0)

        val reset = RESET_INLINE.find(seg)?.groupValues?.get(1)?.trim()
            ?: wrapped?.let { RESET_INLINE.find(it)?.groupValues?.get(1)?.trim() }
            ?: (i + 1..minOf(raw.lastIndex, i + 2)).map { column(raw[it]) }
                .firstOrNull { it.startsWith("resets", true) || it.contains("· resets", true) }
                ?.let { RESET_INLINE.find(it)?.groupValues?.get(1)?.trim() }

        val sec = section
        val full = if (sec != null && !label.contains(sec, true)) "${titleCase(sec)} · $label" else label
        found[full] = QuotaItem(full, used, reset?.substringBefore(" (")?.trimEnd('.', ' ', ',')?.ifBlank { null }, durationSeconds = parsedDurationSeconds(full))
        }
    }
    return found.values.toList()
}

/**
 * A short name for a card: "Current week (all models)" becomes "Week (all)", "Claude and GPT
 * Models · Five Hour Limit Remaining" becomes "Claude/GPT 5h", "Weekly limit (SuperGrok)" becomes
 * "Week (SuperGrok)".
 */
fun shortLabel(label: String): String {
    val parts = label.split(" · ")
    val group = if (parts.size > 1) parts[0] else null
    var l = parts.last()
    l = l.replace(Regex("(?i)five[ -]hour|5[ -]hour"), "5h")
        .replace(Regex("(?i)\\bweekly\\b|\\bweek\\b"), "Week")
        .replace(Regex("(?i)\\b(current|limit|remaining|left)\\b"), "")
        .replace(Regex("(?i)\\(all models\\)"), "(all)")
    if (group != null) l = l.replace(Regex("(?i)" + Regex.escape(group)), "")
    l = l.replace(Regex("\\s+"), " ").trim()
    val g = group?.replace(Regex("(?i)\\s*models?\\b"), "")?.replace(Regex("(?i)\\s+and\\s+"), "/")?.trim()
    val out = listOfNotNull(g?.ifBlank { null }, l.ifBlank { null }).joinToString(" ")
    return out.ifBlank { label }
}

private val SMALL = setOf("and", "or", "of", "the", "for", "in", "to")

/** "CLAUDE AND GPT MODELS" to "Claude and GPT Models": short words stay as acronyms. */
private fun titleCase(s: String) = s.lowercase().split(' ').joinToString(" ") { w ->
    when {
        w in SMALL -> w
        w.length <= 3 -> w.uppercase()
        else -> w.replaceFirstChar { it.uppercase() }
    }
}

/** "4 min ago", "2 h ago". */
fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val s = ((now - at) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60}m ago"
        s < 86400 -> "${s / 3600}h ago"
        else -> "${s / 86400}d ago"
    }
}

/**
 * The active model, read from the footer each agent draws at the bottom of its screen. Claude Code
 * has no model in its footer, so its model comes from /status during the usage check instead.
 */
/** "claude-opus-5-5" as "Opus 5.5"; anything else as it is. */
fun prettyClaudeModel(id: String): String {
    val m = Regex("""^claude-(opus|sonnet|haiku|fable)-(\d+)(?:-(\d{1,2}))?(?:-\d{8})?(\[1m])?$""").find(id.trim()) ?: return id.trim()
    val (family, major, minor, big) = m.destructured
    return family.replaceFirstChar { it.uppercase() } + " " + major + (if (minor.isNotEmpty()) ".$minor" else "") + if (big.isNotEmpty()) " (1M)" else ""
}

fun footerModel(agent: String?, screen: String): String? {
    // 2.2.15: Vibe's model is on the rule above its input box, which a long draft pushes up past the last 12 rows.
    val agy = footerAgent(agent) in setOf("agy", "antigravity")
    val lines = screen.lines().map { it.trimEnd() }.filter { it.isNotBlank() }.takeLast(if (ruleAgent(agent) == "vibe") 48 else 12)
        .let { rows -> if (agy) rows.map { tidyHeaderModel(agent, it) } else rows }
    fun lastMatch(r: Regex) = lines.asReversed().firstNotNullOfOrNull { r.find(it)?.groupValues?.get(1)?.trim() }
    val found = when (if (isPiFooterAgent(agent)) "pi" else footerAgent(agent)) {
        // Explicit Claude model status or the completed switch acknowledgement, never the picker's highlight.
        "claude" -> lastMatch(Regex("""^\s*(?:(?:⏵{1,2}|⏸)[^·]*·\s*)?Model:\s*((?:Opus|Sonnet|Haiku|Fable)\s+\d+(?:\.\d+)?(?:\s+\(1M(?: context)?\))?)\s*(?:·.*)?$""", RegexOption.IGNORE_CASE))
            ?: lastMatch(Regex("""^\s*⎿[\s\p{Zs}]+Set model to\s+((?:Opus|Sonnet|Haiku|Fable)\s+\d+(?:\.\d+)?(?:\s+\(1M(?: context)?\))?)(?:\s+for this session only)?(?:\s+with (?:low|medium|high|xhigh|max) effort)?\s*[.!]?\s*$""", RegexOption.IGNORE_CASE))
        // "GPT-6.1-Sol default · ~/agents/codex"
        "codex" -> lastMatch(Regex("""^\s*(\S[^·]*?)\s+·\s+~"""))
            ?.replace(Regex("""\s+(default|minimal|low|medium|high|xhigh)$"""), " · $1")
        // "? for shortcuts            Gemini 4 Argon · medium"
        // The text on its left changes, and is blank while a dialog covers the screen.
        "agy", "antigravity" -> lastMatch(Regex("""^(?:.*\S\s{3,}|\s*)((?:Orchestrator\s+·\s+)?[^\s│][^│·]*·\s*(?:minimal|low|medium|high|xhigh|max))\s*$"""))
            // A footer with the model alone: "? for shortcuts            Gemini 4 Argon"
            ?: lastMatch(Regex("""for shortcuts\s{3,}(\S.*?)\s*$"""))
        // "╰────── Grok 4.7 (high) ─╯"
        // 2.2.32: "╰── Weekly limit left: 5% · Grok 4.7 (high) · auto-review ─╯" names more than the model.
        "grok" -> lastMatch(Regex("""─\s+([^─│]+?)\s+─+╯"""))
            ?.let { tidyHeaderModel("grok", it.replace(Regex("""^[^·]*\d%\s+·\s+"""), "")) }
        // "☤ gpt-6.1-sol │ ~124K/500K │ ..." (older) or "☤ gpt-6.1-sol · ctx -- · [░░░] -- · ..." (2026-11-12)
        "hermes" -> lastMatch(Regex("""☤\s+([^│·\s][^│·]*?)\s+[│·]"""))
        // "... / commands · tab next tab        GPT-5.6 Terra"
        // 2.2.32: a narrower pane cuts the hints short: "· Manual Approval · / comman… Claude Sonnet 5.5".
        "copilot" -> lines.lastOrNull { it.contains("/ commands") }
            ?.let { Regex("""\s{3,}(\S[^·…]*?)\s*$""").find(it)?.groupValues?.get(1) }
            ?: lastMatch(Regex("""·\s+(?:Interactive|Plan|Autopilot|Shell)\s+·.*…\s+(\S[^·…]*?)\s*$"""))
        // OpenCode appends the provider and configuration after the selected model.
        "opencode" -> lastMatch(Regex("""^\s*[┃│]\s+[^·│]+?\s+·\s+([^│]+?)\s*$"""))
            ?.substringBefore(" (default)")?.let { tidyHeaderModel(agent, it) }
        // " π > ⬢ llmproxy/flagship > 📁 ~/agents/omp ▶───41%───"
        // 2.2.15 (the user: the drawer said only "omp"): Oh My Pi 19.4 draws a context gauge before the model, not
        // "⬢": " π > ◑ llmproxy/flagship__free > 📁 ~/panes/omp ▶───49%───", and while it works the spinner
        // and time take the "π" ("⠸ 2m > ◑ llmproxy/flagship__free > 📁 …"). The model is the segment before
        // the folder, whatever glyph comes first.
        "omp" -> lastMatch(Regex("""⬢\s+(\S+)"""))
            ?: lastMatch(Regex("""(?:^|\s)>\s+(?:\S\s+)?([A-Za-z0-9][\w.:@+/-]*)\s+>\s+📁"""))
        // "0.0%/128k (auto)          (compat-llmproxy) llmproxy/flagship__free"; 2.2.15 (pi 1.7):
        // "0.0%/128k (auto)          llmproxy/flagship__free • medium" (the model, then its thinking level).
        "pi" -> lines.asReversed().firstNotNullOfOrNull { PI_FOOTER_MODEL.find(stripAnsi(it).trimEnd()) }
            ?.let { m -> m.groupValues[1] + (m.groupValues[2].takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") }
            ?: lastMatch(Regex("""\)\s+(\S+/\S+)\s*$""")) ?: lastMatch(Regex("""%/\S+.*\s{3,}(\S+)\s*$"""))
        // Kiro shows the selected model (or Auto) next to the agent name and context usage.
        "kiro", "kiro-cli" -> lastMatch(Regex("""^\s*[^·│]+?\s+·\s+(\S[^·│]*?)\s+·\s+[◔◕◑◐○●]"""))
            ?.let { if (it.equals("auto", ignoreCase = true)) "Auto" else it }
        // "──── Mistral Medium 3.5[high] · auto approve ─": the model and its thinking level.
        "vibe" -> lastMatch(Regex("""─\s+([^─·]+?)\s+·\s+[^─]+─\s*$"""))
            ?.replace(Regex("""\[(\w+)]$"""), " · $1")
        // Muse Code 1.4.20: "  muse-wonder-1.0 · high · ~/agents/muse · Launch overrides" (1.4.5).
        "muse" -> lastMatch(Regex("""^\s*(\S+\s+·\s+(?:none|minimal|low|medium|high|xhigh|max|ultra))\s+·\s+[~/]"""))
            ?: lastMatch(Regex("""^\s*(muse-[\w.-]+)\s+·"""))
        // Freehand 0.1.5: "  llmproxy/flagship__free · high   ? for shortcuts".
        // 2.2.22: "  longcat__LongCat-2.5 · high   ? for shortcuts".
        "freehand" -> lastMatch(Regex("""^\s*(\S+\s+·\s+(?:none|low|medium|high|xhigh|max))\s+\?\s+for shortcuts"""))
        // Junie 26.12.1: "~ junie   ⚑ Brave auto ctrl + b   ⌘ Junie Lite JetBrains AI   3% context used".
        // The chip is the text after the ⌘ glyph, without the context gauge.
        "junie" -> lastMatch(Regex("""⌘\s+(.+?)(?:\s+\d+% context used)?\s*$"""))
        else -> null
    }
    return found?.let(::concreteModel)?.takeIf { it.length in 2..128 }
}

/** A versioned upstream ID may follow the proxy prefix in any agent's footer. */
private fun concreteModel(found: String): String {
    val model = found.substringBefore(' ')
    val upstream = model.substringAfterLast("__", "")
    if (upstream.none(Char::isDigit)) return found
    return upstream + found.removePrefix(model)
}

/** pi's footer row: the context use, then the model (after an optional "(provider)") and its thinking level. */
private val PI_FOOTER_MODEL = Regex("""%/\S+\s+(?:\(auto\)\s+)?(?:\([^)]*\)\s+)?([\w.:@+-]+(?:/|__)[\w.:@+/-]+)(?:\s+[•·]\s+(none|off|minimal|low|medium|high|xhigh|max))?\s*$""")

// Temporary tab labels are display hints only. They never grant Pi's input controls.
private val PI_TEMP_LABEL = Regex("""pi-tmp[0-9]+""", RegexOption.IGNORE_CASE)
internal fun isPiFooterAgent(agent: String?) =
    agent != null && (canonicalAgent(agent) == "pi" || PI_TEMP_LABEL.matches(agent))

private val LIMIT_WORDS = Regex("""(?i)week|session|day|hour|month|limit|model|opus|sonnet|fable|haiku|token|request|credit|premium|quota|usage|context|plan|all models""")

/**
 * A safe outline of a usage screen for the diagnostic log: its size, and for each percentage the
 * app saw, whether a bar, a "used/left" word and a label were near it. A label is shown only when
 * it reads like a limit name; any other text is given as its length, so nothing from a
 * conversation reaches the log.
 */
fun screenShape(text: String): String {
    val lines = text.lines()
    val nonBlank = lines.count { it.isNotBlank() }
    val widest = lines.maxOfOrNull { it.trimEnd().length } ?: 0
    val bars = lines.count { BAR.containsMatchIn(it) }
    val more = lines.takeLast(30).any { it.trim().endsWith("↓") || it.trim() == "↓" }
    fun safe(t: String): String {
        val c = t.trim()
        return if (c.length <= 60 && LIMIT_WORDS.containsMatchIn(c) && c.none { it == '/' || it == '@' || it == '=' }) "\"$c\"" else "(${c.length} chars of other text)"
    }
    val hits = lines.withIndex().filter { PERCENT.containsMatchIn(it.value) }.take(10).map { (i, l) ->
        val m = PERCENT.find(l)!!
        val after = l.substring(m.range.last + 1).trim().take(12).takeWhile { it.isLetter() || it == ' ' }.trim()
        val bar = BAR.containsMatchIn(l) || (i > 0 && BAR.containsMatchIn(lines[i - 1])) || (i + 1 < lines.size && BAR.containsMatchIn(lines[i + 1]))
        val word = Regex("(?i)used|left|remaining").containsMatchIn(l)
        val before = l.substring(0, m.range.first).replace(BAR, "").trim()
        val above = (i - 1 downTo maxOf(0, i - 3)).map { lines[it] }.firstOrNull { it.isNotBlank() && !PERCENT.containsMatchIn(it) && !(BAR.containsMatchIn(it) && it.none { c -> c.isLetter() }) }
        val label = when {
            before.any { it.isLetter() } -> "label on its line " + safe(before)
            above != null -> "label above " + safe(above)
            else -> "no label"
        }
        "${m.value}${if (after.isNotEmpty()) " $after" else ""} (bar ${if (bar) "yes" else "no"}, used/left ${if (word) "yes" else "no"}, $label)"
    }
    return "$nonBlank lines, widest $widest cols, $bars bar line(s), more below: ${if (more) "yes" else "no"}; " +
        (if (hits.isEmpty()) "no percentages" else "percentages: " + hits.joinToString("; "))
}

/** Preserve date-only reports. A dated reset with a clock keeps both parts beyond today. */
internal fun holdReset(raw: String, now: java.time.ZonedDateTime, clock24: Boolean, dayFirst: Boolean = false): String? {
    val local = resetTime(raw, now)?.withZoneSameInstant(now.zone) ?: return null
    val dateOnly = !Regex("""(?i)\d:\d|\d\s*[ap]\.?m|\d\s*(?:h|m)|^in\s""").containsMatchIn(raw)
    val date = local.format(java.time.format.DateTimeFormatter.ofPattern(if (dayFirst) "EEE dd/MM" else "EEE MM/dd", java.util.Locale.US))
    if (dateOnly) return date
    val pattern = if (clock24) "HH:mm" else if (local.minute == 0) "h a" else "h:mm a"
    val time = local.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.US))
    return if (local.toLocalDate() == now.toLocalDate()) time else "$date $time"
}

/**
 * A reset time as the agents print it ("Nov 19, 7:59am (UTC)", "November 17, 12:44",
 * "3pm (America/New_York)", "in 4h 12m", an ISO time) in one short form: "Thu 11/19", or just
 * the time when it is less than a day away ("3:00p"); no leading zeros ("Sat 12/5"). A time zone in parentheses is
 * honoured and shown in the phone's own zone. Anything unreadable is returned as it was.
 */
fun shortReset(raw: String, now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()): String {
    val local = resetTime(raw, now)?.withZoneSameInstant(now.zone) ?: return raw
    val day = local.format(java.time.format.DateTimeFormatter.ofPattern("EEE M/d", java.util.Locale.US))
    if (java.time.Duration.between(now, local).toHours() >= 24 || local.isBefore(now)) return day
    return local.format(java.time.format.DateTimeFormatter.ofPattern("h:mm", java.util.Locale.US)) + if (local.hour < 12) "a" else "p"
}

/** The time [raw] names, as read at [now]; null when it can't be read. */
internal fun resetTime(raw: String, now: java.time.ZonedDateTime): java.time.ZonedDateTime? {
    var s = raw.trim().removePrefix("Resets").removePrefix("resets").trim().removePrefix(":").removePrefix("at").trim()
    var zone: java.time.ZoneId = now.zone
    Regex("""\(([^)]+)\)""").find(s)?.let { m ->
        runCatching { java.time.ZoneId.of(m.groupValues[1].trim()) }.getOrNull()?.let { zone = it }
        s = s.removeRange(m.range).trim()
    }
    // "in 4h 12m", "in 2 days", "3d 4h"
    Regex("""^(?:in\s+)?((?:\d{1,6}\s*(?:d|days?|h|hrs?|hours?|m|mins?|minutes?)\s*)+)$""", RegexOption.IGNORE_CASE).find(s)?.let { m ->
        var secs = 0L
        Regex("""(\d+)\s*([a-z]+)""", RegexOption.IGNORE_CASE).findAll(m.groupValues[1]).forEach { p ->
            val n = p.groupValues[1].toLong()
            secs += when (p.groupValues[2].lowercase().first()) { 'd' -> n * 86400; 'h' -> n * 3600; else -> n * 60 }
        }
        return now.plusSeconds(secs)
    }
    runCatching { return java.time.ZonedDateTime.parse(s) }
    runCatching { return java.time.OffsetDateTime.parse(s).toZonedDateTime() }
    runCatching { return java.time.LocalDate.parse(s).atStartOfDay(zone) }
    // A time of day: "7:59am", "3pm", "12:44", "15:00".
    fun time(t: String): java.time.LocalTime? {
        val m = Regex("""^(\d{1,2})(?::(\d{2}))?\s*([ap]\.?m\.?)?$""", RegexOption.IGNORE_CASE).find(t.trim()) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val ap = m.groupValues[3].lowercase().replace(".", "")
        if (ap == "pm" && h < 12) h += 12
        if (ap == "am" && h == 12) h = 0
        if (h > 23 || min > 59 || (ap.isEmpty() && m.groupValues[2].isEmpty())) return null
        return java.time.LocalTime.of(h, min)
    }
    val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    // "Nov 19, 7:59am", "November 17, 12:44", "Nov 19 at 8am", "Nov 19 2026", "Thu, Nov 19"
    Regex("""^(?:[A-Za-z]{3,9},?\s+)?([A-Za-z]{3,9})\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?(?:,?\s*(?:at\s+)?(.+))?$""").find(s)?.let { m ->
        val mi = months.indexOf(m.groupValues[1].lowercase().take(3))
        if (mi >= 0) {
            val today = now.withZoneSameInstant(zone).toLocalDate()
            var date = runCatching { java.time.LocalDate.of(m.groupValues[3].ifEmpty { today.year.toString() }.toInt(), mi + 1, m.groupValues[2].toInt()) }.getOrNull()
            if (date != null) {
                if (m.groupValues[3].isEmpty() && date.isBefore(today.minusDays(30))) date = date.plusYears(1)
                val t = m.groupValues[4].takeIf { it.isNotBlank() }?.let(::time) ?: java.time.LocalTime.MIDNIGHT
                return java.time.ZonedDateTime.of(date, t, zone)
            }
        }
    }
    time(s)?.let { t ->
        var at = java.time.ZonedDateTime.of(now.withZoneSameInstant(zone).toLocalDate(), t, zone)
        if (at.isBefore(now)) at = at.plusDays(1)
        return at
    }
    return null
}

/**
 * A pane at or over its usage hold shows this badge: "Held until <short reset>" when its tightest
 * limit carries a readable reset time, "Held" when it does not, and null when there is no reading or
 * the pane is below the hold. The hold is the coordinator's rule too, so a pane marked "(held)" in
 * the coordinator's pane list shows the badge here.
 */
fun quotaHeldLabel(reading: QuotaReading?, now: java.time.ZonedDateTime, hold: PaneQuotaHold? = null, model: String? = null, compact: Boolean = false, clock24: Boolean = false, dayFirst: Boolean = false): String? {
    fun display(raw: String): String? = if (compact) holdReset(raw, now, clock24, dayFirst) else shortReset(raw, now)
    if (hold != null && hold.active(now.toInstant())) {
        val age = ago(hold.observed.toEpochMilli(), now.toInstant().toEpochMilli()).takeIf { hold.old(now.toInstant()) }
        return (hold.until?.let { display(it.toString()) }?.let { "Held until $it" } ?: "Held") + age?.let { " · $it" }.orEmpty()
    }
    // The same window the list percent shows, so the badge and the number agree (a session or a
    // context gauge never holds a pane), and its reset text belongs to that window.
    // Holds compare the real figure: an estimate between two readings never holds or releases a pane.
    // Drop windows whose ISO reset time has already passed so a reset 5-hour window neither masks a
    // still-active weekly hold nor keeps a pane held after its reset.
    val real = reading?.real()?.takeIf { it.own } ?: return null
    val activeItems = real.items.filterNot { item ->
        item.isContextGauge() || item.isSessionSpend() ||
            item.resets?.let { runCatching { java.time.Instant.parse(it) }.getOrNull() }
                ?.let { !it.isAfter(now.toInstant()) } == true
    }
    val groups = real.groupPercents.keys
    val tightest = when {
        groups.isNotEmpty() -> {
            val chosenGroup = quotaGroupOfModel(model)
            if (chosenGroup != null) {
                activeItems.filter { it.group == chosenGroup || it.group == null }.maxByOrNull { it.usedPercent }
            } else {
                val roomiest = groups.minByOrNull { g ->
                    activeItems.filter { it.group == g || it.group == null }.maxOfOrNull { it.usedPercent } ?: 0.0
                } ?: return null
                activeItems.filter { it.group == roomiest || it.group == null }.maxByOrNull { it.usedPercent }
            }
        }
        else -> activeItems.maxByOrNull { it.usedPercent }
    } ?: return null
    if (tightest.usedPercent < CrossServerNotice.DEFAULT_QUOTA_THRESHOLD.toDouble()) return null
    val reset = tightest.resets?.takeIf { it.isNotBlank() }?.let { display(it) }?.takeIf { it.isNotBlank() }
    return (reset?.let { "Held until $it" } ?: "Held") + if (reading.offline) " · " + ago(reading.at, now.toInstant().toEpochMilli()) else ""
}

/** What changed between two readings of one limit, for alerts: a line it crossed, a reset, or nothing. */
sealed interface UsageChange {
    data class Crossed(val line: Int) : UsageChange
    data object Reset : UsageChange
}

fun usageChange(was: Double, now: Double): UsageChange? {
    listOf(95, 80).firstOrNull { was < it && now >= it }?.let { return UsageChange.Crossed(it) }
    if (was >= 50 && now <= was - 40) return UsageChange.Reset
    return null
}
