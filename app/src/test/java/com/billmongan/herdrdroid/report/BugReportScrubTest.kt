package com.billmongan.herdrdroid.report

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One tap's bug report must not carry the log's secrets (2.2.17). The report body is what goes on
 * the board, so the test checks the body, not just [BugReport.scrub].
 */
class BugReportScrubTest {
    private val email = "bill@example.com"
    private val hostname = "herdr.example.com"
    private val otherHost = "herdr.example.net"
    private val ip = "192.0.2.19"
    private val ipv6 = "2001:db8::1"
    private val token = "sk-ABCDEFGHIJKLMNOP"
    private val home = "/home/demo/Documents/workspace/active/secret.txt"

    private val log = """
        12:00:00.000 [link] connected to $hostname as $email
        12:00:01.000 [link] peer $ip token $token
        12:00:02.000 [link] read $home
        12:00:03.000 [link] v6 peer $ipv6 via $otherHost
        12:00:04.000 [link] pane w2:pYC waited on a question with 2 choices
    """.trimIndent()

    @Test fun reportTakesOutEmailHostnameIpAndToken() {
        val report = BugReport.build("2.2.17", "buildhost2", "w2:pYC", log, 0L)
        assertFalse(report.body, report.body.contains(email))
        assertFalse(report.body, report.body.contains(hostname))
        assertFalse(report.body, report.body.contains(otherHost))
        assertFalse(report.body, report.body.contains(ip))
        assertFalse(report.body, report.body.contains(ipv6))
        assertFalse(report.body, report.body.contains(token))
        assertFalse(report.body, report.body.contains("/home/demo"))
    }

    @Test fun reportScrubsTheHeaderToo() {
        val report = BugReport.build("2.2.17", email, "w2:pYC", "nothing secret here", 0L)
        assertFalse(report.body, report.body.contains(email))
        assertTrue(report.body, report.body.contains("pane: w2:pYC"))
    }

    @Test fun scrubKeepsTheAppsOwnIdentifiersAndPlainNumbers() {
        assertTrue(BugReport.scrub("package com.billmongan.herdrdroid is public").contains("com.billmongan.herdrdroid"))
        assertTrue(BugReport.scrub("app version 2.2.17 at 12:34:56").contains("2.2.17"))
        assertTrue(BugReport.scrub("app version 2.2.17 at 12:34:56").contains("12:34:56"))
    }

    @Test fun reportKeepsTheOrdinaryLines() {
        val report = BugReport.build("2.2.17", "buildhost2", "w2:pYC", log, 0L)
        assertTrue(report.body, report.body.contains("pane w2:pYC waited on a question with 2 choices"))
        assertTrue(report.body, report.body.contains("bug report"))
    }

    @Test fun scrubLeavesPlainTextAlone() {
        val text = "Pane w2:pYC waited on a question with 2 choices."
        assertTrue(BugReport.scrub(text).contains("w2:pYC"))
    }
}
