package com.billmongan.herdrdroid.providerusage

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5: the provider-usage file, validated row by row; one bad row never hides a good one. */
class ProviderUsageParseTest {
    private val sample: String =
        checkNotNull(javaClass.getResource("/provider-usage/sample.json")).readText()

    @Test
    fun everyFixtureRowIsAccepted() {
        val parsed = parseProviderUsage(sample, allowSynthetic = true)
        assertTrue(parsed.refusedRows.toString(), parsed.refusedRows.isEmpty())
        assertEquals(40, parsed.rows.size)
    }

    @Test
    fun syntheticFileIsRefusedInProduction() {
        val parsed = parseProviderUsage(sample, allowSynthetic = false)
        assertTrue(parsed.refused)
        assertTrue(parsed.rows.isEmpty())
        assertNotNull(parsed.fileRefusal)
    }

    @Test
    fun wrongSchemaVersionIsRefused() {
        val json = JSONObject(sample).apply { put("schema_version", 2) }.toString()
        assertTrue(parseProviderUsage(json, allowSynthetic = true).refused)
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
        val rows = root.getJSONArray("rows")
        rows.getJSONObject(0).put("value", "ten")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertEquals(39, parsed.rows.size)
        assertTrue(parsed.rows.none { it.providerId == "claude" })
        assertTrue(parsed.refusedRows.any { it.contains("row 0") })
    }

    @Test
    fun linkInAFieldIsRefused() {
        val withLink = JSONObject(sample)
        withLink.getJSONArray("rows").getJSONObject(1).put("coverage_note", "measured https://example.test")
        val parsed = parseProviderUsage(withLink.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 1") })
        assertEquals(39, parsed.rows.size)
    }

    @Test
    fun missingRequiredFieldIsRefused() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(2).remove("additive")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 2") })
        assertEquals(39, parsed.rows.size)
    }

    @Test
    fun conflictingDuplicateIsRefusedAndIdenticalOneKeptOnce() {
        val root = JSONObject(sample)
        val rows = root.getJSONArray("rows")
        val first = JSONObject(rows.getJSONObject(0).toString())
        rows.put(first)                                   // identical copy: kept once
        val changed = JSONObject(rows.getJSONObject(0).toString()).apply { put("value", 99.0) }
        rows.put(changed)                                 // same identity, different number
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertEquals(40, parsed.rows.size)
        assertEquals(1, parsed.rows.count { it.providerId == "claude" && it.value == 10.0 })
        assertTrue(parsed.refusedRows.any { it.contains("conflicts") })
    }

    @Test
    fun unknownEnumIsRefused() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("kind", "other")
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 0") })
    }

    @Test
    fun usedPercentMustBeAPercentInRange() {
        val root = JSONObject(sample)
        root.getJSONArray("rows").getJSONObject(0).put("value", 140.0)
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        assertTrue(parsed.refusedRows.any { it.contains("row 0") })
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
        val root = JSONObject(sample)
        val junie = root.getJSONArray("rows").let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
            .first { it.getString("provider_id") == "junie" }
        assertNull(junie.get("value"))
        val parsed = parseProviderUsage(root.toString(), allowSynthetic = true)
        val row = parsed.rows.first { it.providerId == "junie" }
        assertNull(row.value)
    }
}
