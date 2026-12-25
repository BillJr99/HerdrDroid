package com.billmongan.herdrdroid.providerusage

import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.3.5 (hd235-provider-usage): the server's provider-usage file, normalized to one row per figure.
 *
 * The file is written by the server (never the phone) and follows provider-usage-v1.schema.json: an envelope with
 * `schema_version`, `synthetic`, `observed_at` and a flat `rows` array. This module only reads it. It refuses a whole
 * file for a wrong version, a synthetic flag in production, or a file that is not one JSON object. One row is refused
 * for a bad type, an unknown enum or a duplicate that conflicts with its twin; a row whose metric, pool or unit this app
 * does not know is counted as needing a newer app instead, so the rest still shows.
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
    /** Rows dropped because their metric, pool or unit is newer than this app, by kind. */
    val needsUpdate: Map<String, Int> = emptyMap(),
    val fileRefusal: String? = null,
) {
    val refused: Boolean get() = fileRefusal != null
}

/** A row this app cannot read yet: its metric, pool or unit is not in the schema copy compiled in. */
private class NeedsUpdate : Exception()

internal val KIND_IDS = setOf("subscription", "billing", "proxy_estimate")
internal val SCOPE_IDS = setOf("key", "account", "pool", "organization", "project", "route")
internal val POOL_IDS = setOf(
    "default", "five_hour", "weekly", "monthly", "gemini_shared", "claude_gpt_shared", "argon", "actions",
    "codespaces", "serverless", "manual_resets", "coding_tokens", "coding_mcp", "token_pass", "extra_usage",
)
internal val METRIC_IDS = setOf(
    "used_percent", "used", "remaining", "limit", "purchased", "spent", "requests", "total_tokens", "input_total",
    "input_uncached", "cache_read", "cache_write", "output", "estimated_cost", "priced_rows", "unpriced_rows",
    "unlimited",
)
internal val UNIT_IDS = setOf(
    "percent", "USD", "CNY", "EUR", "unspecified", "credits", "requests", "tokens", "minutes", "hours", "count",
    "boolean",
)
internal val SOURCE_IDS = setOf("native", "provider_api", "proxy_log", "manual", "none")
internal val COVERAGE_IDS = setOf(
    "measured", "priced_only", "partial", "stale", "freshness_unknown", "manual", "pending", "not_established",
    "unavailable", "unlimited",
)
internal val ERROR_IDS = setOf(
    "scope_required", "no_verified_endpoint", "auth_failed", "rate_limited", "timeout", "unavailable",
    "invalid_data", "unpriced",
)
private val OVERLAP = Regex("""^[a-z0-9_]+:(quota|billing|traffic)$""")
private val ID = Regex("""^[a-z0-9_]+$""")
/** The schema's conditional branch: an `other_route` row names one route and is always proxy traffic. */
private val OTHER_ROUTE_SCOPE = Regex("""^route_[1-9][0-9]{0,2}$""")

/**
 * Parses and validates one provider-usage file. [allowSynthetic] is false in the app and true only in tests: a
 * synthetic file is a layout fixture, never a real observation.
 */
internal fun parseProviderUsage(json: String, allowSynthetic: Boolean): ProviderUsage {
    val root = runCatching { JSONObject(json) }.getOrElse { return refusedFile("not one JSON object") }
    val version = (root.opt("schema_version") as? Number)?.toInt()
    if (version != 1) return refusedFile("schema_version is not 1")
    val synthetic = root.opt("synthetic")
    if (synthetic !is Boolean) return refusedFile("synthetic is not a boolean")
    if (synthetic && !allowSynthetic) return refusedFile("synthetic file in production")
    val observed = (root.opt("observed_at") as? Number)?.toLong()
    if (observed == null || observed < 0) return refusedFile("observed_at is missing or negative")
    val rows = root.opt("rows")
    if (!(rows is JSONArray) || rows.length() == 0) return refusedFile("rows is missing or empty")

    val accepted = mutableListOf<ProviderRow>()
    val refused = mutableListOf<String>()
    val newer = mutableMapOf<String, Int>()
    // Identity -> where it was accepted, so a conflicting twin drops both.
    val seen = mutableMapOf<String, Int>()
    for (i in 0 until rows.length()) {
        val o = rows.optJSONObject(i)
        if (o == null) {
            refused += "row $i is not an object"
            continue
        }
        val row = try {
            validate(o)
        } catch (_: NeedsUpdate) {
            val kind = runCatching { o.getString("kind") }.getOrDefault("billing")
            newer[kind] = (newer[kind] ?: 0) + 1
            continue
        } catch (_: Exception) {
            refused += "row $i is malformed"
            continue
        }
        val identity = listOf(
            row.providerId, row.kind, row.scope, row.pool, row.metric, row.unit, row.source,
            row.windowStartSec?.toString().orEmpty(),
        ).joinToString("|")
        val first = seen[identity]
        if (first != null) {
            // A repeated row is one figure; the same identity with different numbers is a conflict and drops both.
            if (accepted[first] != row) {
                refused += "row $i conflicts with row $first"
                accepted.removeAt(first)
            }
            continue
        }
        seen[identity] = accepted.size
        accepted += row
    }
    return ProviderUsage(observed, accepted, refused, newer)
}

private fun refusedFile(why: String) = ProviderUsage(0, emptyList(), listOf(why), fileRefusal = why)

/** Validates one row against the schema's enums and conditional rules. */
private fun validate(o: JSONObject): ProviderRow {
    for (key in REQUIRED_FIELDS) if (!o.has(key)) throw IllegalArgumentException("missing $key")
    val id = o.string("provider_id")
    if (!ID.matches(id)) throw IllegalArgumentException("provider_id")
    val kind = o.string("kind")
    if (kind !in KIND_IDS) throw IllegalArgumentException("kind")
    val scope = o.string("scope")
    // The schema's conditional branch: `other_route` is proxy traffic about one named route.
    if (id == "other_route") {
        if (kind != "proxy_estimate") throw IllegalArgumentException("other_route kind")
        if (!OTHER_ROUTE_SCOPE.matches(scope)) throw IllegalArgumentException("other_route scope")
    } else if (scope !in SCOPE_IDS) {
        throw IllegalArgumentException("scope")
    }
    val pool = o.string("pool")
    if (pool !in POOL_IDS) throw NeedsUpdate()
    val metric = o.string("metric")
    if (metric !in METRIC_IDS) throw NeedsUpdate()
    val unit = o.string("unit")
    if (unit !in UNIT_IDS) throw NeedsUpdate()
    val source = o.string("source")
    if (source !in SOURCE_IDS) throw IllegalArgumentException("source")
    val coverage = o.string("coverage_note")
    if (coverage !in COVERAGE_IDS) throw IllegalArgumentException("coverage_note")
    val error = if (o.isNull("error_class")) null else o.string("error_class")
    if (error != null && error !in ERROR_IDS) throw IllegalArgumentException("error_class")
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

private const val LINK = "://"

private val REQUIRED_FIELDS = listOf(
    "provider_id", "kind", "scope", "pool", "metric", "value", "unit", "window_start", "reset_at",
    "observed_at", "source", "coverage_note", "error_class", "overlap_group", "additive",
)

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
