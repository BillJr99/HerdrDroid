package com.billmongan.herdrdroid

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.diag.ISSUE_COMMAND
import com.billmongan.herdrdroid.diag.IssueState
import com.billmongan.herdrdroid.diag.issueBody
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.UPLOAD_MARKER
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.2: a report posted as a public issue, against a fake gh. No issue is ever made here. */
@RunWith(AndroidJUnit4::class)
class PostIssue232Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val screen = "fixture@127.0.0.1 /home/demo/work\nmail someone@made-up.example\nAllow this action?\n"
    private val url = "https://github.com/BillJr99/HerdrDroid/issues/41"
    private val sent = mutableListOf<Pair<String, ByteArray>>()
    private var answer: suspend () -> ExecResult = { ExecResult(0, "$url\n", "") }

    @After fun clean() {
        CrashReport.dir(ApplicationProvider.getApplicationContext()).deleteRecursively()
    }

    private fun fixture(agent: String = "claude", test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture(agent, screen)
        try {
            f.state("tmpProbeServerId", "fixture")
            f.state("tmpProbeResult", TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = emptyList<String>())))
            f.shown()
            val ssh = HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })
            val link = Any()
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.set(f.vm, Herdr(ssh, "/fixture/herdr", Backend.TUI, null, object : Herdr.Commands {
                override val connection: Any? = link
                override suspend fun bulk(command: String) = ExecResult(0, "", "")
                override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
                override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                    sent += command to input
                    return answer()
                }
            }))
            f.test()
        } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun SendNowVm227Test.Fixture.draft(why: String = "Not sent."): IssueDraft {
        val r = checkNotNull(vm.noteFailure("fixture", "p1", why))
        vm.openIssue(r, r.lines, "it broke on fixture at 127.0.0.1")
        return checkNotNull(vm.issues.draft)
    }

    private fun SendNowVm227Test.Fixture.post(draft: IssueDraft) {
        vm.postIssue(draft, draft.title, issueBody(draft.rows, draft.removed).text)
        idle()
    }

    private fun SendNowVm227Test.Fixture.stateOf(draft: IssueDraft) = vm.issues.states[draft.id]

    @Test fun nothingLeavesUntilPostAndThenExactlyThePageGoes() = fixture {
        val d = draft()
        idle()
        assertTrue(sent.isEmpty())
        assertTrue(vm.failureReports.kept().isEmpty())
        val body = issueBody(d.rows, d.removed).text
        post(d)
        assertEquals(ISSUE_COMMAND, sent.single().first)
        val json = JSONObject(String(sent.single().second))
        assertEquals(d.title, json.getString("title"))
        assertEquals(body, json.getString("body"))
        assertEquals(setOf("title", "body"), json.keys().asSequence().toSet())
        assertEquals(IssueState.Posted(url), stateOf(d))
        assertEquals(url, vm.failureReports.kept().single().issue)
    }

    @Test fun theScreenAndTheNamesStayOutUnlessAsked() = fixture {
        val d = draft()
        val plain = issueBody(d.rows, d.removed).text
        assertFalse(plain, "Allow this action?" in plain)
        assertFalse(plain, "127.0.0.1" in plain || "fixture" in plain.lowercase())
        assertTrue(plain, "Android " in plain && "Phone: " in plain && "Note: it broke on [server] at [server]" in plain)
        assertFalse(plain, " UTC" in plain)
        assertTrue(d.canAddScreen)
        val before = d.taken()
        d.withScreen = true
        val whole = issueBody(d.rows, d.removed).text
        assertTrue(whole, "Allow this action?" in whole)
        assertFalse(whole, "made-up" in whole || "fixture" in whole || "demo" in whole)
        assertTrue(d.taken() > before)
    }

    @Test fun aPrivatePaneCanNeverAddItsScreen() = fixture("hermes") {
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        // Even after the user added the screen to the report itself.
        val added = r.lines + vm.failureReports.leftOutScreen(r.id).orEmpty()
        vm.openIssue(r, added, "")
        val d = checkNotNull(vm.issues.draft)
        assertFalse(d.canAddScreen)
        d.withScreen = true
        assertFalse("Allow this action?" in issueBody(d.rows, d.removed).text)
    }

    @Test fun anOldReportThatLostItsScreenMarkPostsNoScreen() = fixture {
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        val old = r.copy(open = null)
        vm.openIssue(old, old.lines.filter { it != "Screen at that moment:" }, "")
        val d = checkNotNull(vm.issues.draft)
        assertFalse(d.canAddScreen)
        val body = issueBody(d.rows, d.removed).text
        assertTrue(body, "App: HerdrDroid" in body)
        assertFalse(body, "Allow this action?" in body)
    }

    @Test fun twoTapsMakeOneIssue() = fixture {
        val gate = CompletableDeferred<ExecResult>()
        answer = { gate.await() }
        val d = draft()
        post(d)
        post(d)
        assertEquals(1, sent.size)
        assertEquals(IssueState.Posting, stateOf(d))
        gate.complete(ExecResult(0, url, ""))
        idle()
        post(d)
        assertEquals(1, sent.size)
    }

    @Test fun aConnectionLostAfterItStartedSaysItMayHaveBeenPosted() = fixture {
        answer = { throw IOException("gone") }
        val d = draft()
        post(d)
        assertEquals(IssueState.Uncertain, stateOf(d))
        assertEquals("", vm.failureReports.kept().single().issue)
        // It is not tried again by itself.
        idle()
        assertEquals(1, sent.size)
    }

    @Test fun noConnectionSendsNothing() = fixture {
        state("link", Link.OFFLINE)
        val d = draft()
        post(d)
        assertTrue(sent.isEmpty())
        assertTrue(stateOf(d) is IssueState.NotPosted)
        assertTrue(vm.failureReports.kept().isEmpty())
    }

    @Test fun aConnectionReplacedBeforeTheCommandSendsNothing() = fixture {
        answer = { throw com.billmongan.herdrdroid.ssh.ConnectionChanged() }
        val d = draft()
        post(d)
        assertTrue(stateOf(d) is IssueState.NotPosted)
        assertEquals(null, vm.failureReports.kept().single().issue)
    }

    @Test fun ghMissingOrSignedOutSaysSoAndKeepsNothingPosted() = fixture {
        for (r in listOf(ExecResult(127, "HERDRDROID_NO_GH\n", ""), ExecResult(4, "", "gh auth login"))) {
            answer = { r }
            val d = draft("Not sent: $r")
            post(d)
            assertTrue(stateOf(d) is IssueState.NotPosted)
        }
        assertTrue(vm.failureReports.kept().all { it.issue == null })
    }

    @Test fun aCrashReportStaysOnThePhoneWhenSavedOnTheServer() = fixture {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        CrashReport.write(app, "crash", "stack", "claude")
        val report = CrashReport.pending(app).single()
        val results = mutableListOf<Pair<String, Boolean>>()
        answer = { ExecResult(1, "", "No space left on device") }
        vm.saveCrash(report) { line, there -> results += line to there }
        idle()
        assertFalse(results.last().second)
        val bytes = report.text.toByteArray()
        answer = { ExecResult(0, "$UPLOAD_MARKER\n/inbox/${report.name}\n${bytes.size}\n${sha256Hex(bytes)}\n", "") }
        vm.saveCrash(report) { line, there -> results += line to there }
        idle()
        assertEquals("Saved on Fixture: /inbox/${report.name}" to true, results.last())
        assertEquals(1, CrashReport.pending(app).size)
    }

    @Test fun aPostedCrashReportStaysAndRemembersItsIssue() = fixture {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        CrashReport.write(app, "crash", "thread main: java.lang.IllegalStateException\n\tat com.billmongan.herdrdroid.A.b(A.kt:1)", "claude; 1 server")
        val report = CrashReport.pending(app).single()
        vm.openIssue(report)
        val d = checkNotNull(vm.issues.draft)
        assertTrue(d.title, d.title.startsWith("HerdrDroid crash report IllegalStateException"))
        assertTrue("com.billmongan.herdrdroid.A.b(A.kt:1)" in issueBody(d.rows, d.removed).text)
        assertFalse(d.canAddScreen)
        assertEquals(null, CrashReport.issue(report))
        post(d)
        assertEquals(1, CrashReport.pending(app).size)
        assertEquals(url, CrashReport.issue(report))
    }
}
