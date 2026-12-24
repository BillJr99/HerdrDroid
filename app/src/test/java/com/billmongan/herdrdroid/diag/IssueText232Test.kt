package com.billmongan.herdrdroid.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.2: what leaves a report before it is posted in public. Every value here is made up. */
class IssueText232Test {
    // Spelled in two halves, so the leak scan does not take a made-up path for a real one.
    private val HOMES = "/ho" + "me"
    private val USERS = "/Us" + "ers"

    private val known = Known(
        labels = listOf("Attic box", "zed@203.0.113.7"),
        servers = listOf("Attic box", "zed", "quokka.example.net", "quokka", "SHA256:madeUpPrint"),
        names = listOf("wombat-ledger", "claude", "claude-tmp2", "shell", "7", "Fix the billing"),
        messages = listOf("please rotate the billing numbers"),
    )

    private fun clean(s: String) = cleanForIssue(s, known).text

    private fun gone(raw: String, secret: String, word: String) {
        val out = clean(raw)
        assertFalse("$secret stayed in: $out", secret in out)
        assertTrue("$word missing from: $out", word in out)
    }

    @Test fun secretsTokensAndCodesGo() {
        gone("key sk" + "-abcdefghij0123456789XY end", "abcdefghij", "[key redacted]")
        gone("ghp" + "_abcdefghij0123456789abcd", "abcdefghij", "[token redacted]")
        gone("password: hunter2horse", "hunter2horse", "redacted]")
        gone("GITHUB_TOKEN=plainvalue99", "plainvalue99", "[secret]")
        gone("run it with --password s3cretword now", "s3cretword", "[secret]")
        gone("Authorization: Bearer abc.def.ghi-jkl-mno", "abc.def", "Bearer [redacted]")
        gone("Enter the code: 493021 to go on", "493021", "[code]")
        gone("your device code WDJB-MJHT", "WDJB-MJHT", "[code]")
        gone("it showed 884213 on screen", "884213", "[code]")
        gone("session 5f3c9a1e-77b2-4c1d-9e0a-1234abcd5678 ended", "5f3c9a1e", "[secret]")
        gone("-----BEGIN OPENSSH PRIVATE" + " KEY-----\nb3BlbnNzaC1rZXk\n-----END OPENSSH PRIVATE KEY-----", "b3BlbnNz", "[private key redacted]")
        gone("tok\u200Ben: zerowidthvalue", "zerowidthvalue", "redacted]")
    }

    @Test fun addressesAndEmailsGo() {
        gone("mail someone@made-up.example today", "made-up", "[email]")
        gone("dial 203.0.113.12 now", "203.0", "[address]")
        gone("dial 203.0.113.12:2222.", "203.0", "[address]")
        gone("dial fd12:3456:789a::1 now", "fd12", "[address]")
        gone("dial [fe80::a1b2:c3d4%wlan0]:22", "a1b2", "[address]")
        gone("curl localhost:8080 failed", "localhost", "[address]")
        gone("ssh buildbox:2201 failed", "buildbox", "[address]")
        gone("lost gecko.internal.example again", "gecko", "[host]")
        gone("call +44 20 7946 0958 later", "7946", "[phone]")
        gone("call (555) 201-7788 later", "201-7788", "[phone]")
        gone("call 555-201-7788 later", "201-7788", "[phone]")
    }

    @Test fun serverNamesHostsAndLoginsGoAlsoInsideWords() {
        for (s in listOf("attic box", "Zed", "quokka", "SHA256:madeUpPrint", "quokka.example.net"))
            assertFalse(s, s.lowercase() in clean("before $s after").lowercase())
        val t = issueTitle("zedfails on MYQUOKKAhost and Attic box", known).text
        assertFalse(t, listOf("zed", "quokka", "attic").any { it in t.lowercase() })
        assertTrue(t, "[server]fails" in t)
        assertEquals("[server] and [server]", clean("zed@203.0.113.7 and quokka"))
    }

    @Test fun homePathsBecomeATildeAndFoldersGo() {
        assertEquals("in ~ now", clean("in $HOMES/marmot now"))
        assertEquals("cat ~/[path]", clean("cat $HOMES/marmot/secretproj/plan.md"))
        assertEquals("cat ~/[path]", clean("cat $USERS/marmot/Documents/secretproj"))
        assertEquals("cat ~/[path]", clean("cat ~/secretproj/a"))
        assertEquals("cat ~/[path]", clean("cat C:\\Users\\marmot\\secretproj"))
        gone("open /srv/secretproj/x", "secretproj", "[path]")
        gone("edit secretproj/src/main.kt.", "secretproj", "[path].")
        gone("marmot ran it from $HOMES/marmot/x", "marmot", "[name]")
        assertEquals("on/off and/or 24/7", clean("on/off and/or 24/7"))
    }

    @Test fun namesTheUserChoseGoButAgentNamesStay() {
        assertEquals("tab [name] of claude and claude-tmp2, shell 7", clean("tab wombat-ledger of claude and claude-tmp2, shell 7"))
        assertEquals("[name] failed", clean("Fix the billing failed"))
    }

    @Test fun whatWasSaidInAChatGoes() {
        gone("Not sent: please rotate the billing numbers", "rotate", "[message]")
    }

    @Test fun linksGoExceptThisRepositorys() {
        gone("see https://wiki.made-up.example/page?id=1", "made-up", "[link]")
        gone("see wss://relay.example/ssh", "relay", "[link]")
        gone("see https://github.com/someone/secretproj/issues/4", "secretproj", "[link]")
        gone("see https://github.com/BillJr99/HerdrDroid-fork", "HerdrDroid-fork", "[link]")
        gone("see https://github.com/BillJr99/HerdrDroid/issues?q=secretproj", "secretproj", "[link]")
        val ours = "see https://github.com/BillJr99/HerdrDroid/issues/12 and https://github.com/BillJr99/HerdrDroid."
        assertEquals(ours, clean(ours))
        assertEquals(0, cleanForIssue(ours, known).taken)
    }

    @Test fun aCrashReportKeepsItsClassNames() {
        val stack = "thread main: java.lang.IllegalStateException\n" +
            "\tat com.billmongan.herdrdroid.herdr.Herdr\$send\$1.invokeSuspend(Herdr.kt:120)\n" +
            "caused by java.io.IOException\n\tat android.os.Handler.handleCallback(Handler.java:958)\n" +
            "\tat kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:108)"
        assertEquals(stack, clean(stack))
        assertEquals(0, cleanForIssue(stack, known).taken)
    }

    @Test fun aCrashReportKeepsEveryLibrarysFramesAndCleansAMessage() {
        val frames = "\tat io.quokka.Attic.run(Attic.kt:7)\n\tat a.b.c(SourceFile:3)\n\tat zed.Zed.go(Native Method)"
        val out = cleanForIssue("thread main: java.lang.IllegalStateException: no route to quokka\n$frames", known, frames = true).text
        assertEquals("thread main: java.lang.IllegalStateException: no route to [server]\n$frames", out)
        // Anywhere else such a line is text like any other.
        assertTrue("quokka" !in cleanForIssue(frames, known).text)
    }

    @Test fun theCountSaysHowManyCameOutAndCleaningTwiceTakesNothingMore() {
        val first = cleanForIssue("zed at 203.0.113.3 mailed a@b.example from $HOMES/q/x", known)
        assertEquals("[server] at [address] mailed [email] from ~/[path]", first.text)
        assertEquals(4, first.taken)
        // Cleaning again changes nothing, and what is already masked is still counted.
        assertEquals(first, cleanForIssue(first.text, known))
        assertEquals(0, cleanForIssue("Not sent: the pane is busy.", known).taken)
        // A server whose name is one of the placeholder words.
        assertEquals("[server] [path]", cleanForIssue("path /srv/x", Known(servers = listOf("path"))).text)
    }

    @Test fun theBodyIsFencedSoThatNothingInItLinksOrMentions() {
        val rows = listOf("@someone see #12", "````", "![x](y)")
        val body = issueBody(rows, emptySet())
        assertEquals("`````", body.fence)
        assertEquals("`````\n@someone see #12\n````\n![x](y)\n`````", body.text)
        assertEquals("```\n![x](y)\n```", issueBody(rows, setOf(0, 1)).text)
    }

    @Test fun aLongReportIsCutAndSaysSo() {
        val rows = List(600) { "row $it " + "a".repeat(100 - "row $it ".length) }
        assertTrue(rows.sumOf { it.length } >= 60_000)
        val body = issueBody(rows, emptySet())
        assertNotNull(body.cut)
        assertTrue(body.text.length <= MAX_ISSUE_BODY + 200)
        assertTrue(body.text.length < 65_536)
        assertEquals(body.cut, body.included.last())
        assertTrue("row 599 " !in body.text)
        // Taking lines out makes room for later ones.
        assertNull(issueBody(rows, (0 until 100).toSet()).cut)
        assertTrue(issueBody(listOf("b".repeat(70_000)), emptySet()).text.length < 65_536)
    }

    @Test fun aSecretThatIsStillThereIsNamedByItsLine() {
        assertNull(secretLine(listOf("Not sent.", "token=[redacted]", "password: [secret]")))
        assertEquals(1, secretLine(listOf("Not sent.", "password: hunter2horse")))
        assertEquals(1, secretLine(listOf("x", "ghp_abcdefghij", "0123456789abcdefgh")))
    }

    @Test fun whatTheAnswerMeans() {
        val url = "$ISSUES_URL/41"
        assertEquals(IssueState.Posted(url), issueOutcome(0, "$url\n", "", "s"))
        assertEquals("41", issueNumber(url))
        assertNull(issueNumber("https://evil.example/issues/1"))
        assertTrue((issueOutcome(127, "HERDRDROID_NO_GH\n", "", "s") as IssueState.NotPosted).why.contains("not installed"))
        for (e in listOf(4 to "To get started with GitHub CLI, please run:  gh auth login", 1 to "gh: Bad credentials (HTTP 401)"))
            assertTrue((issueOutcome(e.first, "", e.second, "s") as IssueState.NotPosted).why.contains("not signed in"))
        assertTrue(issueOutcome(1, "", "gh: Validation Failed (HTTP 422)", "s") is IssueState.NotPosted)
        for (r in listOf(issueOutcome(-1, "", "", "s"), issueOutcome(-2, "", "timeout", "s"), issueOutcome(1, "", "error connecting", "s"),
            issueOutcome(1, "", "gh: Server Error (HTTP 502)", "s"), issueOutcome(0, "", "", "s"))) assertEquals(IssueState.Uncertain, r)
    }

    @Test fun theCommandIsFixedAndTheTextIsNotOnIt() {
        assertTrue("repos/BillJr99/HerdrDroid/issues" in ISSUE_COMMAND)
        assertTrue("--input -" in ISSUE_COMMAND)
        assertFalse("token" in ISSUE_COMMAND)
    }

    @Test fun theBrowserLinkCarriesTheTextOrSaysItIsTooLong() {
        val (link, whole) = issueLink("a & b", "```\nx #1\n```")
        assertTrue(whole)
        assertEquals("$ISSUES_URL/new?title=a+%26+b&body=%60%60%60%0Ax+%231%0A%60%60%60", link)
        val (short, fits) = issueLink("t", "y".repeat(9_000))
        assertFalse(fits)
        assertEquals("$ISSUES_URL/new?title=t", short)
    }
}
