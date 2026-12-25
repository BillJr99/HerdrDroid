package com.billmongan.herdrdroid.providerusage

import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.3.5 (hd235-provider-usage): the server's provider-usage file, normalized to one row per figure.
 *
 * The file is written by the server (never the phone) and follows provider-usage-v1.schema.json: an envelope with
 * `schema_version`, `synthetic`, `observed_at` and a flat `rows` array. This module only reads it. It refuses a whole
 * file for a wrong version, a synthetic flag in production, or a file that is not one JSON object; it refuses one row
 * for a bad type, an unknown enum, a URL where a word belongs, or a duplicate that conflicts with its twin. A refused
 * row never hides a good one.
 */
internal data class ProviderRow(
    val providerId: String,
    val kind: String,
    val scope: String,
    val pool: String,
    val metric: String,
    val value: Double?,
    val unit: String,
    val windowStartSec: Long?,
    val resetAtSec: Long?,
    val observedAtSec: Long?,
    val source: String,
    val coverageNote: String,
    val errorClass: String?,
    val overlapGroup: String,
)

/** One parsed file: the rows that passed, the rows refused, and a whole-file refusal when there is one. */
internal data class ProviderUsage(
    val observedAtSec: Long,
    val rows: List<ProviderRow>,
    val refusedRows: List<String> = emptyList(),
    val fileRefusal: String? = null,
) {
    val refused: Boolean get() = fileRefusal != null
}

private val KINDS = setOf("subscription", "billing", "proxy_estimate")
private val SCOPES = setOf("key", "account", "pool", "organization", "project", "route")
private val POOLS = setOf(
    "default", "five_hour", "weekly", "monthly", "gemini_shared", "claude_gpt_shared", "argon", "actions",
    "codespaces", "serverless", "manual_resets", "coding_tokens", "coding_mcp", "token_pass", "extra_usage",
)
private val METRICS = setOf(
    "used_percent", "used", "remaining", "limit", "purchased", "spent", "requests", "total_tokens", "input_total",
    "input_uncached", "cache_read", "cache_write", "output", "estimated_cost", "priced_rows", "unpriced_rows",
    "unlimited",
)
private val UNITS = setOf(
    "percent", "USD", "CNY", "EUR", "unspecified", "credits", "requests", "tokens", "minutes", "hours", "count",
    "boolean",
)
private val SOURCES = setOf("native", "provider_api", "proxy_log", "manual", "none")
private val COVERAGE = setOf(
    "measured", "priced_only", "partial", "stale", "freshness_unknown", "manual", "pending", "not_established",
    "unavailable", "unlimited",
)
private val ERRORS = setOf(
    "scope_required", "no_verified_endpoint", "auth_failed", "rate_limited", "timeout", "unavailable",
    "invalid_data", "unpriced",
)
private val OVERLAP = Regex("""^[a-z0-9_]+:(quota|billing|traffic)$""")
private val ROUTE = Regex("""^route_[0-9a-f]{16}$""")
private const val LINK = "://"

/**
 * Parses and validates one provider-usage file. [allowSynthetic] is false in the app and true only in tests: a
 * synthetic file is a layout fixture, never a real observation.
 */
internal fun parseProviderUsage(json: String, allowSynthetic: Boolean): ProviderUsage {
    val root = runCatching { JSONObject(json) }.getOrElse { return ProviderUsage(0, refusedFile("not one JSON object")) }
    val version = (root.opt("schema_version") as? Number)?.toInt()
    if (version != 1) return ProviderUsage(0, refusedFile("schema_version is not 1"))
    val synthetic = root.opt("synthetic")
    if (synthetic !is Boolean) return ProviderUsage(0, refusedFile("synthetic is not a boolean"))
    if (synthetic && !allowSynthetic) return ProviderUsage(0, refusedFile("synthetic file in production"))
    val observed = (root.opt("observed_at") as? Number)?.toLong()
    if (observed == null || observed < 0) return ProviderUsage(0, refusedFile("observed_at is missing or negative"))
    val rows = root.opt("rows")
    if (rows !is JSONArray || rows.length() == 0) return ProviderUsage(0, refusedFile("rows is missing or empty"))

    val accepted = mutableListOf<ProviderRow>()
    val refused = mutableListOf<String>()
    val seen = mutableMapOf<String, ProviderRow>()
    for (i in 0 until rows.length()) {
        val o = rows.optJSONObject(i)
        if (o == null) {
            refused += "row $i is not an object"
            continue
        }
        val row = runCatching { validate(o) }.getOrNull()
        if (row == null) {
            refused += "row $i is malformed"
            continue
        }
        val identity = listOf(
            row.providerId, row.kind, row.scope, row.pool, row.metric, row.unit, row.source,
            row.windowStartSec?.toString().orEmpty(),
        ).joinToString("|")
        val twin = seen[identity]
        if (twin != null) {
            // A repeated row is one figure, kept once; the same identity with different numbers conflicts.
            if (twin != row) refused += "row $i conflicts with an identical row"
            continue
        }
        seen[identity] = row
        accepted += row
    }
    return ProviderUsage(observed, accepted, refused)
}

private fun refusedFile(why: String) = ProviderUsage(0, emptyList(), listOf(why), why)

/** Validates one row against the schema's enums and conditional rules; null when it does not belong. */
private fun validate(o: JSONObject): ProviderRow {
    for (key in REQUIRED_FIELDS) if (!o.has(key)) throw IllegalArgumentException("missing $key")
    val id = o.string("provider_id")
    if (!(id in PROVIDER_IDS || ROUTE.matches(id))) throw IllegalArgumentException("provider_id")
    val kind = o.string("kind")
    if (kind !in KINDS) throw IllegalArgumentException("kind")
    val scope = o.string("scope")
    if (scope !in SCOPES) throw IllegalArgumentException("scope")
    val pool = o.string("pool")
    if (pool !in POOLS) throw IllegalArgumentException("pool")
    val metric = o.string("metric")
    if (metric !in METRICS) throw IllegalArgumentException("metric")
    val unit = o.string("unit")
    if (unit !in UNITS) throw IllegalArgumentException("unit")
    val source = o.string("source")
    if (source !in SOURCES) throw IllegalArgumentException("source")
    val coverage = o.string("coverage_note")
    if (coverage !in COVERAGE) throw IllegalArgumentException("coverage_note")
    val error = if (o.isNull("error_class")) null else o.string("error_class")
    if (error != null && error !in ERRORS) throw IllegalArgumentException("error_class")
    val overlap = o.string("overlap_group")
    if (!OVERLAP.matches(overlap)) throw IllegalArgumentException("overlap_group")
    if (o.opt("additive") != false) throw IllegalArgumentException("additive")
    // The file carries numbers and words, never a link: a URL in any field means a server sent something else.
    for (key in o.keys()) {
        val v = o.opt(key)
        if (v is String && v.contains(LINK)) throw IllegalArgumentException("link")
    }
    var value: Double? = null
    if (!o.isNull("value")) {
        val raw = o.opt("value")
        if (raw !is Number) throw IllegalArgumentException("value")
        value = raw.toDouble()
    }
    // used_percent is a percent, so its unit is fixed and its range is 0 to 100.
    if (metric == "used_percent" && (unit != "percent" || value != null && (value < 0.0 || value > 100.0))) {
        throw IllegalArgumentException("used_percent")
    }
    // A pending or unestablished figure has no value; a valued row needs a real read time.
    if (coverage in setOf("pending", "not_established", "unavailable") && value != null) throw IllegalArgumentException("coverage")
    if (value != null) {
        if (coverage !in setOf("measured", "priced_only", "partial", "stale", "freshness_unknown", "manual", "unlimited")) {
            throw IllegalArgumentException("coverage")
        }
        if (!o.has("observed_at") || o.isNull("observed_at")) throw IllegalArgumentException("observed_at")
    }
    return ProviderRow(
        providerId = id,
        kind = kind,
        scope = scope,
        pool = pool,
        metric = metric,
        value = value,
        unit = unit,
        windowStartSec = o.time("window_start"),
        resetAtSec = o.time("reset_at"),
        observedAtSec = o.time("observed_at"),
        source = source,
        coverageNote = coverage,
        errorClass = error,
        overlapGroup = overlap,
    )
}

private fun JSONObject.string(key: String): String =
    if (isNull(key)) throw IllegalArgumentException(key) else optString(key).takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException(key)

/** A Unix-seconds field: an integer or fractional number, or null when it is absent or null. */
private fun JSONObject.time(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key)
    if (raw !is Number) throw IllegalArgumentException(key)
    val d = raw.toDouble()
    if (d < 0.0) throw IllegalArgumentException(key)
    return d.toLong()
}

private val REQUIRED_FIELDS = listOf(
    "provider_id", "kind", "scope", "pool", "metric", "value", "unit", "window_start", "reset_at",
    "observed_at", "source", "coverage_note", "error_class", "overlap_group", "additive",
)

private val PROVIDER_IDS = setOf(
    "claude", "codex", "copilot", "gemini", "github", "grok", "junie", "kiro", "longcat", "muse", "openmathmodel",
    "vibe", "aihubmix", "anthropic", "bai", "deepseek", "fireworks", "minimax", "moonshot", "ollama_cloud", "openai",
    "openrouter", "venice", "vercel", "xkiro", "xiaomi_mimo", "zai", "zhipu", "huggingface", "together", "requesty",
    "google", "xai",
)
