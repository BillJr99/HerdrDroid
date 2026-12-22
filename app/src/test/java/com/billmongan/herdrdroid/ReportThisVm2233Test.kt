package com.billmongan.herdrdroid

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.UPLOAD_MARKER
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.2.33: a failure is noted with the pane as it was then. */
@RunWith(AndroidJUnit4::class)
class ReportThisVm2233Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val screen = "\u001b[1mfixture@127.0.0.1\u001b[0m /home/demo/work\nAllow this action?\n"

    private fun saying(kept: List<String>?) = TmpProbe(true, emptyList(), null, emptyList(), privateAgents = kept)

    private fun fixture(agent: String = "claude", probe: TmpProbeResult? = TmpProbeResult.Supported(saying(emptyList())), test: SendNowVm227Test.Fixture.() -> Unit) {
        val f = SendNowVm227Test.Fixture(agent, screen)
        try {
            f.state("tmpProbeServerId", "fixture")
            f.state("tmpProbeResult", probe)
            f.shown()
            DiagLog.owner = { f.vm.logOwner(it) }
            f.test()
        } finally {
            DiagLog.owner = null
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun SendNowVm227Test.Fixture.report(why: String) = checkNotNull(vm.reportOf("fixture", "p1", why))

    @Test fun theReportHoldsTheScreenOfTheFailureNotOfTheReview() = fixture {
        vm.noteSendProblem("fixture", "p1", "Not sent to Claude: the pane is busy.")
        frame = "Something else"
        shown()
        val text = report("Not sent to Claude: the pane is busy.").text()
        assertTrue(text, "Allow this action?" in text)
        assertFalse(text, "Something else" in text)
        assertTrue(text, "Happened once" in text)
        assertTrue(text, "Agent: claude" in text)
        assertTrue(text, "App: HerdrDroid ${BuildConfig.VERSION_NAME}" in text)
        assertTrue(text, "Pane size: at least " in text)
    }

    @Test fun namesAddressesAndPathsAreMasked() = fixture {
        DiagLog.log("send", "to p1: held on 127.0.0.1 for /home/demo/work")
        val text = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent to fixture@127.0.0.1.")).text()
        for (value in listOf("fixture", "127.0.0.1", "/home/", "demo")) assertFalse("$value in $text", value in text)
        assertTrue(text, "What the app tried:" in text)
    }

    @Test fun aPrivatePaneLeavesItsScreenOutUntilAsked() = fixture("hermes") {
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        assertEquals(PRIVATE_SCREEN, r.leftOut)
        assertFalse("Allow this action?" in r.text())
        assertTrue("Allow this action?" in vm.failureReports.leftOutScreen(r.id).orEmpty())
    }

    @Test fun theServersOwnPrivateAgentsArePrivateToo() =
        fixture("opencode", TmpProbeResult.Supported(saying(listOf("opencode-private")))) {
            val pane = Pane("p1", "tab", "w1", "opencode", Status.WORKING, "", "/fixture")
            assertEquals(true, vm.paneIsPrivate("fixture", pane.copy(tabLabel = "opencode-private")))
            assertEquals(true, vm.paneIsPrivate("fixture", pane.copy(tabLabel = "opencode-private-tmp2")))
            assertEquals(false, vm.paneIsPrivate("fixture", pane.copy(tabLabel = "opencode-2")))
        }

    @Test fun aServerThatHasNotAnsweredLeavesTheScreenOut() = fixture(probe = null) {
        assertEquals(UNKNOWN_SCREEN, vm.noteFailure("fixture", "p1", "Not sent.")?.leftOut)
    }

    @Test fun onlyAClearAnswerLetsTheScreenIn() = fixture {
        for (answer in listOf(TmpProbeResult.Unsupported, TmpProbeResult.Unknown, TmpProbeResult.Supported(saying(null)))) {
            state("tmpProbeResult", answer)
            val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent.", mark = "$answer"))
            assertEquals("$answer", UNKNOWN_SCREEN, r.leftOut)
            assertFalse("$answer", "Allow this action?" in r.text())
            assertTrue("Allow this action?" in vm.failureReports.leftOutScreen(r.id).orEmpty())
        }
        state("tmpProbeResult", TmpProbeResult.Supported(saying(emptyList())))
        assertNull(vm.paneIsPrivate("fixture", null))
        assertNull(vm.paneIsPrivate("fixture", Pane("p9", "tab", "w1", null, Status.IDLE, "", "/fixture")))
    }

    @Test fun theLogOfAPanePrivateOrNotKnownStaysOutToo() = fixture("hermes") {
        DiagLog.log("answer", "p1: tapped \"Private option\"")
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        assertFalse("Private option" in r.text())
        assertTrue(vm.failureReports.leftOutScreen(r.id).orEmpty().any { "Private option" in it })
    }

    @Test fun aLineThatMayBeAnotherServersStaysOut() = fixture {
        val other = Server(id = "other", name = "Other", host = "192.0.2.1", port = 22, user = "someone", herdrPath = "/fixture/herdr")
        val mine = vm.servers
        DiagLog.log("send", "to p1: first line")
        state("servers", mine + other)
        // Nothing is known of the other server's panes.
        DiagLog.log("send", "to p1: second line")
        assertNull(vm.logOwner("to p1: x"))
        vm.fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        fun panes(vararg ids: String, error: String? = null) = Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }
            .get(vm.fleet).let { @Suppress("UNCHECKED_CAST") (it as androidx.compose.runtime.MutableState<Map<String, FleetState>>) }
            .also { it.value = mapOf("other" to FleetState(other, ids.map { id -> Pane(id, "t", "w", "claude", Status.IDLE, "", "/x") }, error, 0)) }
        panes("p1")
        DiagLog.log("send", "to p1: third line")
        panes("p7")
        DiagLog.log("send", "to p1: fourth line")
        panes(error = "gone")
        assertNull(vm.logOwner("to p1: x"))
        val text = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent.")).text()
        for ((line, there) in listOf("first" to true, "second" to false, "third" to false, "fourth" to true)) assertEquals(line, there, "$line line" in text)
        assertTrue(DiagLog.about("other").isEmpty())
    }

    @Test fun aLongScreenKeepsItsLastRowsAndAllOfTheCard() = fixture {
        frame = (0 until 1_000).joinToString("\n") { "row $it" }
        shown()
        val card = Prompt("Delete it?", listOf(Choice("Yes", "1", false)))
        val lines = checkNotNull(vm.noteFailure("fixture", "p1", WRONG_CARD, known = true, card = card)).lines
        assertTrue("The card showed: Delete it?" in lines)
        assertTrue("  [1] Yes" in lines)
        assertTrue("row 999" in lines && "row 800" in lines)
        assertFalse("row 799" in lines)
    }

    @Test fun aWrongCardReportsWhatTheCardShowed() = fixture {
        val card = Prompt("Delete it?", listOf(Choice("Yes", "1", false)))
        val text = checkNotNull(vm.noteFailure("fixture", "p1", WRONG_CARD, known = true, card = card)).text()
        assertTrue(text, "The card showed: Delete it?" in text)
        assertTrue(text, "[1] Yes" in text)
    }

    @Test fun aWrongCardOnAPrivatePaneSaysNothingOfTheCard() = fixture("hermes") {
        val card = Prompt("Delete it?", listOf(Choice("Yes", "1", false)))
        assertFalse("Delete it?" in checkNotNull(vm.noteFailure("fixture", "p1", WRONG_CARD, known = true, card = card)).text())
    }

    @Test fun anotherPanesScreenIsNeverTakenForThisOne() = fixture {
        state("paneTextPane", "p2")
        val text = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent.")).text()
        assertFalse("Allow this action?" in text)
        assertTrue(text, "the app was not reading this pane then" in text)
    }

    @Test fun ordinaryNotesAreNotFailures() = fixture {
        assertNull(vm.noteFailure("fixture", "p1", "Message sent."))
        assertNull(vm.noteFailure(null, "p1", "Not sent."))
    }

    @Test fun aRowThatStopsWaitingIsNotedOnce() = fixture {
        val watch = vm.viewModelScope.launch { vm.watchRowFailures() }
        val q = queue("Hello")
        fun settle() { Snapshot.sendApplyNotifications(); shadowOf(Looper.getMainLooper()).idle() }
        settle()
        val stuck = q.copy(needsTap = true, note = "Tap Send immediately.")
        state("queued", listOf(stuck)); settle()
        state("queued", listOf(stuck.copy(text = "Hello again"))); settle()
        val why = checkNotNull(rowFailure(stuck))
        val r = checkNotNull(vm.failureReports.find("fixture", "p1", "claude", why))
        assertEquals(1, r.count)
        assertTrue("Allow this action?" in r.text())
        watch.cancel()
    }

    @Test fun saveUploadsExactlyTheReviewedText() = fixture {
        var sent: ByteArray? = null
        val ssh = HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })
        val link = Any()
        AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.set(vm, Herdr(ssh, "/fixture/herdr", Backend.TUI, null, object : Herdr.Commands {
            override val connection: Any? = link
            override suspend fun bulk(command: String) = ExecResult(0, "", "")
            override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
            override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
                sent = input
                return ExecResult(0, "$UPLOAD_MARKER\n/inbox/report.txt\n${input.size}\n${sha256Hex(input)}\n", "")
            }
        }))
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        assertNull(sent)
        val kept = checkNotNull(vm.failureReports.keep(r.id, listOf("Kept line"), "A sentence"))
        assertEquals("/inbox/report.txt", runBlocking { vm.saveReport(kept) })
        val text = String(checkNotNull(sent))
        assertEquals(kept.text(), text)
        assertFalse("Allow this action?" in text)
        assertEquals("/inbox/report.txt", vm.failureReports.get(r.id)?.path)
    }

    @Test fun aReportThatCouldNotBeSavedStaysOnThePhone() = fixture {
        val r = checkNotNull(vm.noteFailure("fixture", "p1", "Not sent."))
        val kept = checkNotNull(vm.failureReports.keep(r.id, r.lines, ""))
        state("link", Link.OFFLINE)
        assertNotNull(runCatching { runBlocking { vm.saveReport(kept) } }.exceptionOrNull())
        assertEquals(listOf(r.id), vm.failureReports.kept().map { it.id })
        assertNull(vm.failureReports.get(r.id)?.path)
    }
}
