package com.billmongan.herdrdroid.providerusage

import com.billmongan.herdrdroid.herdr.ago
import com.billmongan.herdrdroid.herdr.shq
import java.util.Locale

/** The server file this lane reads; the server writes it, never the phone. */
internal const val PROVIDER_USAGE_PATH = "~/.local/share/herdrdroid/provider-usage.json"

/** A bigger file than this is refused rather than pulled over the link. */
internal const val PROVIDER_USAGE_MAX_BYTES = 256 * 1024

/** Reads the file over the connection; exits non-zero when it is missing, a link, or too big. */
internal val PROVIDER_USAGE_READ_COMMAND = "python3 -B -c " + shq(
    "import os,sys\n" +
        "p=os.path.expanduser(\"$PROVIDER_USAGE_PATH\")\n" +
        "if not os.path.exists(p): sys.exit(3)\n" +
        "if os.path.islink(p): sys.exit(4)\n" +
        "b=open(p,'rb').read($PROVIDER_USAGE_MAX_BYTES+1)\n" +
        "if len(b)>$PROVIDER_USAGE_MAX_BYTES: sys.exit(5)\n" +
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
)

/** One provider's card inside a group. */
internal data class ProviderCard(
    val providerId: String,
    val name: String,
    val lines: List<ProviderLine>,
    val overlapNote: Boolean,
    val serverLabel: String,
)

/** A titled group of cards. */
internal data class ProviderSection(val group: ProviderGroup, val cards: List<ProviderCard>)

/** Plain names for the catalog ids; an id missing here is skipped rather than guessed. */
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
)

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
            if (row.providerId !in PROVIDER_NAMES) continue
            rowsByProvider.getOrPut(row.providerId) { mutableListOf() }.add(source to row)
        }
    }
    val chosen = mutableMapOf<String, SourcedUsage>()
    for ((id, found) in rowsByProvider) {
        val best = found.sortedWith(
            compareByDescending<Pair<SourcedUsage, ProviderRow>> { it.first.usage.observedAtSec }
                .thenByDescending { it.second.observedAtSec ?: 0L },
        ).first()
        chosen[id] = best.first
    }
    // Which overlap groups appear more than once across everything shown.
    val groupCounts = rowsByProvider.values.flatten().groupingBy { it.second.overlapGroup }.eachCount()

    val out = mutableMapOf<ProviderGroup, MutableList<ProviderCard>>()
    for ((id, found) in rowsByProvider) {
        val source = chosen[id] ?: continue
        val mine = found.filter { it.first == source }.map { it.second }
        val groups = mine.groupBy { groupOf(it.kind) }
        for ((group, rows) in groups) {
            // A provider the agents already draw keeps that bar; only the other metrics are added here.
            val kept = if (id in shownProviders) rows.filter { it.metric != "used_percent" } else rows
            if (kept.isEmpty()) continue
            val lines = kept.map { line(it, nowMs) }
            val overlap = kept.any { groupCounts[it.overlapGroup] ?: 0 > 1 }
            out.getOrPut(group) { mutableListOf() }.add(
                ProviderCard(id, PROVIDER_NAMES.getValue(id), lines, overlap, source.serverLabel),
            )
        }
    }
    return ProviderGroup.values().mapNotNull { group ->
        out[group]?.takeIf { it.isNotEmpty() }?.let { ProviderSection(group, it.sortedBy { it.name }) }
    }
}

private fun groupOf(kind: String): ProviderGroup = when (kind) {
    "subscription" -> ProviderGroup.SUBSCRIPTIONS
    "billing" -> ProviderGroup.BILLING
    else -> ProviderGroup.TRAFFIC
}

private fun line(row: ProviderRow, nowMs: Long): ProviderLine {
    val age = row.observedAtSec?.takeIf { nowMs - it * 1000 > STALE_MS }?.let { ago(it * 1000, nowMs) }
    return ProviderLine(
        label = label(row),
        scope = scopeText(row.scope) + if (row.pool == "default") "" else " · ${poolText(row.pool)}",
        valueText = row.value?.let { formatValue(it, row.unit) },
        unavailableReason = reason(row),
        estimated = row.metric == "estimated_cost" || row.coverageNote in setOf("priced_only", "partial"),
        age = age,
        reset = row.resetAtSec?.let { inOrAgo(it * 1000, nowMs) },
    )
}

private const val STALE_MS = 2 * 3_600_000L

/** A future time reads "in 3d"; a past one "3d ago". */
private fun inOrAgo(ms: Long, nowMs: Long): String {
    val diff = ms - nowMs
    val s = Math.abs(diff) / 1000
    val span = when {
        s < 3_600 -> "${(s + 59) / 60}m"
        s < 86_400 -> "${(s + 3_599) / 3_600}h"
        else -> "${(s + 86_399) / 86_400}d"
    }
    return if (diff >= 0) "in $span" else "$span ago"
}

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
    "route" to "Private route",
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

internal fun scopeText(scope: String): String = SCOPE_LABELS[scope] ?: scope
private fun poolText(pool: String): String = POOL_LABELS[pool] ?: pool

/** A null figure is never zero: it says why instead. */
private fun reason(row: ProviderRow): String? {
    if (row.value != null) return null
    return when {
        row.errorClass == "auth_failed" -> "needs a permission"
        row.errorClass == "scope_required" -> "needs a scope"
        row.errorClass == "no_verified_endpoint" -> "no verified endpoint"
        row.coverageNote == "pending" -> "not set up yet"
        row.coverageNote == "not_established" -> "not established"
        row.coverageNote == "stale" -> "stale"
        row.coverageNote == "freshness_unknown" -> "age unknown"
        else -> "unavailable"
    }
}

internal fun formatValue(value: Double, unit: String): String {
    val number = trim(value)
    return when (unit) {
        "percent" -> "$number%"
        "USD", "CNY", "EUR" -> String.format(Locale.US, "%.2f %s", value, unit)
        "boolean" -> if (value >= 1.0) "yes" else "no"
        "unspecified", "count" -> number
        else -> "$number ${unitText(unit)}"
    }
}

private fun unitText(unit: String): String = when (unit) {
    "credits" -> "credits"
    "requests" -> "requests"
    "tokens" -> "tokens"
    "minutes" -> "minutes"
    "hours" -> "hours"
    "count" -> ""
    else -> ""
}.trim()

/** 10.0 prints as 10; 10.5 stays 10.5. */
internal fun trim(value: Double): String =
    if (value == Math.floor(value) && !value.isInfinite() && Math.abs(value) < 1e15) {
        value.toLong().toString()
    } else {
        value.toString()
    }
