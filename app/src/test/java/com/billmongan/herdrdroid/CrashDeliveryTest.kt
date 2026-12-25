package com.billmongan.herdrdroid

import android.app.Application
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

    @Test fun onePastePreservesLinesAndMasksTheReportAgain() = runBlocking {
        val msg = reportMessage("freeze", "app version: 2.3.5\npassword: example\n192.0.2.1\n/stop\nlast\n") { error("unexpected file") }
        assertTrue(msg.startsWith("HerdrDroid 2.3.5 freeze report from the phone. Please look into it.\n"))
        assertFalse("example" in msg || "192.0.2.1" in msg)
        assertTrue(msg.endsWith("\n/stop\nlast\n"))
        assertTrue(LongText.plan(msg) is LongText.Plan.Single)
    }

    @Test fun oneFileHoldsTheWholeReportAndOnePasteNamesIt() = runBlocking {
        val text = (1..6000).joinToString("\n") { "frame $it" }
        var saves = 0
        val msg = reportMessage("crash", text) { saves++; assertEquals(text, it); "/inbox/report.txt" }
        assertEquals(1, saves)
        assertTrue("/inbox/report.txt" in msg)
        assertEquals(text.lines().take(10), msg.lines().drop(2))
    }

    private fun fixture() = SendNowVm227Test.Fixture("claude", "").also { f ->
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
        assertTrue("made up trace" in row.text)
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
        assertEquals(1, next.writes.count { "made up trace" in it })
        again.resume()
        assertTrue(vm.queued.isEmpty())
        assertTrue(CrashDelivery(vm).status(report.name)!!.startsWith("Sent to lead "))
    }
}
