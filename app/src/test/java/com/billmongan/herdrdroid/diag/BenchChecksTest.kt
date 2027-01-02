package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.20 (card hd2220-bench-report): phone bench checklist for release acceptance. B01-B07 are the
 * pending manual release checks, plus the 2.2.20 queued Codex reveal, key toggle, and warning hide/show
 * under load. Safe automated diagnostics can pre-mark safe checks; manual checks stay guided. The report
 * is redacted plain text for agents and is shared only by explicit user action.
 */
class BenchChecksTest {
    @Test fun everyReleaseAcceptanceCaseAndTheTwoPhoneChecksArePresent() {
        val ids = benchChecks.map { it.id }
        assertEquals("duplicate check ids", ids.size, ids.toSet().size)
        assertEquals(12, benchChecks.size)
        assertEquals(listOf("A01","A02","B01","B02","B03","B04","B05","B06","B07","B08","B09","B10"), ids)
        val titles = benchChecks.joinToString("\n") { it.title }
        listOf(
            "Report redaction",
            "Report shape and counts",
            "Chat send on each agent kind",
            "Claude chat-view question cards",
            "Terminal arrow keys",
            "Approval allow and deny",
            "Subagent view",
            "Codex resume working-directory picker",
            "Grok ghost text",
            "Codex queued question reveal",
            "Hide keys and Show keys",
            "Warning hide/show under load",
        ).forEach { title -> assertTrue("missing check: $title\n$titles", titles.contains(title)) }
    }

    @Test fun phoneChecksCoverQueueRecoveryAndBusyWarningCleanup() {
        val steps = benchChecks.associate { it.id to it.steps }
        for (word in listOf("two test servers", "fingerprint", "held finger", "code box"))
            assertTrue(steps.getValue("B04").contains(word))
        for (word in listOf("Send when ready", "restart", "draft", "Held"))
            assertTrue(steps.getValue("B01").contains(word))
        for (word in listOf("matches that session", "no new pane opens", "Dismiss", "restart"))
            assertTrue(steps.getValue("B10").contains(word))
    }

    @Test fun everyCheckTellsWhereAndHowAndWhatPassMeans() {
        for (c in benchChecks) {
            assertTrue("${c.id} has no screen", c.screen.isNotBlank())
            assertTrue("${c.id} has no steps", c.steps.isNotBlank())
            assertTrue("${c.id} has no pass line", c.pass.isNotBlank())
        }
        // B01-B07 are the pending manual release acceptance cases.
        for (id in listOf("B01","B02","B03","B04","B05","B06","B07")) {
            val c = benchChecks.first { it.id == id }
            assertTrue("$id should be manual", c.manual)
            assertTrue("$id should be pending-preloaded", c.pendingPreloaded)
        }
    }

    @Test fun reportCarriesTheMarksScreenTimeAndEvidence() {
        val marks = mapOf("B01" to BenchMark.Passed, "B02" to BenchMark.Failed, "B03" to BenchMark.Unavailable)
        val seconds = mapOf("B01" to 42L)
        val evidence = mapOf("B01" to "manual pass", "B02" to "answer not delivered", "B03" to "no device")
        val report = benchReport("2.2.20", true, marks, seconds, evidence, 42L)
        assertTrue(report, report.startsWith("HERDRDROID BENCH REPORT version=2.2.20 build=local-safe pass=1 fail=1 unavailable=1 unrun=9 elapsed=42s"))
        assertTrue(report, report.contains("B01 PASS screen=chat time=42s evidence=manual pass"))
        assertTrue(report, report.contains("B02 FAIL screen=chat time=0s evidence=answer not delivered"))
        assertTrue(report, report.contains("B03 UNAVAILABLE screen=terminal view time=0s evidence=no device"))
        assertTrue(report, report.contains("B10 UNRUN"))
    }

    @Test fun reportHoldsOnlySafeRedactedFields() {
        val report = benchReport("2.2.20", false, mapOf("B01" to BenchMark.Passed), mapOf("B01" to 5L), mapOf("B01" to "ok"), 5L)
        val lines = report.trim().lines()
        assertTrue(lines[0], lines[0].startsWith("HERDRDROID BENCH REPORT version=2.2.20 build=release pass=1 fail=0 unavailable=0 unrun=11 elapsed=5s"))
        val caseLines = lines.drop(1)
        assertEquals("one line per bench case", benchChecks.size, caseLines.size)
        for (line in caseLines) {
            assertTrue(line, Regex("""^[AB]\d{2} (UNRUN|UNAVAILABLE|PASS|FAIL) screen=[a-z /]+ time=\d+s evidence=.+$""").matches(line))
        }
        assertFalse(report, report.contains("pane "))
        assertFalse(report, report.contains("@"))
        assertFalse(report, report.contains("http"))
    }

    @Test fun reportTakesSecretsAndHostsOut() {
        val secret = "sk-" + "live_" + "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val report = benchReport("2.2.20 $secret", true, emptyMap(), emptyMap(), mapOf("B01" to "user@host /opt/bench/private https://x.test"), 0L)
        assertFalse(report, report.contains(secret))
        assertFalse(report, report.contains("user@host"))
        assertFalse(report, report.contains("/opt/bench/private"))
        assertFalse(report, report.contains("https://x.test"))
        assertTrue(report, report.contains("[key redacted]"))
        assertTrue(report, report.contains("build=local-safe"))
    }

    @Test fun safeAutomatedDiagnosticsNeverMarkManualCases() {
        val result = runSafeBenchDiagnostics { "2.2.20" }
        assertTrue(result.ran.contains("A01"))
        assertTrue(result.ran.contains("A02"))
        for (id in listOf("B01","B02","B03","B04","B05","B06","B07","B08","B09","B10")) {
            assertFalse("$id must not be auto-marked", result.marks.containsKey(id))
        }
        assertTrue(result.evidence.keys.all { it in result.ran })
    }

    @Test fun reportIncludesLatestDiagnosticsAndManualResultsAfterRerun() {
        val first = runSafeBenchDiagnostics { "2.2.20" }
        val marks = linkedMapOf<String, com.billmongan.herdrdroid.diag.BenchMark>()
        val evidence = linkedMapOf<String, String>()
        marks.putAll(first.marks)
        evidence.putAll(first.evidence)
        marks["B01"] = com.billmongan.herdrdroid.diag.BenchMark.Passed
        evidence["B01"] = "manual pass"
        // rerun diagnostics: automated results update, manual remains.
        val second = runSafeBenchDiagnostics { "2.2.20" }
        for ((id, mark) in second.marks) { marks[id] = mark; evidence[id] = second.evidence[id].orEmpty() }
        val report = benchReport("2.2.20", true, marks, emptyMap(), evidence, 7L)
        assertTrue(report, report.contains("elapsed=7s"))
        assertTrue(report, report.contains("B01 PASS"))
        assertTrue(report, report.contains("A01 PASS") || report.contains("A01 FAIL"))
        assertTrue(report, report.contains("A02 PASS") || report.contains("A02 FAIL"))
        // counts include diagnostics and manual pass
        val header = report.lineSequence().first()
        assertTrue(header, header.contains("pass="))
        assertTrue(header, header.contains("elapsed=7s"))
    }
}
