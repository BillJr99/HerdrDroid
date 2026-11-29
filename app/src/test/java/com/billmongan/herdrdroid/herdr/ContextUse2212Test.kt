package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextUse2212Test {
    private val report = """[
      {"pane":"claude","pct":42.5,"source":"x","session":"s","status":"working","action":"below"},
      {"pane":"codex","pct":74.6,"source":"x","action":"would-send(band 70)"},
      {"pane":"agy","pct":null,"source":"none","action":"unknown"},
      {"pane":"big","pct":115.5,"source":"x","action":"held"},
      {"pane":"neg","pct":-3,"source":"x"},
      {"pct":50.0},
      {"pane":"","pct":50.0},
      {"pane":"str","pct":"50"},
      {"pane":"edge0","pct":0},
      {"pane":"edge100","pct":100},
      {"pane":"win","pct":23.1,"window":1000000,"window_source":"x"},
      {"pane":"nowin","pct":10.0,"window":null,"window_source":"none"},
      {"pane":"badwin","pct":10.0,"window":"1M"},
      {"pane":"zerowin","pct":10.0,"window":0}
    ]"""

    @Test fun parsesValidRowsAndDropsUnknownOnes() {
        val r = parseContextUse(report, 1000L)
        assertEquals(setOf("claude", "codex", "edge0", "edge100", "win", "nowin", "badwin", "zerowin"), r.keys)
        assertEquals(42.5, r.getValue("claude").percent, 0.0)
        assertEquals(1000L, r.getValue("claude").at)
        assertNull(r["agy"]); assertNull(r["big"]); assertNull(r["neg"]); assertNull(r["str"])
    }

    @Test fun missingPaneRowsAreIgnoredAndOtherPanesAreAbsent() {
        val r = parseContextUse(report, 0L)
        assertNull(r["grok"])
        assertEquals(8, r.size)
    }

    @Test fun windowIsReadOnlyWhenTheReportGivesARealNumber() {
        val r = parseContextUse(report, 0L)
        assertEquals(1_000_000L, r.getValue("win").window)
        assertNull(r.getValue("claude").window)
        assertNull(r.getValue("nowin").window)
        assertNull(r.getValue("badwin").window)
        assertNull(r.getValue("zerowin").window)
        assertEquals(23.1, r.getValue("win").percent, 0.0)
    }

    @Test fun windowNames() {
        assertEquals("1M", contextWindowText(1_000_000L))
        assertEquals("1.01M", contextWindowText(1_007_997L))
        assertEquals("1.5M", contextWindowText(1_500_000L))
        assertEquals("475K", contextWindowText(475_000L))
        assertEquals("202K", contextWindowText(202_000L))
        assertEquals("128K", contextWindowText(128_000L))
        assertEquals("900", contextWindowText(900L))
    }

    @Test fun badOutputGivesNothing() {
        assertTrue(parseContextUse("", 0L).isEmpty())
        assertTrue(parseContextUse("not json", 0L).isEmpty())
        assertTrue(parseContextUse("{\"pane\":\"x\",\"pct\":5}", 0L).isEmpty())
        assertTrue(parseContextUse("[] trailing", 0L).isEmpty())
        assertTrue(parseContextUse("x".repeat(CONTEXT_OUTPUT_LIMIT + 1), 0L).isEmpty())
    }

    @Test fun bandsFollowTheHandoffAndResetThresholds() {
        assertEquals(ContextBand.OK, contextBand(0.0))
        assertEquals(ContextBand.OK, contextBand(69.9))
        assertEquals(ContextBand.HANDOFF, contextBand(70.0))
        assertEquals(ContextBand.HANDOFF, contextBand(84.9))
        assertEquals(ContextBand.RESET, contextBand(85.0))
        assertEquals(ContextBand.RESET, contextBand(100.0))
    }

    @Test fun wedgeSweepIsProportionalAndClamped() {
        assertEquals(0f, contextSweep(0.0), 0.001f)
        assertEquals(90f, contextSweep(25.0), 0.001f)
        assertEquals(180f, contextSweep(50.0), 0.001f)
        assertEquals(360f, contextSweep(100.0), 0.001f)
        assertEquals(360f, contextSweep(140.0), 0.001f)
        assertEquals(0f, contextSweep(-5.0), 0.001f)
    }

    @Test fun labelsAndDescriptions() {
        assertEquals("context 42%", contextLabel(42.4))
        assertEquals("context 75%", contextLabel(74.6))
        assertTrue(contextDescription(42.0).contains("42 percent"))
        assertTrue(contextDescription(75.0).contains("handoff"))
        assertTrue(contextDescription(90.0).contains("full"))
        assertEquals("Context window 23 percent of 1M in use", contextDescription(23.1, 1_000_000L))
        assertEquals("Context window 23 percent in use", contextDescription(23.1, null))
    }

    @Test fun oldReadingsAreUnknown() {
        val r = ContextReading(40.0, 1_000L)
        assertNotNull(contextFresh(r, 1_000L + CONTEXT_STALE_MILLIS))
        assertNull(contextFresh(r, 1_001L + CONTEXT_STALE_MILLIS))
        assertNull(contextFresh(null, 0L))
    }
}
