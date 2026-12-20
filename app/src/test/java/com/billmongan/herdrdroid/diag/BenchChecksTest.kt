package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (card hd2220-bench-mode): the phone bench checklist. Every case in release-acceptance-cases.txt
 * becomes an actionable manual check, plus the two 2.2.20 phone checks (the queued Codex reveal and the
 * key toggle). The report carries the mark, the screen and the timing for each, counts them, and takes
 * secrets out. It holds no identifiers and no chat or terminal text.
 */
class BenchChecksTest {
    @Test fun everyReleaseAcceptanceCaseAndTheTwoPhoneChecksArePresent() {
        val ids = benchChecks.map { it.id }
        assertEquals("duplicate check ids", ids.size, ids.toSet().size)
        assertEquals(9, benchChecks.size)
        val titles = benchChecks.joinToString("\n") { it.title }
        listOf(
            "Chat send on each agent kind",
            "Claude chat-view question cards",
            "Terminal arrow keys",
            "Approval allow and deny",
            "Subagent view",
            "Codex resume working-directory picker",
            "Grok ghost text",
            "Codex queued question reveal",
            "Hide keys and Show keys",
        ).forEach { title -> assertTrue("missing check: $title\n$titles", titles.contains(title)) }
    }

    @Test fun everyCheckTellsWhereAndHowAndWhatPassMeans() {
        for (c in benchChecks) {
            assertTrue("${c.id} has no screen", c.screen.isNotBlank())
            assertTrue("${c.id} has no steps", c.steps.isNotBlank())
            assertTrue("${c.id} has no pass line", c.pass.isNotBlank())
        }
    }

    @Test fun reportCarriesTheMarksScreenAndTime() {
        val marks = mapOf("B01" to BenchMark.Pass, "B02" to BenchMark.Fail)
        val seconds = mapOf("B01" to 42L)
        val report = benchReport("2.2.20", true, marks, seconds)
        assertTrue(report, report.startsWith("HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=1 fail=1 untested=7"))
        assertTrue(report, report.contains("B01 PASS screen=chat time=42s"))
        assertTrue(report, report.contains("B02 FAIL screen=chat time=0s"))
        assertTrue(report, report.contains("B09 UNTESTED"))
        assertEquals(10, report.trim().lines().size)
    }

    @Test fun reportHoldsOnlyTheVersionBuildMarksScreensAndTimes() {
        val report = benchReport("2.2.20", false, mapOf("B01" to BenchMark.Pass), mapOf("B01" to 5L))
        val lines = report.trim().lines()
        assertEquals(10, lines.size)
        assertTrue(lines[0], lines[0].startsWith("HERDRDROID BENCH REPORT version=2.2.20 build=release pass=1 fail=0 untested=8"))
        for (line in lines.drop(1)) {
            assertTrue(line, Regex("""^B\d{2} (UNTESTED|PASS|FAIL) screen=[a-z]+ time=\d+s$""").matches(line))
        }
    }

    @Test fun reportTakesSecretsOutOfItsHeader() {
        val secret = "sk-" + "live_" + "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val report = benchReport("2.2.20 $secret", true, emptyMap(), emptyMap())
        assertFalse(report, report.contains(secret))
        assertTrue(report, report.contains("[key redacted]"))
        assertTrue(report, report.contains("build=local-safe"))
    }
}
