package com.billmongan.herdrdroid.providerusage

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: the provider-usage file, validated row by row against the schema copy compiled in. */
class ProviderUsageParseTest {
    private val sample: String =
        checkNotNull(javaClass.getResource("/provider-usage/sample.json")).readText()
    private val schema: JSONObject =
        checkNotNull(javaClass.getResource("/provider-usage/schema.json")).let { JSONObject(it.readText()) }

    @Test
    fun everyFixtureRowIsAccepted() {
        val parsed = parseProviderUsage(sample, allowSynthetic = true)
        assertTrue(parsed.refusedRows.toString(), parsed.refusedRows.isEmpty())
        assertEquals(46, parsed.rows.size)
        assertTrue(parsed.needsUpdate.toString(), parsed.needsUpdate.isEmpty())
    }

    @Test
    fun enumsEqualTheShippedSchema() {
        val items = schema.getJSONObject("properties").getJSONObject("rows").getJSONObject("items")
        val props = items.getJSONObject("properties")
        fun enums(key: String): Set<String> {
            val a = props.getJSONObject(key).getJSONArray("enum")
            return (0 until a.length()).filterNot { a.isNull(it) }.map { a.getString(it) }.toSet()
        }
        assertEquals(enums("kind"), KIND_IDS)
        assertEquals(enums("pool"), POOL_IDS)
        assertEquals(enums("metric"), METRIC_IDS)
        assertEquals(enums("unit"), UNIT_IDS)
        assertEquals(enums("source"), SOURCE_IDS)
        assertEquals(enums("coverage_note"), COVERAGE_IDS)
        assertEquals(
            items.getJSONArray("allOf").getJSONObject(0).getJSONObject("else")
                .getJSONObject("properties").getJSONObject("scope").getJSONArray("enum")
                .let { a -> (0 until a.length()).map { a.getString(it) }.toSet() },
            SCOPE_IDS,
        )
        assertEquals(enums("error_class"), ERROR_IDS)
        // Every catalog id in the schema has a plain name, and the id list is exactly those names.
        val catalog = props.getJSONObject("provider_id").getJSONArray("anyOf").getJSONObject(0)
            .getJSONArray("enum").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
        assertEquals(catalog, PROVIDER_IDS)
        assertTrue(catalog.all { it in PROVIDER_NAMES })
    }

    @Test
    fun syntheticFileIsRefusedInProduction() {
        val parsed = parseProviderUsage(sample, allowSynthetic = false)
        assertTrue(parsed.refused)
        assertTrue(parsed.rows.isEmpty())
        assertNotNull(parsed.fileRefusal)
    }

    @Test
    fun notOneJsonObjectIsRefused() {
        assertTrue(parseProviderUsage("[1,2]", allowSynthetic = true).refused)
        assertTrue(parseProviderUsage("{not json", allowSynthetic = true).refused)
        assertTrue(parseProviderUsage("", allowSynthetic = true).refused)
    }

    @Test
    fun emptyRowsAreRefused() {
        val json = JSONObject(sample).apply { put("rows", JSONArray()) }.toString()
        assertTrue(parseProviderUsage(json, allowSynthetic = true).refused)
    }

    @Test
    fun oneBadTypeRowDoesNotHideTheGoodOnes() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("value", "ten")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertEquals(45, parsed.rows.size)
        assertTrue(parsed.rows.none { it.providerId == "claude" })
        assertTrue(parsed.refusedRows.any { it.contains("row 0") })
    }

    @Test
    fun linkInAFieldIsRefused() {
        val withLink = JSONObject(sample)
        withLink.getJSONArray("rows").getJSONObject(1).put("coverage_note", "measured https://example.test")
        val parsed = parseProviderUsage(withLink.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 1") })
        assertEquals(45, parsed.rows.size)
    }

    @Test
    fun missingRequiredFieldIsRefused() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(2).remove("additive")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 2") })
    }

    @Test
    fun conflictingTwinsDropBothAndAnIdenticalCopyKeepsOne() {
        val root = JSONObject(sample)
        val rows = root.getJSONArray("rows")
        val first = JSONObject(rows.getJSONObject(0).toString())
        rows.put(first)
        rows.put(JSONObject(first.toString()).apply { put("value", 99.0) })
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertEquals(45, parsed.rows.size)
        assertTrue(parsed.rows.none { it.providerId == "claude" })
        assertTrue(parsed.refusedRows.any { it.contains("conflicts") })
    }

    @Test
    fun conflictingRowsDoNotShiftLaterDuplicatesOrReturnOnAThirdCopy() {
        val root = JSONObject(sample)
        val rows = root.getJSONArray("rows")
        fun twin(value: Int) = JSONObject(rows.getJSONObject(0).toString()).put("value", value)
        val second = rows.getJSONObject(1)
        root.put("rows", JSONArray().put(twin(10)).put(second).put(twin(20)).put(second))
        val result = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertEquals(second.getString("provider_id"), result.rows.single().providerId)
        root.put("rows", JSONArray().put(second).put(twin(10)).put(twin(20)).put(twin(30)))
        assertEquals(result.rows, parseProviderUsage(root.toString(), allowSynthetic = true).rows)
    }

    @Test
    fun unknownIdIsAcceptedAndLaterCleanedForDisplay() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("provider_id", "brand_new_provider")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.toString(), parsed.refusedRows.isEmpty())
        assertEquals("brand_new_provider", parsed.rows.first { it.metric == "used_percent" && it.kind == "subscription" }.providerId)
        assertEquals("Brand new provider", providerName("brand_new_provider"))
    }

    @Test
    fun otherRouteNamesOneRouteAndIsAlwaysProxyTraffic() {
        val ok = JSONObject(sample)
        ok.getJSONArray("rows").getJSONObject(0).put("provider_id", "other_route")
            .put("scope", "route_7").put("kind", "proxy_estimate")
        val parsedOk = parseProviderUsage(ok.toString(), allowSynthetic = true)
        assertTrue(parsedOk.refusedRows.toString(), parsedOk.refusedRows.isEmpty())

        val bad = JSONObject(sample)
        bad.getJSONArray("rows").getJSONObject(0).put("provider_id", "other_route")
            .put("scope", "account").put("kind", "billing")
        val parsedBad = parseProviderUsage(bad.toString(), allowSynthetic = true)
        assertTrue(parsedBad.refusedRows.any { it.contains("row 0") })
    }

    @Test
    fun aMetricThisAppDoesNotKnowIsCountedNotRefused() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("metric", "mystery_metric")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.toString(), parsed.refusedRows.isEmpty())
        assertEquals(45, parsed.rows.size)
        assertEquals(1, parsed.needsUpdate["subscription"])
    }

    @Test
    fun valuedRowNeedsReadTime() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("observed_at", JSONObject.NULL)
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 0") })
    }

    @Test
    fun nullFigureIsNotZero() {
        val parsed = parseProviderUsage(sample, allowSynthetic = true)
        val junie = parsed.rows.first { it.providerId == "junie" }
        assertNull(junie.value)
    }
}
