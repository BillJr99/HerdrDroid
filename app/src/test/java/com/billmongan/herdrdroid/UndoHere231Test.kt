package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.RelayResult
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.io.File
import java.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** 2.3.1, Undo to here: a send makes a checkpoint in a real repository with the real program, and the undo goes back to it. */
@RunWith(AndroidJUnit4::class)
class UndoHere231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val temp = TemporaryFolder()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-undo", name = "FixtureUndo", host = "127.0.0.1", port = 1, user = "fixundo", herdrPath = "/fixture/herdr")
    private val rule = "\u2500".repeat(60)
    private val composer = "earlier output\n\n$rule\n\u276f \n$rule\n  ? for shortcuts"
    private lateinit var repo: File
    private lateinit var pane: Pane
    private lateinit var fake: Fake

    @Before fun open() {
        repo = temp.newFolder("repo").canonicalFile
        git("init", "-q")
        File(repo, "a.txt").writeText("one")
        git("add", "a.txt")
        git("-c", "user.name=t", "-c", "user.email=t", "commit", "-qm", "first")
        pane = Pane("w1:p1", "w1:t1", "w1", "claude", Status.IDLE, "", repo.path, terminalId = "t1", scrollOffset = 0)
        fake = Fake(composer, repo.path)
        field(vm, "herdr").set(vm, fake.client)
        state("servers", listOf(server))
        state("current", server)
        state("link", Link.CONNECTED)
        state("panes", listOf(pane))
        idle()
    }

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val undo get() = vm.undoHere
    private val sheet get() = checkNotNull(undo.sheet)

    private fun send() {
        vm.sendMessage(pane, "hello")
        until("the message went") { fake.arrived.isNotEmpty() }
        idle()
    }

    private fun sendAndMark() {
        send()
        until("the mark") { undo.marks.size == 1 }
    }

    private fun openSheet(again: Boolean = false) {
        undo.open(pane, undo.marks.last(), again)
        until("the sheet has its answer") { !sheet.busy }
    }

    private fun tapUndo() {
        undo.undo()
        until("the undo ended") { !sheet.busy }
    }

    @Test fun aMessageCanBeUndoneAndTheUndoToo() {
        sendAndMark()
        val mark = undo.marks.single()
        assertNotNull("$mark", mark.id)
        assertEquals(repo.path, mark.root)
        assertFalse("no word of the message goes with the request", fake.asked.any { "hello" in it })

        File(repo, "a.txt").writeText("two")
        File(repo, "new.txt").writeText("new")
        openSheet()
        val look = checkNotNull(sheet.look) { "${sheet.problem}" }
        assertEquals(listOf("a.txt"), look.changed.names)
        assertEquals(listOf("new.txt"), look.new.names)
        assertEquals("looking changes nothing", "two", File(repo, "a.txt").readText())

        tapUndo()
        val done = checkNotNull(sheet.done) { "${sheet.problem}" }
        assertEquals(1 to 1, done.restored to done.removed)
        assertEquals("one", File(repo, "a.txt").readText())
        assertFalse(File(repo, "new.txt").exists())
        assertNotNull(undo.marks.single().undone)

        openSheet(again = true)
        tapUndo()
        assertEquals("two", File(repo, "a.txt").readText())
        assertEquals("new", File(repo, "new.txt").readText())
        assertNull("used up", undo.marks.single().undone)
        assertNotNull("the message's own stays", undo.marks.single().id)
    }

    @Test fun aTypedBangCommandRunsWithoutACheckpoint() {
        val f = BangSend2215VmTest.Fixture("claude", composer)
        try {
            assertTrue(f.vm.undoHere.on)
            assertTrue(f.runTyped("!pwd"))
            assertTrue(f.writes().single().contains("'pane' 'run' 'p1' 'pwd'"))
            assertTrue(f.inputs.none { "checkpoint.py" in it.first })
            assertTrue(f.vm.undoHere.marks.isEmpty())
        } finally {
            f.vm.clearForTest()
        }
    }

    @Test fun rawTerminalTextIsNotAChatSubmission() {
        val f = SuccessiveCardAnswerTest.Fixture("claude", composer)
        try {
            assertTrue(f.vm.undoHere.on)
            f.status(Status.IDLE)
            var pasted = false
            f.vm.pasteTerminalText("p1", f.readTerminal(), "Draft", direct = true) { pasted = true }
            f.drainUntil { pasted }
            assertEquals(listOf("text:Draft"), f.sent)
            assertTrue(f.vm.undoHere.marks.isEmpty())
        } finally {
            f.vm.clearForTest()
        }
    }

    @Test fun onlyTheLocalChatSendMakesACheckpointForTheSamePaneId() = runBlocking {
        val other = server.copy(id = "other", name = "Other")
        val remote = Fake(composer, repo.path)
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        state("servers", listOf(server, other))
        @Suppress("UNCHECKED_CAST")
        val states = field(fleet, "states\$delegate").get(fleet) as MutableState<Map<String, FleetState>>
        states.value = mapOf(other.id to FleetState(other, listOf(pane), null, 0))
        field(fleet, "clients").set(fleet, mutableMapOf(other.id to (remote.ssh to remote.client)))
        field(vm, "fleet").set(vm, fleet)

        val session = AppViewModel.Session(other, pane, Status.IDLE, pinned = false, current = false)
        val target = checkNotNull(vm.bindRemotePrompt(session))
        assertEquals(RelayResult.SENT, vm.sendRemotePrompt(target, "remote message") { true })
        assertTrue(remote.arrived.single().contains("remote message"))
        assertTrue(remote.asked.isEmpty() && fake.asked.isEmpty() && undo.marks.isEmpty())

        sendAndMark()
        assertNotNull(undo.marks.single().id)
        assertEquals(server.id, undo.marks.single().server)
        assertTrue(remote.asked.isEmpty())
    }

    @Test fun nothingIsUndoneUnderAWorkingAgent() {
        sendAndMark()
        File(repo, "a.txt").writeText("two")
        openSheet()
        fake.status = "working"
        tapUndo()
        assertTrue("${sheet.problem}", "started to work" in sheet.problem.orEmpty())
        assertEquals("two", File(repo, "a.txt").readText())
    }

    @Test fun aFolderThatChangedSinceTheSheetIsLeftAlone() {
        sendAndMark()
        File(repo, "a.txt").writeText("two")
        openSheet()
        File(repo, "a.txt").writeText("three!")
        tapUndo()
        assertTrue("${sheet.problem}", "changed since you looked" in sheet.problem.orEmpty())
        assertEquals("three!", File(repo, "a.txt").readText())
    }

    @Test fun aServerThatNeverAnswersDoesNotHoldTheMessage() {
        fake.hangs = true
        sendAndMark()
        assertEquals(1, fake.arrived.size)
        assertNull(undo.marks.single().id)
        assertEquals(UndoHere.LATE, undo.marks.single().why)
    }

    @Test fun aFolderWithoutGitSaysWhy() {
        assertTrue(File(repo, ".git").deleteRecursively())
        sendAndMark()
        assertNull(undo.marks.single().id)
        assertTrue("${undo.marks}", "git" in undo.marks.single().why.orEmpty())
    }

    @Test fun turnedOffItAsksTheServerNothing() {
        undo.change(false)
        send()
        repeat(4) { step() }
        assertTrue(fake.asked.isEmpty() && undo.marks.isEmpty())
        assertFalse("kept for the next start", UndoHere(vm).on)
    }

    @Test fun marksOutliveTheApp() {
        sendAndMark()
        assertEquals(undo.marks, UndoHere(vm).marks)
    }

    private fun git(vararg args: String) {
        val p = ProcessBuilder(listOf("git") + args).directory(repo).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(out, 0, p.waitFor())
    }

    private fun until(what: String, done: () -> Boolean) {
        repeat(200) { if (done()) return; step() }
        error("never: $what; ${undo.marks} ${undo.sheet}")
    }

    private fun step() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(25) }

    private fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field(vm, "$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    /** One Claude pane in [cwd]. The checkpoint program runs for real. */
    private class Fake(private val screen: String, private val cwd: String) : Herdr.Commands {
        val ssh = HerdrSsh("fixture.invalid", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override val connection: Any = Any()
        val arrived = java.util.concurrent.CopyOnWriteArrayList<String>()
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var hangs = false
        @Volatile var status = "idle"
        private val paneJson get() = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"claude","agent_status":"$status","cwd":"$cwd","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String) = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = answer(command)

        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if ("__workcounts__" in command) return ok("""{"ok":true,"busy":{"w1:p1":0}}""")
            if ("checkpoint.py" !in command) return ExecResult(1, "", "not in the fake")
            asked += command
            if (hangs) awaitCancellation()
            // On the calling thread: the app's own time limit runs on the simulated clock, which must not move meanwhile.
            val p = ProcessBuilder("sh", "-c", command).start()
            p.outputStream.use { it.write(input) }
            val out = p.inputStream.bufferedReader().readText()
            val err = p.errorStream.bufferedReader().readText()
            return ExecResult(p.waitFor(), out, err)
        }

        private fun answer(command: String): ExecResult = when {
            "'agent' 'prompt'" in command || "'pane' 'run'" in command -> { arrived += command; ok("") }
            "'pane' 'list'" in command -> ok("{\"result\":{\"panes\":[$paneJson]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}")
            "'pane' 'get'" in command -> ok("{\"result\":{\"pane\":$paneJson}}")
            "'pane' 'read'" in command -> ok(screen)
            else -> ExecResult(1, "", "not in the fake")
        }

        private fun ok(out: String) = ExecResult(0, out, "")
    }
}
