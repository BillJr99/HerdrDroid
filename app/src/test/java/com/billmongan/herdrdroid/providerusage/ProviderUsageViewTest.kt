package com.billmongan.herdrdroid.providerusage

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: merging servers into cards, and the display rules for null, zero, stale and overlap. */
class ProviderUsageViewTest {
    private val sample: String =
        checkNotNull(javaClass.getResource("/provider-usage/sample.json")).readText()
    private val nowMs = 2_000_000_000_000L
    private val nowSec = nowMs / 1000

    private fun file(observedAt: Long, vararg rows: JSONObject): String =
        JSONObject().put("schema_version", 1).put("synthetic", false).put("observed_at", observedAt)
            .put("rows", JSONArray(rows)).toString()

    private fun row(
        provider: String,
        kind: String = "billing",
        scope: String = "account",
        pool: String = "default",
        metric: String = "spent",
        value: Any?,
        unit: String = "USD",
        observedAt: Long? = nowSec,
        resetAt: Long? = null,
        coverage: String = "measured",
        error: String? = null,
        windowStart: Long? = null,
        group: String? = null,
    ): JSONObject = JSONObject()
        .put("provider_id", provider)
        .put("kind", kind)
        .put("scope", scope)
        .put("pool", pool)
        .put("metric", metric)
        .put("value", value ?: JSONObject.NULL)
        .put("unit", unit)
        .put("window_start", windowStart ?: JSONObject.NULL)
        .put("reset_at", resetAt ?: JSONObject.NULL)
        .put("observed_at", observedAt ?: JSONObject.NULL)
        .put("source", if (kind == "proxy_estimate") "proxy_log" else "native")
        .put("coverage_note", coverage)
        .put("error_class", error ?: JSONObject.NULL)
        .put(
            "overlap_group",
            group ?: "$provider:" + if (kind == "proxy_estimate") "traffic" else if (kind == "subscription") "quota" else "billing",
        )
        .put("additive", false)

    private fun source(id: String, label: String, json: String) =
        SourcedUsage(id, label, parseProviderUsage(json, allowSynthetic = true))

    @Test
    fun sampleMergesIntoThreeNamedGroups() {
        val sections = providerSections(listOf(source("s1", "Desk", sample)), nowMs)
        assertEquals(
            listOf("Subscriptions", "Billing and credits", "Traffic through the proxy (estimate)"),
            sections.map { it.group.title },
        )
        assertEquals(12, sections[0].cards.size)
        assertEquals(20, sections[1].cards.size)
        assertEquals(1, sections[2].cards.size)
        // The route id has no plain name in the app, so it is skipped rather than guessed.
        assertTrue(sections.all { s -> s.cards.all { it.providerId != "route_0000000000000001" } })
    }

    @Test
    fun twoServersShowTheNewestSnapshotOnce() {
        val old = source("old", "Old", file(nowSec - 3_600, row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent")))
        val fresh = source("new", "New", file(nowSec, row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 42.0, unit = "percent")))
        val sections = providerSections(listOf(old, fresh), nowMs)
        val cards = sections.flatMap { it.cards }.filter { it.providerId == "claude" }
        assertEquals(1, cards.size)
        assertEquals("42%", cards.single().lines.single().valueText)
        assertEquals("New", cards.single().serverLabel)
    }

    @Test
    fun overlapRowsStandTogetherAndAreNeverSummed() {
        val json = file(
            nowSec,
            row("openrouter", metric = "spent", value = 2.34, group = "openrouter:billing"),
            row("openrouter", scope = "key", metric = "spent", value = 1.20, group = "openrouter:billing"),
            row("openrouter", kind = "proxy_estimate", scope = "route", metric = "estimated_cost", value = 0.23, coverage = "priced_only", group = "openrouter:billing"),
        )
        val cards = providerSections(listOf(source("s1", "Desk", json)), nowMs).flatMap { it.cards }
            .filter { it.providerId == "openrouter" }
        // One card per group: the two money rows together, the estimate apart, none of them added up.
        assertEquals(2, cards.size)
        assertTrue(cards.all { it.overlapNote })
        val billing = cards.first { it.lines.any { l -> l.label == "Spent" } }
        assertEquals(listOf("2.34 USD", "1.20 USD"), billing.lines.map { it.valueText })
        val traffic = cards.first { it.lines.any { l -> l.label.startsWith("Estimated cost") } }
        assertEquals("0.23 USD", traffic.lines.single().valueText)
        assertTrue(traffic.lines.single().estimated)
    }

    @Test
    fun nullShowsTheReasonAndMeasuredZeroIsNotUnavailable() {
        val nulls = providerSections(
            listOf(source("s1", "Desk", sample)), nowMs,
        ).flatMap { it.cards }.first { it.providerId == "xiaomi_mimo" }
        assertNull(nulls.lines.single().valueText)
        assertEquals("needs a scope", nulls.lines.single().unavailableReason)

        val zero = providerSections(
            listOf(source("s1", "Desk", file(nowSec, row("zai", metric = "requests", value = 0.0, unit = "requests")))), nowMs,
        ).flatMap { it.cards }.first { it.providerId == "zai" }
        assertEquals("0 requests", zero.lines.single().valueText)
        assertNull(zero.lines.single().unavailableReason)
    }

    @Test
    fun olderThanTwoHoursSaysHowOld() {
        val stale = providerSections(
            listOf(source("s1", "Desk", file(nowSec, row("zai", value = 1.0, observedAt = nowSec - 3 * 3_600))),), nowMs,
        ).flatMap { it.cards }.first { it.providerId == "zai" }
        assertNotNull(stale.lines.single().age)
        val fresh = providerSections(
            listOf(source("s1", "Desk", file(nowSec, row("zai", value = 1.0, observedAt = nowSec - 60)))), nowMs,
        ).flatMap { it.cards }.first { it.providerId == "zai" }
        assertNull(fresh.lines.single().age)
    }

    @Test
    fun aProviderTheAgentsAlreadyDrawKeepsOnlyItsOtherMetrics() {
        val json = file(
            nowSec,
            row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent"),
            row("claude", metric = "spent", value = 1.25),
        )
        val sections = providerSections(listOf(source("s1", "Desk", json)), nowMs, shownProviders = setOf("claude"))
        val card = sections.flatMap { it.cards }.first { it.providerId == "claude" }
        assertEquals(listOf("Spent"), card.lines.map { it.label })
    }

    @Test
    fun refusedFileYieldsNoCards() {
        assertTrue(providerSections(listOf(source("s1", "Desk", "{not json")), nowMs).isEmpty())
        assertTrue(providerSections(emptyList(), nowMs).isEmpty())
        assertFalse(parseProviderUsage(sample, allowSynthetic = true).refused)
    }
}
