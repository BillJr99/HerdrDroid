package com.billmongan.herdrdroid.quota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The saved Hermes quota report, captured and scrubbed, parsed into one hold per pane. */
class QuotaReportParseTest {
    private val sample = checkNotNull(javaClass.getResource("/quota/sample-report.json")).readText()

    @Test
    fun sampleReportParsesToOneHoldPerPane() {
        val holds = parseQuotaReport(sample).holds
        assertEquals(
            listOf("agy", "claude", "codex", "copilot", "grok", "kiro", "muse", "vibe"),
            holds.map { it.pane },
        )
        // 2.2.20: Antigravity has two model groups; the hold is the group with room (Claude and GPT, 1.71), not Gemini (59.8).
        assertEquals(1.71, holds.first { it.pane == "agy" }.usedPercent, 0.0001)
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

    @Test
    fun malformedJsonReturnsEmpty() {
        assertEquals(emptyList<QuotaHold>(), parseQuotaReport("{not json").holds)
    }

    @Test
    fun missingProvidersReturnsEmpty() {
        assertEquals(emptyList<QuotaHold>(), parseQuotaReport("""{"observed_at":1}""").holds)
    }

    @Test
    fun providerWithoutWindowsIsSkipped() {
        val holds = parseQuotaReport(
            """{"providers":{"claude":{"coverage":[]},"codex":{"windows":[{"used_percent":50.0}]}}}""",
        ).holds
        assertEquals(listOf("codex"), holds.map { it.pane })
        assertEquals(50.0, holds.single().usedPercent, 0.0001)
    }

    @Test
    fun heldAt95AndNotAt94Point9() {
        val holds = parseQuotaReport(
            """{"providers":{"claude":{"windows":[{"used_percent":95.0}]},"codex":{"windows":[{"used_percent":94.9}]}}}""",
        ).holds
        assertEquals(listOf("claude", "codex"), holds.map { it.pane })
        assertTrue(holds.first { it.pane == "claude" }.held)
        assertTrue(!holds.first { it.pane == "codex" }.held)
    }

    @Test
    fun over100CountsAsUsedAndHeld() {
        val holds = parseQuotaReport("""{"providers":{"claude":{"windows":[{"used_percent":104.0}]}}}""").holds
        assertEquals(104.0, holds.single().usedPercent, 0.0001)
        assertTrue(holds.single().held)
    }
}
