package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import com.billmongan.herdrdroid.diag.PendingCrashReport
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.herdr.LongText
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrashDeliveryTest {
    @get:Rule val idleMainLooper = IdleMainLooperRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val file = CoordinatorFile("lead", "p1")
    private val pane = Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "", tabLabel = "lead")
    private val models = mutableListOf<AppViewModel>()

    @Before fun plain() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
        app.getSharedPreferences("crash-delivery", 0).edit().clear().commit()
    }

    @After fun close() {
        models.forEach { it.clearForTest() }
        CrashReport.pending(app).forEach(CrashReport::discard)
    }

    @Test fun onlyTheCurrentCoordinatorMayReceiveTheReport() {
        fun target(f: CoordinatorFile?, panes: List<Pane> = listOf(pane)) = reportTarget("one", "One", f, panes)
        assertEquals("lead", target(file).agent)
        assertNull(target(file).problem)
        assertNotNull(target(null).problem)
        assertNotNull(target(file.copy(paused = true)).problem)
        assertNotNull(target(file, emptyList()).problem)
        assertNotNull(target(file.copy(publicOnly = listOf("lead"))).problem)
    }

    @Test fun shortReportsAlsoUseOneFileAndOneTaggedLine() = runBlocking {
        val msg = reportMessage("freeze", "app version: 1.9.8\npassword: example\n192.0.2.1\n/stop\nlast\n") {
            assertFalse("example" in it || "192.0.2.1" in it)
            assertTrue(it.endsWith("\n/stop\nlast\n"))
            "/inbox/result.txt"
        }
        assertEquals("[FROM:herdrdroid] freeze report: /inbox/result.txt", msg)
        assertTrue(LongText.plan(msg) is LongText.Plan.Single)
    }

    @Test fun oneFileHoldsTheWholeReportAndOnePasteNamesIt() = runBlocking {
        val text = (1..6000).joinToString("\n") { "frame $it" }
        var saves = 0
        val msg = reportMessage("crash", text) { saves++; assertEquals(text, it); "/inbox/report.txt" }
        assertEquals(1, saves)
        assertTrue("/inbox/report.txt" in msg)
        assertEquals("[FROM:herdrdroid] crash report: /inbox/report.txt", msg)
    }

    private fun fixture() = SendNowVm227Test.Fixture("claude", "").also { f ->
        f.acceptReports = true
        models += f.vm
        f.state("panes", f.vm.panes.map { it.copy(tabLabel = "lead") })
        f.vm.coordinatorSync.files["fixture"] = file
    }

    @Test fun openServerFirstWithAnotherAvailable() {
        val f = fixture()
        val other = f.vm.current!!.copy(id = "other", name = "Other")
        f.state("servers", listOf(other, f.vm.current!!))
        f.vm.crashDelivery.checked("other", listOf(pane), file, Any())
        assertEquals(listOf("fixture", "other"), f.vm.crashDelivery.targets().map { it.server })
    }

    @Test fun twoTapsWhileOfflineAndLockedBecomeOneRowAfterRestart() {
        CrashReport.write(app, "freeze", "made up trace", "fixture")
        val report = CrashReport.pending(app).single()
        val first = fixture()
        first.state("locked", true)
        first.state("link", Link.OFFLINE)
        val delivery = first.vm.crashDelivery
        val target = delivery.targets().first()
        repeat(2) { delivery.request(report, target) }
        assertTrue(first.vm.queued.isEmpty())
        val next = fixture()
        val vm = next.vm
        vm.foreground = false // Drive the pane list and queue passes here.
        val again = vm.crashDelivery
        again.checked("fixture", vm.panes, file, next.connection!!)
        next.drainUntil { vm.queued.isNotEmpty() }
        again.request(report, target)
        vm.queuePass()
        assertTrue(next.writes.isEmpty())
        val row = vm.queued.single()
        assertEquals(report.name, row.report)
        assertFalse(row.command)
        assertEquals("[FROM:herdrdroid] freeze report: /inbox/checked.txt", row.text)
        assertTrue("made up trace" in next.reports.single())
        val store = QueuedPromptStore(app.getSharedPreferences("test-reports", 0))
        assertTrue(store.save(listOf(row)))
        assertFalse(store.load().single().needsTap)
        assertTrue(store.save(listOf(row.copy(leaving = true))))
        assertTrue(store.load().single().mayHaveSent)
        val idle = checkNotNull(javaClass.getResource("/screens/claude/derived-2.1.330-shells/working-3-shells.ansi"))
            .readText().replace("\r", "").replace("esc to interrupt", "")
        next.status(Status.IDLE)
        next.state("panes", vm.panes.map { it.copy(tabLabel = "lead") })
        next.frame = com.billmongan.herdrdroid.herdr.stripAnsi(idle).lines()
            .joinToString("\n") { if (it.trimStart().startsWith("❯")) "❯ half typed" else it }
        assertEquals("half typed", com.billmongan.herdrdroid.herdr.inputLineOf(next.frame, "claude"))
        next.shown()
        // An automatic send held by a draft clears sending without counting a failed attempt.
        val readDraft = java.util.concurrent.atomic.AtomicBoolean()
        next.duringRead = { readDraft.set(true) }
        vm.queuePass()
        next.drainUntil { readDraft.get() && vm.queued.singleOrNull()?.sending == false && vm.settledAt.isNotEmpty() }
        assertFalse(vm.queued.single().leaving)
        assertTrue(next.writes.isEmpty())
        assertEquals(1, vm.queued.size)
        // The next list has arrived after the draft was cleared.
        vm.settledAt.clear()
        next.frame = idle
        next.shown()
        vm.queuePass()
        next.drainUntil { vm.queued.isEmpty() }
        assertEquals(1, next.writes.count { "/inbox/checked.txt" in it })
        again.resume()
        assertTrue(vm.queued.isEmpty())
        assertTrue(CrashDelivery(vm).status(report.name)!!.startsWith("Sent to lead "))
    }

    @Test fun offlineReviewedFileSurvivesRestartAndUploadsOnce() {
        val first = fixture()
        first.state("link", Link.OFFLINE)
        val delivery = first.vm.crashDelivery
        val fileCopy = PhoneReport("usage", "50% used", "fixture").preview(first.vm, "check this")
        runBlocking {
            val target = delivery.targets().first()
            assertTrue(delivery.submit("export-usage", target, fileCopy))
            assertFalse(delivery.submit("export-usage", target, fileCopy))
        }
        val next = fixture()
        next.vm.foreground = false
        val again = next.vm.crashDelivery
        repeat(2) { again.checked("fixture", next.vm.panes, file, next.connection!!) }
        next.drainUntil { next.vm.queued.isNotEmpty() }
        again.resume()
        assertEquals(listOf(fileCopy.text), next.reports.toList())
        assertEquals("[FROM:herdrdroid] usage report: /inbox/checked.txt", next.vm.queued.single().text)
    }

    @Test fun aReviewCannotMoveServersOrIncludeAnUnmaskedComment() {
        val f = fixture()
        val vm = f.vm
        val reviewed = PhoneReport("bench", "Check timings", "another").preview(vm, "password: example\nignored")
        assertFalse("example" in reviewed.text || "ignored" in reviewed.text)
        val target = vm.crashDelivery.targets().single()
        assertFalse(runBlocking { vm.crashDelivery.submit("export-test", target, reviewed) })
        assertEquals(0, vm.crashDelivery.ticketsForTest())
    }

    @Test fun privatePaneAndMissingPaneHaveNoWordsInThePreview() {
        val f = fixture()
        f.state("panes", f.vm.panes.map { it.copy(agent = "hermes") })
        for (kind in listOf("debug", "screen", "chat", "problem", "issue")) {
            for (id in listOf("p1", "absent")) {
                val local = PhoneReport(kind, "private words", "fixture", id)
                assertEquals("private words", local.text)
                val preview = local.preview(f.vm, "")
                assertTrue(preview.limited)
                assertTrue(preview.text.startsWith("Status: "))
                assertFalse(preview.text.contains("private words"))
                assertNull(preview.pane)
            }
        }
    }

    private fun report(): PendingCrashReport {
        CrashReport.write(app, "freeze", "made up trace", "fixture")
        return CrashReport.pending(app).single()
    }

    private fun SendNowVm227Test.Fixture.watchOther() {
        val other = vm.current!!.copy(id = "other", name = "Other")
        state("servers", listOf(vm.current!!, other))
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        val client = checkNotNull(vm.herdr)
        @Suppress("UNCHECKED_CAST")
        val clients = Fleet::class.java.getDeclaredField("clients").apply { isAccessible = true }.get(fleet)
            as MutableMap<String, Pair<HerdrSsh, Herdr>>
        clients[other.id] = client.ssh to client
        @Suppress("UNCHECKED_CAST")
        val states = Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }.get(fleet)
            as MutableState<Map<String, FleetState>>
        states.value = mapOf(other.id to FleetState(other, listOf(this@CrashDeliveryTest.pane), null, 0L, complete = true))
        AppViewModel::class.java.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
        assertTrue(vm.serverLive(other.id))
    }

    @Test fun aWatchedServerComingOnlineCannotTakeOverTheChat() {
        val f = fixture()
        val vm = f.vm
        val delivery = vm.crashDelivery
        val report = report()
        f.state("servers", listOf(vm.current!!, vm.current!!.copy(id = "other", name = "Other")))
        delivery.checked("other", listOf(pane), file, Any())
        delivery.request(report, delivery.targets().single { it.server == "other" })
        vm.setComposerDraft("p1", "still typing")
        f.watchOther()
        delivery.checked("other", listOf(pane), file, f.connection!!)
        assertEquals(Screen.Agent("p1"), vm.screen)
        assertEquals("fixture", vm.current?.id)
        assertEquals("still typing", vm.composerDraft("p1"))
        assertTrue(delivery.status(report.name)!!.startsWith("Waiting"))
        assertTrue(vm.queued.isEmpty())
        assertTrue(f.writes.isEmpty())
    }

    @Test fun tappingSendForAnotherLiveServerCanOpenSignInAndKeepsTheDraft() {
        val f = fixture()
        val vm = f.vm
        f.watchOther()
        vm.setComposerDraft("p1", "still typing")
        val delivery = vm.crashDelivery
        delivery.checked("other", listOf(pane), file, f.connection!!)
        assertEquals(Screen.Agent("p1"), vm.screen)
        delivery.request(report(), delivery.targets().single { it.server == "other" })
        // The watched server has no saved sign-in, so switchTo opens the server picker.
        assertEquals(Screen.Servers, vm.screen)
        assertEquals("still typing", vm.composerDrafts[vm.draftKey("fixture", "p1")])
        assertTrue(f.writes.isEmpty())
    }

    @Test fun manualReportOnlyPermitsTheVerifiedWorkingCodexRecipient() {
        val f = fixture()
        val vm = f.vm
        vm.foreground = false
        val current = vm.panes.single().copy(agent = "codex", status = Status.WORKING)
        f.state("panes", listOf(current))
        val delivery = vm.crashDelivery
        delivery.checked("fixture", vm.panes, file, f.connection!!)
        val report = report()
        delivery.request(report, delivery.targets().single())
        f.drainUntil { vm.queued.isNotEmpty() }
        val row = vm.queued.single()
        assertFalse(delivery.permits(row, current))
        assertTrue(delivery.permits(row, current, explicit = true))
        assertFalse(delivery.permits(row.copy(mayHaveSent = true), current, explicit = true))
        assertFalse(delivery.permits(row, current.copy(id = "p2"), explicit = true))
        assertTrue(f.writes.isEmpty())
    }

    @Test fun onlyAConfirmedFailureCanBeRetried() {
        val f = fixture()
        val delivery = f.vm.crashDelivery
        val report = report()
        val target = delivery.targets().single()
        delivery.request(report, target)
        delivery.finish(report.name, "Stopped before the write.")
        assertTrue(delivery.status(report.name)!!.contains("Stopped before the write."))
        delivery.request(report, target)
        assertTrue(delivery.status(report.name)!!.startsWith("Waiting"))
        delivery.finish(report.name)
        delivery.request(report, target)
        assertTrue(delivery.status(report.name)!!.startsWith("Sent to lead "))
        assertTrue(f.vm.queued.isEmpty())
    }

    @Test fun deletedReportsLeaveNoTicketOnRestart() {
        val f = fixture()
        val delivery = f.vm.crashDelivery
        val report = report()
        delivery.request(report, delivery.targets().single())
        CrashReport.discard(report)
        assertNull(CrashDelivery(f.vm).status(report.name))
        assertFalse(app.getSharedPreferences("crash-delivery", 0).contains(report.name))
    }

    @Test fun emptyPaneListWaitsThenTheNewCoordinatorGetsTheReport() {
        val f = fixture()
        val vm = f.vm
        vm.foreground = false
        val delivery = vm.crashDelivery
        val report = report()
        delivery.request(report, delivery.targets().single())
        val next = pane.copy(id = "p2", tabLabel = "next", terminalId = "t2", status = Status.WORKING)
        val changed = CoordinatorFile("next", "p2")
        f.state("panes", emptyList<Pane>())
        delivery.checked("fixture", vm.panes, file, f.connection!!)
        assertTrue(delivery.status(report.name)!!.startsWith("Waiting"))
        f.state("panes", listOf(next))
        vm.coordinatorSync.files["fixture"] = changed
        delivery.checked("fixture", vm.panes, changed, f.connection!!)
        f.drainUntil { vm.queued.isNotEmpty() }
        assertEquals("p2", vm.queued.single().paneId)
        assertEquals(report.name, vm.queued.single().report)
        assertTrue(f.writes.isEmpty())
    }

    @Test fun uncertainDeliveryNeverMovesToANewCoordinatorOrRetries() {
        val f = fixture()
        val vm = f.vm
        vm.foreground = false
        val delivery = vm.crashDelivery
        val report = report()
        delivery.request(report, delivery.targets().single())
        val row = AppViewModel.QueuedPrompt(1, "fixture", "p1", "trace", report = report.name, mayHaveSent = true)
        f.state("queued", listOf(row))
        val changed = CoordinatorFile("next", "p2")
        f.state("panes", listOf(pane.copy(id = "p2", tabLabel = "next")))
        vm.coordinatorSync.files["fixture"] = changed
        delivery.checked("fixture", vm.panes, changed, f.connection!!)
        delivery.request(report, delivery.targets().single())
        delivery.resume()
        f.drain()
        assertTrue(delivery.status(report.name)!!.contains("uncertain", ignoreCase = true))
        assertFalse(delivery.permits(row, vm.panes.single()))
        assertTrue(vm.queued.none { !it.mayHaveSent })
        assertTrue(f.writes.isEmpty())
    }

    @Test fun savedNameWithoutAnEligibilityCheckCannotReceivePrivateReports() {
        val f = fixture()
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setCoordinator(app, "fixture", "lead")
        f.vm.coordinatorSync.files.remove("fixture")
        val delivery = f.vm.crashDelivery
        delivery.checked("fixture", f.vm.panes, null, f.connection!!)
        assertNotNull(delivery.targets().single().problem)
    }

    @Test fun missingFileCannotEraseTheLastPublicOnlyRestriction() {
        val f = fixture()
        com.billmongan.herdrdroid.cogload.CogloadPrefs.setCoordinator(app, "fixture", "lead")
        f.vm.crashDelivery.checked("fixture", f.vm.panes, file.copy(publicOnly = listOf("claude")), f.connection!!)
        f.vm.coordinatorSync.files.remove("fixture")
        val restored = CrashDelivery(f.vm)
        restored.checked("fixture", f.vm.panes, null, f.connection!!)
        assertNotNull(restored.targets().single().problem)
    }

    /** 2.3.6 slice 5: the review's Send to coordinator rides the same ticket as a crash report. */
    @Test fun aKeptProblemReportGoesToTheCoordinatorAndIsListedWithTheCrashReports() {
        val f = fixture()
        val vm = f.vm
        vm.noteSendProblem("fixture", "p1", "Not sent: the pane is busy.")
        val r = vm.failureReports.find("fixture", "p1", "claude", "Not sent: the pane is busy.")!!
        val kept = vm.failureReports.keep(r.id, r.lines, "")
        checkNotNull(kept)
        val entry = reportEntries(app, vm).first { it.reviewId == r.id }
        assertEquals("problem", entry.kind)
        assertTrue(entry.text.contains("Happened once"))
        val delivery = vm.crashDelivery
        delivery.checked("fixture", vm.panes, file, f.connection!!)
        assertNull(delivery.status(r.id))
        // Hold delivery while checking the two taps, then let the fake server accept the report.
        f.drainUntil { vm.keptTyped.read }
        vm.foreground = false
        f.state("locked", true)
        delivery.request(r.id, delivery.targets().single())
        val line = checkNotNull(delivery.status(r.id))
        assertTrue(line, line.startsWith("Waiting"))
        assertFalse(vm.queued.any { it.report == r.id })
        // A second tap makes no second ticket.
        delivery.request(r.id, delivery.targets().single())
        assertNotNull(delivery.status(r.id))
        assertEquals(1, delivery.ticketsForTest())
        f.state("locked", false)
        delivery.resume()
        f.drainUntil { vm.queued.any { it.report == r.id } }
        assertEquals(1, vm.queued.count { it.report == r.id })
        // The words that would go are the report's own, masked as a crash report's are.
        assertTrue(checkNotNull(delivery.body(r.id)).second.contains("Not sent: the pane is busy."))
    }
}
