package com.billmongan.herdrdroid.providerusage

import com.billmongan.herdrdroid.herdr.UsageWindow
import com.billmongan.herdrdroid.pollWindows
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: merging servers into cards, and the display rules for null, zero, stale, overlap and the folded summary. */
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

    private fun cards(json: String, vararg shown: String) =
        providerSections(listOf(source("s1", "Desk", json)), nowMs, shown.toSet())
            .flatMap { it.cards + it.unavailable }

    @Test fun pollingUsesPoolOrDatedWindowAndOnlyPercentsCanTriggerTheLimit() {
        val json = file(nowSec,
            row("claude", kind = "subscription", pool = "weekly", metric = "used_percent", value = 90, unit = "percent"),
            row("openai", value = 95, windowStart = nowSec, resetAt = nowSec + 86_400),
        )
        assertEquals(listOf(UsageWindow(604_800, 90.0), UsageWindow(86_400, null, nowMs + 86_400_000)),
            parseProviderUsage(json, allowSynthetic = false).pollWindows())
    }

    @Test
    fun sampleHasThreeGroupsAndTheNewProviders() {
        val sections = providerSections(listOf(source("s1", "Desk", sample)), nowMs)
        assertEquals(
            listOf("Subscriptions", "Billing and credits", "Traffic through the proxy (estimate)"),
            sections.map { it.group.title },
        )
        val all = sections.flatMap { it.cards + it.unavailable }
        val ids = all.map { it.providerId }
        val rows = JSONObject(sample).getJSONArray("rows")
        val expected = (0 until rows.length()).map { rows.getJSONObject(it).getString("provider_id") }
        assertEquals(expected.toSet(), ids.toSet())
        assertTrue(ids.containsAll(
            listOf("cloudflare_workers", "opencode_console", "sambanova", "teamorouter", "tokenrouter", "other_route"),
        ))
        assertEquals("Cloudflare Workers AI", all.first { it.providerId == "cloudflare_workers" }.name)
        assertEquals("Other route", all.first { it.providerId == "other_route" }.name)
        // Two named routes stand in one card, one line each.
        assertEquals(2, all.first { it.providerId == "other_route" }.lines.size)
    }

    @Test
    fun twoServersShowTheNewestSnapshotOnce() {
        val old = source("old", "Old", file(nowSec - 3_600, row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent")))
        val fresh = source("new", "New", file(nowSec, row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 42.0, unit = "percent")))
        val found = providerSections(listOf(old, fresh), nowMs).flatMap { it.cards }.filter { it.providerId == "claude" }
        assertEquals(1, found.size)
        assertEquals("42%", found.single().lines.single().valueText)
        assertEquals("New", found.single().serverLabel)
    }

    @Test
    fun unknownIdIsShownCleanedNotDropped() {
        val json = file(nowSec, row("brand_new_provider", value = 1.20))
        val card = cards(json).first { it.providerId == "brand_new_provider" }
        assertEquals("Brand new provider", card.name)
    }

    @Test
    fun overlapOnlyWhenSameFigureTwiceOrSpendBesideAnEstimate() {
        val sameTwice = cards(
            file(
                nowSec,
                row("openrouter", scope = "account", metric = "spent", value = 2.34),
                row("openrouter", scope = "key", metric = "spent", value = 1.20),
            ),
        ).first { it.providerId == "openrouter" }
        assertTrue(sameTwice.overlapNote)

        val spendAndEstimate = cards(
            file(
                nowSec,
                row("openrouter", metric = "spent", value = 2.34, group = "openrouter:billing"),
                row("openrouter", kind = "proxy_estimate", scope = "route", metric = "estimated_cost", value = 0.23, group = "openrouter:billing"),
            ),
        ).first { it.providerId == "openrouter" && it.lines.any { l -> l.metric == "estimated_cost" } }
        assertTrue(spendAndEstimate.overlapNote)

        val usedAndLimit = cards(
            file(
                nowSec,
                row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent"),
                row("claude", kind = "subscription", scope = "pool", metric = "limit", value = 100.0, unit = "percent"),
            ),
        ).first { it.providerId == "claude" }
        assertFalse(usedAndLimit.overlapNote)
    }

    @Test
    fun pricedAndUnpricedBecomeOneCostLine() {
        val card = cards(
            file(
                nowSec,
                row("openrouter", metric = "priced_rows", value = 40.0, unit = "count"),
                row("openrouter", metric = "unpriced_rows", value = 12.0, unit = "count"),
            ),
        ).first { it.providerId == "openrouter" }
        assertEquals(listOf("Cost known"), card.lines.map { it.label })
        assertEquals("for 40 of 52 requests", card.lines.single().valueText)
        assertFalse(card.lines.single().estimated)
    }

    @Test
    fun twoMissingCountsDoNotInventAZero() {
        val card = cards(file(nowSec, row("openrouter", value = 1.0),
            row("openrouter", metric = "priced_rows", value = null, unit = "count", coverage = "unavailable"),
            row("openrouter", metric = "unpriced_rows", value = null, unit = "count", coverage = "unavailable"),
        )).single()
        assertEquals(listOf("spent"), card.lines.map { it.metric })
    }

    @Test
    fun newerFiguresCountOncePerFileEvenWithoutCards() {
        val a = row("claude", metric = "future_a", value = 1)
        val b = row("codex", metric = "future_b", value = 2)
        val mixed = source("s1", "Desk", file(nowSec, a, b,
            row("claude", value = 1), row("codex", value = 2), row("zai", value = 3)))
        val only = source("s2", "Laptop", file(nowSec, a, b))
        assertEquals(3, providerSections(listOf(mixed), nowMs).single().cards.size)
        assertEquals(2, providerSections(listOf(mixed), nowMs).single().needsUpdate)
        assertEquals(2, providerSections(listOf(only), nowMs).single().needsUpdate)
        assertEquals(4, providerSections(listOf(mixed, only), nowMs).single().needsUpdate)
    }

    @Test
    fun moneyShowsCentsAndTinyAmounts() {
        assertEquals("$12.50", formatValue(12.5, "USD"))
        assertEquals("$0.40", formatValue(0.4, "USD"))
        assertEquals("$1,234.00", formatValue(1234.0, "USD"))
        assertEquals("$0.00", formatValue(0.0, "USD"))
        assertEquals("under $0.01", formatValue(0.001, "USD"))
    }

    @Test
    fun foldedSummaryPicksTheMostUsefulFigure() {
        val card = cards(
            file(
                nowSec,
                row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent"),
                row("claude", metric = "spent", value = 1.25),
            ),
        ).first { it.providerId == "claude" }
        val summary = summaryLine(card)!!
        assertEquals("used_percent", summary.metric)
        assertEquals("10%", summary.valueText)
    }

    @Test
    fun cardsWithNoFigureGoToOneNotAvailableGroup() {
        val sections = providerSections(
            listOf(
                source(
                    "s1", "Desk",
                    file(
                        nowSec,
                        row("xiaomi_mimo", metric = "remaining", value = null, coverage = "unavailable", error = "scope_required"),
                        row("zai", metric = "spent", value = 1.20),
                    ),
                ),
            ), nowMs,
        )
        val billing = sections.first { it.group == ProviderGroup.BILLING }
        assertEquals(listOf("zai"), billing.cards.map { it.providerId })
        assertEquals(listOf("xiaomi_mimo"), billing.unavailable.map { it.providerId })
        assertEquals("the key may not read usage", billing.unavailable.single().lines.single().unavailableReason)
    }

    @Test
    fun trafficReadsRequestsThenTokensThenCost() {
        val card = cards(sample).first { it.providerId == "openrouter" && it.lines.any { l -> l.metric == "requests" } }
        assertEquals(listOf("requests", "estimated_cost"), card.lines.map { it.metric })
    }

    @Test
    fun nullShowsTheReasonAndMeasuredZeroIsNotUnavailable() {
        val nulls = cards(sample).first { it.providerId == "xiaomi_mimo" }
        assertNull(nulls.lines.single().valueText)
        assertEquals("the key may not read usage", nulls.lines.single().unavailableReason)

        val zero = cards(file(nowSec, row("zai", metric = "requests", value = 0.0, unit = "requests")))
            .first { it.providerId == "zai" }
        assertEquals("0 requests", zero.lines.single().valueText)
        assertNull(zero.lines.single().unavailableReason)
    }

    @Test
    fun olderThanTwoHoursSaysHowOld() {
        val stale = cards(file(nowSec, row("zai", value = 1.0, observedAt = nowSec - 3 * 3_600)))
            .first { it.providerId == "zai" }
        assertNotNull(stale.lines.single().age)
        val fresh = cards(file(nowSec, row("zai", value = 1.0, observedAt = nowSec - 60)))
            .first { it.providerId == "zai" }
        assertNull(fresh.lines.single().age)
    }

    @Test
    fun aProviderTheAgentsAlreadyDrawKeepsOnlyItsOtherMetrics() {
        val card = cards(
            file(
                nowSec,
                row("claude", kind = "subscription", scope = "pool", metric = "used_percent", value = 10.0, unit = "percent"),
                row("claude", metric = "spent", value = 1.25),
            ),
            "claude",
        ).first { it.providerId == "claude" }
        assertEquals(listOf("Spent"), card.lines.map { it.label })
    }

    @Test
    fun refusedFileYieldsNoCards() {
        assertTrue(providerSections(listOf(source("s1", "Desk", "{not json")), nowMs).isEmpty())
        assertTrue(providerSections(emptyList(), nowMs).isEmpty())
        assertFalse(parseProviderUsage(sample, allowSynthetic = true).refused)
    }
}
