package com.billmongan.herdrdroid.providerusage

import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.shq
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** The server file this lane reads; the server writes it, never the phone. */
internal const val PROVIDER_USAGE_PATH = "~/.local/share/herdrdroid/provider-usage.json"

/** A bigger file than this is refused rather than pulled over the link. */
internal const val PROVIDER_USAGE_MAX_BYTES = 256 * 1024

/**
 * Reads the file over the connection. It opens the path without following a link (O_NOFOLLOW), refuses anything that
 * is not a regular file of your own user, and exits non-zero when it is missing, refused or over
 * [PROVIDER_USAGE_MAX_BYTES]; a pipe can never hang the read.
 */
internal val PROVIDER_USAGE_READ_COMMAND = "python3 -B -c " + shq(
    "import os,sys,stat\n" +
        "p=os.path.expanduser(\"$PROVIDER_USAGE_PATH\")\n" +
        "try: fd=os.open(p,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)\n" +
        "except OSError: sys.exit(3)\n" +
        "try:\n" +
        " st=os.fstat(fd)\n" +
        " if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid(): sys.exit(4)\n" +
        " if st.st_size>$PROVIDER_USAGE_MAX_BYTES: sys.exit(5)\n" +
        " b=os.read(fd,$PROVIDER_USAGE_MAX_BYTES+1)\n" +
        "finally: os.close(fd)\n" +
        "sys.stdout.buffer.write(b)\n",
)

/** Where a provider's figures sit on the Usage screen. */
internal enum class ProviderGroup(val title: String) {
    SUBSCRIPTIONS("Subscriptions"),
    BILLING("Billing and credits"),
    TRAFFIC("Traffic through the proxy (estimate)"),
}

/** One server's parsed file, with the server it came from. */
internal data class SourcedUsage(val serverId: String, val serverLabel: String, val usage: ProviderUsage)

/** One line of a provider card: a metric, its value or why there is none, and when it was read. */
internal data class ProviderLine(
    val label: String,
    val scope: String,
    val valueText: String?,
    val unavailableReason: String?,
    val estimated: Boolean,
    val age: String?,
    val reset: String?,
    val metric: String,
)

/** One provider's card inside a group. */
internal data class ProviderCard(
    val providerId: String,
    val name: String,
    val lines: List<ProviderLine>,
    val overlapNote: Boolean,
    val serverLabel: String,
    val hasFigure: Boolean,
)

/** A titled group of cards, plus the cards that have no figure yet. */
internal data class ProviderSection(
    val group: ProviderGroup,
    val cards: List<ProviderCard>,
    val unavailable: List<ProviderCard> = emptyList(),
    val needsUpdate: Int = 0,
)

/** Plain names for the catalog ids; an id missing here is shown cleaned under its own id. */
internal val PROVIDER_NAMES: Map<String, String> = mapOf(
    "claude" to "Claude",
    "codex" to "Codex",
    "copilot" to "GitHub Copilot",
    "gemini" to "Gemini",
    "github" to "GitHub",
    "grok" to "Grok",
    "junie" to "Junie",
    "kiro" to "Kiro",
    "longcat" to "LongCat",
    "muse" to "Muse",
    "openmathmodel" to "OpenMathModel",
    "vibe" to "Vibe",
    "aihubmix" to "AIHubMix",
    "anthropic" to "Anthropic",
    "bai" to "BAI",
    "deepseek" to "DeepSeek",
    "fireworks" to "Fireworks",
    "minimax" to "MiniMax",
    "moonshot" to "Moonshot",
    "ollama_cloud" to "Ollama Cloud",
    "openai" to "OpenAI",
    "openrouter" to "OpenRouter",
    "venice" to "Venice",
    "vercel" to "Vercel",
    "xkiro" to "xKiro",
    "xiaomi_mimo" to "Xiaomi MiMo",
    "zai" to "Z.ai",
    "zhipu" to "Zhipu",
    "huggingface" to "Hugging Face",
    "together" to "Together AI",
    "requesty" to "Requesty",
    "google" to "Google",
    "xai" to "xAI",
    "cloudflare_workers" to "Cloudflare Workers AI",
    "opencode_console" to "OpenCode",
    "sambanova" to "SambaNova",
    "teamorouter" to "TeamoRouter",
    "tokenrouter" to "TokenRouter",
    "other_route" to "Other route",
)

/** Every catalog id in the schema; one list, so an id cannot be valid here and nameless there. */
internal val PROVIDER_IDS: Set<String> = PROVIDER_NAMES.keys

/** An id the app does not know: cleaned from its own spelling, never dropped and never guessed. */
internal fun providerName(id: String): String =
    PROVIDER_NAMES[id] ?: id.filter { it.isLetterOrDigit() || it == '_' }.replace('_', ' ')
        .trim()
        .replaceFirstChar { it.uppercaseChar() }
        .ifEmpty { id }

/**
 * Merges every server's file into the cards the Usage screen shows, newest snapshot of a provider once.
 *
 * [shownProviders] are the providers the agent cards above already draw a bar for; those keep their existing bar and
 * contribute only the metrics the agent card does not have.
 */
internal fun providerSections(
    sources: List<SourcedUsage>,
    nowMs: Long,
    shownProviders: Set<String> = emptySet(),
): List<ProviderSection> {
    // One snapshot per provider: the newest envelope wins, so the same file on two servers is shown once.
    val rowsByProvider = mutableMapOf<String, MutableList<Pair<SourcedUsage, ProviderRow>>>()
    for (source in sources) {
        for (row in source.usage.rows) {
            rowsByProvider.getOrPut(row.providerId) { mutableListOf() }.add(source to row)
        }
    }
    val chosen = mutableMapOf<String, SourcedUsage>()
    for ((id, found) in rowsByProvider) {
        chosen[id] = found.sortedWith(
            compareByDescending<Pair<SourcedUsage, ProviderRow>> { it.first.usage.observedAtSec }
                .thenByDescending { it.second.observedAtSec ?: 0L },
        ).first().first
    }

    val out = mutableMapOf<ProviderGroup, MutableList<ProviderCard>>()
    val outNoFigure = mutableMapOf<ProviderGroup, MutableList<ProviderCard>>()
    val newer = mutableMapOf<ProviderGroup, Int>()
    for ((id, found) in rowsByProvider) {
        val source = chosen[id] ?: continue
        val mine = found.filter { it.first == source }.map { it.second }
        // Which overlap groups may hold the same money or quota, over this snapshot only.
        val flagged = flaggedGroups(mine)
        for ((group, rows) in mine.groupBy { groupOf(it.kind) }) {
            val kept = if (id in shownProviders) rows.filter { it.metric != "used_percent" } else rows
            if (kept.isEmpty()) continue
            val overlap = kept.any { it.overlapGroup in flagged }
            val lines = buildLines(kept, nowMs)
            val card = ProviderCard(
                providerId = id,
                name = providerName(id),
                lines = lines,
                overlapNote = overlap,
                serverLabel = source.serverLabel,
                hasFigure = lines.any { it.valueText != null },
            )
            // A card with no figure at all goes under one "Not available" line, not among the figures.
            (if (card.hasFigure) out else outNoFigure).getOrPut(group) { mutableListOf() }.add(card)
            val newerHere = source.usage.needsUpdate[groupKind(group)] ?: 0
            newer[group] = (newer[group] ?: 0) + newerHere
        }
    }
    return ProviderGroup.values().mapNotNull { group ->
        val cards = out[group].orEmpty()
        val unavailable = outNoFigure[group].orEmpty()
        if (cards.isEmpty() && unavailable.isEmpty()) return@mapNotNull null
        ProviderSection(group, cards.sortedBy { it.name }, unavailable.sortedBy { it.name }, newer[group] ?: 0)
    }
}

private fun groupKind(group: ProviderGroup): String = when (group) {
    ProviderGroup.SUBSCRIPTIONS -> "subscription"
    ProviderGroup.BILLING -> "billing"
    ProviderGroup.TRAFFIC -> "proxy_estimate"
}

private fun groupOf(kind: String): ProviderGroup = when (kind) {
    "subscription" -> ProviderGroup.SUBSCRIPTIONS
    "billing" -> ProviderGroup.BILLING
    else -> ProviderGroup.TRAFFIC
}

/**
 * Which overlap groups may hold the same money or quota: two rows with the same metric and unit, or direct spend
 * beside a proxy estimate. A percent and a limit are two views of one window, not one amount.
 */
private fun flaggedGroups(rows: List<ProviderRow>): Set<String> {
    val out = mutableSetOf<String>()
    for ((group, rs) in rows.groupBy { it.overlapGroup }) {
        val pairs = rs.map { it.metric to it.unit }
        val repeated = pairs.size != pairs.toSet().size
        val spendAndEstimate = rs.any { it.kind == "billing" && it.metric == "spent" } &&
            rs.any { it.kind == "proxy_estimate" }
        if (repeated || spendAndEstimate) out += group
    }
    return out
}

/** The card's lines: one per metric, priced and unpriced merged, in a fixed useful order. */
private fun buildLines(rows: List<ProviderRow>, nowMs: Long): List<ProviderLine> {
    val priced = rows.filter { it.metric == "priced_rows" || it.metric == "unpriced_rows" }
    val rest = rows.filter { it.metric != "priced_rows" && it.metric != "unpriced_rows" }
    val lines = rest.map { line(it, nowMs) }.toMutableList()
    if (priced.isNotEmpty()) {
        val p = priced.firstOrNull { it.metric == "priced_rows" }?.value?.toLong() ?: 0L
        val u = priced.firstOrNull { it.metric == "unpriced_rows" }?.value?.toLong() ?: 0L
        lines += ProviderLine(
            label = "Cost known",
            scope = scopeText(priced.first().scope),
            valueText = "for ${grouped(p.toDouble())} of ${grouped((p + u).toDouble())} requests",
            unavailableReason = null,
            estimated = true,
            age = null,
            reset = null,
            metric = "estimated_cost",
        )
    }
    return lines.sortedBy { order(it.metric) }
}

/** Traffic reads requests, then tokens, then cost; the rest keep a sensible metric order. */
private fun order(metric: String): Int = when (metric) {
    "requests" -> 0
    "total_tokens", "input_total", "input_uncached", "cache_read", "cache_write", "output" -> 1
    "estimated_cost" -> 2
    "used_percent", "used" -> 3
    "remaining" -> 4
    "limit" -> 5
    "spent" -> 6
    "unlimited" -> 7
    else -> 8
}

private fun line(row: ProviderRow, nowMs: Long): ProviderLine {
    val age = row.observedAtSec?.takeIf { nowMs - it * 1000 > STALE_MS }?.let { ago(it * 1000, nowMs) }
    val reset = row.resetAtSec?.let {
        val ms = it * 1000
        if (ms >= nowMs) "resets ${inOrAgo(ms, nowMs)}" else "reset was ${inOrAgo(ms, nowMs)}"
    }
    return ProviderLine(
        label = label(row),
        scope = scopeText(row.scope),
        valueText = row.value?.let { formatValue(it, row.unit) },
        unavailableReason = reason(row),
        estimated = row.metric == "estimated_cost" || row.coverageNote in setOf("priced_only", "partial"),
        age = age,
        reset = reset,
        metric = row.metric,
    )
}

private const val STALE_MS = 2 * 3_600_000L

private fun label(row: ProviderRow): String {
    val base = METRIC_LABELS[row.metric] ?: row.metric
    return if (row.pool == "default") base else "$base (${poolText(row.pool)})"
}

private val METRIC_LABELS = mapOf(
    "used_percent" to "Used",
    "used" to "Used",
    "remaining" to "Remaining",
    "limit" to "Limit",
    "purchased" to "Purchased",
    "spent" to "Spent",
    "requests" to "Requests",
    "total_tokens" to "Tokens",
    "input_total" to "Input tokens",
    "input_uncached" to "Uncached input",
    "cache_read" to "Cache read",
    "cache_write" to "Cache write",
    "output" to "Output tokens",
    "estimated_cost" to "Estimated cost",
    "priced_rows" to "Priced rows",
    "unpriced_rows" to "Unpriced rows",
    "unlimited" to "Unlimited",
)

private val SCOPE_LABELS = mapOf(
    "key" to "API key",
    "account" to "Account",
    "pool" to "Shared pool",
    "organization" to "Organization",
    "project" to "Project",
)

private val POOL_LABELS = mapOf(
    "five_hour" to "5-hour",
    "weekly" to "weekly",
    "monthly" to "monthly",
    "gemini_shared" to "Gemini shared",
    "claude_gpt_shared" to "Claude/GPT shared",
    "argon" to "Argon",
    "actions" to "Actions",
    "codespaces" to "Codespaces",
    "serverless" to "serverless",
    "manual_resets" to "manual resets",
    "coding_tokens" to "coding tokens",
    "coding_mcp" to "coding MCP",
    "token_pass" to "Token Pass",
    "extra_usage" to "extra usage",
)

/** `route_1` names one other route; a plain `route` is the same thing unnamed. */
internal fun scopeText(scope: String): String = when {
    scope.startsWith("route_") && scope.length > 6 -> "Other route ${scope.removePrefix("route_")}"
    scope == "route" -> "Other route"
    else -> SCOPE_LABELS[scope] ?: scope
}

private fun poolText(pool: String): String = POOL_LABELS[pool] ?: pool

/** A null figure is never zero: it says why instead. */
private fun reason(row: ProviderRow): String? {
    if (row.value != null) return null
    return when {
        row.errorClass == "no_verified_endpoint" -> "this provider has no way to read it"
        row.errorClass == "auth_failed" || row.errorClass == "scope_required" -> "the key may not read usage"
        row.coverageNote == "pending" -> "not set up yet"
        row.coverageNote == "not_established" -> "not established"
        row.coverageNote == "stale" -> "stale"
        row.coverageNote == "freshness_unknown" -> "age unknown"
        else -> "unavailable"
    }
}

/** What a folded card summarizes: percent used first, then remaining, then spend, then tokens. */
internal fun summaryLine(card: ProviderCard): ProviderLine? = card.lines.filter { it.valueText != null }
    .minByOrNull { summaryRank(it.metric) }

private fun summaryRank(metric: String): Int = when (metric) {
    "used_percent", "used" -> 0
    "remaining" -> 1
    "spent" -> 2
    "total_tokens", "input_total", "input_uncached", "cache_read", "cache_write", "output", "requests" -> 3
    else -> 4
}

internal fun formatValue(value: Double, unit: String): String = when (unit) {
    "percent" -> "${trim(value)}%"
    "USD" -> money(value, "$")
    "CNY" -> money(value, "¥")
    "EUR" -> money(value, "€")
    "boolean" -> if (value >= 1.0) "yes" else "no"
    "tokens" -> humanCount(value)
    "unspecified" -> trim(value)
    "count" -> grouped(value)
    "credits" -> "${grouped(value)} credits"
    "requests" -> "${grouped(value)} requests"
    "minutes" -> "${trim(value)} minutes"
    "hours" -> "${trim(value)} hours"
    else -> trim(value)
}

/** Money with its sign and thousands separators, never more than two decimals. */
private fun money(value: Double, sign: String): String {
    val negative = value < 0
    return (if (negative) "-" else "") + sign + groupedOrTrim(abs(value))
}

/** Tokens read as millions; thousands get separators. */
private fun humanCount(value: Double): String {
    val magnitude = abs(value)
    return when {
        magnitude >= 1_000_000_000.0 -> String.format(Locale.US, "%.1f billion", value / 1_000_000_000.0)
        magnitude >= 1_000_000.0 -> String.format(Locale.US, "%.1f million", value / 1_000_000.0)
        else -> grouped(value)
    }
}

/** An integer with thousands separators. */
internal fun grouped(value: Double): String =
    String.format(Locale.US, "%,d", Math.round(value)).toString()

/** Up to two decimals, no trailing zeroes; thousands separators above 1,000. */
private fun groupedOrTrim(value: Double): String =
    if (value >= 1000.0) String.format(Locale.US, "%,.2f", value)
    else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

/** 10.0 prints as 10; 10.5 stays 10.5. */
internal fun trim(value: Double): String =
    if (value == floor(value) && !value.isInfinite() && abs(value) < 1e15) {
        value.toLong().toString()
    } else {
        value.toString()
    }

/** A future time reads "in 3d"; a past one "3d ago". */
private fun inOrAgo(ms: Long, nowMs: Long): String {
    val diff = ms - nowMs
    val s = abs(diff) / 1000
    val span = when {
        s < 3_600 -> "${(s + 59) / 60}m"
        s < 86_400 -> "${(s + 3_599) / 3_600}h"
        else -> "${(s + 86_399) / 86_400}d"
    }
    return if (diff >= 0) "in $span" else "$span ago"
}
