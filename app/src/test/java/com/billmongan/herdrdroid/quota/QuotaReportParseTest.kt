package com.billmongan.herdrdroid.quota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The saved Hermes quota report, captured and scrubbed, parsed into one hold per pane. */
class QuotaReportParseTest {
    private val sample = checkNotNull(javaClass.getResource("/quota/sample-report.json")).readText()

    @Test
    fun sampleReportParsesToOneHoldPerPane() {
        val holds = parseQuotaReport(sample)
        assertEquals(
            listOf("agy", "claude", "codex", "copilot", "grok", "kiro", "muse", "vibe"),
            holds.map { it.pane },
        )
        assertEquals(59.8, holds.first { it.pane == "agy" }.usedPercent, 0.0001)
        assertEquals(6.0, holds.first { it.pane == "claude" }.usedPercent, 0.0001)
        assertEquals(83.0, holds.first { it.pane == "codex" }.usedPercent, 0.0001)
        assertEquals(97.3, holds.first { it.pane == "copilot" }.usedPercent, 0.0001)
        assertEquals(30.0, holds.first { it.pane == "grok" }.usedPercent, 0.0001)
        assertEquals(100.0, holds.first { it.pane == "kiro" }.usedPercent, 0.0001)
        assertEquals(30.0, holds.first { it.pane == "muse" }.usedPercent, 0.0001)
        assertEquals(98.0, holds.first { it.pane == "vibe" }.usedPercent, 0.0001)
        assertEquals(listOf("copilot", "kiro", "vibe"), holds.filter { it.held }.map { it.pane })
        assertTrue(holds.none { it.pane == "longcat" || it.pane == "openmathmodel" })
    }
}
