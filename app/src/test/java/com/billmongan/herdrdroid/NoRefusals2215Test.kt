package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.claudeBackgroundShellCountShown
import com.billmongan.herdrdroid.herdr.claudeForegroundCommands
import com.billmongan.herdrdroid.herdr.composerDraftOf
import com.billmongan.herdrdroid.herdr.composerFooterSaysWorking
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.forPhone
import com.billmongan.herdrdroid.herdr.idleForInput
import com.billmongan.herdrdroid.herdr.idleForRelay
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.inputStatus
import com.billmongan.herdrdroid.herdr.sendNowRoute
import com.billmongan.herdrdroid.herdr.SendNowRoute
import com.billmongan.herdrdroid.herdr.withBusy
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 2.2.15 (the user, 2026-12-04: "Background task gets refused too please fix in 2.2.15 no refusals a allowed
 * always fix and proceed"). Captured live from Claude Code 2.1.337 in a throwaway pane: `! sleep 300`, then
 * Ctrl+B moved it to the background. herdr then reports the pane "done" and Claude's footer reads
 * "⏵⏵ auto mode on · 1 shell · ↓ to manage" over an empty composer; the app's work sweep made the pane
 * Working (background busy), and every menu action, the When idle queue and usage commands turned it away.
 */
@RunWith(AndroidJUnit4::class)
class NoRefusals2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture-nr", name = "FixtureNR", host = "127.0.0.1", port = 1, user = "fixnr", herdrPath = "/fixture/herdr")

    @After fun close() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)).readText()
    private val dir = "/screens/claude/captured-2.1.337-bg-shell"
    private val bgWidths = listOf("bg-shell-133.ansi", "bg-shell-66.ansi", "bg-shell-40.ansi")
    private fun claude(status: Status = Status.IDLE, busy: Boolean = false) =
        Pane("w1:p1", "w1:t1", "w1", "claude", status, "", "/fixture", terminalId = "t1", scrollOffset = 0, backgroundBusy = busy)

    // ---- the screen readers on the real captures ----------------------------------------------

    @Test fun theBackgroundShellScreenReadsAsAnIdleEmptyComposerAtEveryWidth() {
        for (f in bgWidths) {
            val screen = res("$dir/$f")
            assertFalse(f, composerFooterSaysWorking(screen))
            assertEquals(f, "", inputLineOf(screen, "claude"))
            assertEquals(f, "", inputLineOf(screen, "claude", menuWrite = true))
            assertNull(f, composerDraftOf(screen, "claude"))
            assertNull(f, detectPrompt(forPhone(screen), false, "claude"))
            assertTrue(f, claudeForegroundCommands(screen).isEmpty())
        }
        // The footer's count shows until the narrowest width cuts "↓ to manage" short.
        assertEquals(1, claudeBackgroundShellCountShown(res("$dir/bg-shell-133.ansi")))
        assertEquals(1, claudeBackgroundShellCountShown(res("$dir/bg-shell-66.ansi")))
    }

    @Test fun theForegroundCommandBeforeCtrlBStillReadsAsWorking() {
        val screen = res("$dir/bang-foreground-133.ansi")
        assertTrue(composerFooterSaysWorking(screen))
        assertEquals(listOf("sleep 300"), claudeForegroundCommands(screen))
    }

    // ---- the status a send is judged by ---------------------------------------------------------

    @Test fun aClaudePaneWithOnlyABackgroundTaskIsIdleForInput() {
        // herdr said done (the capture's pane JSON); the work sweep counted one shell.
        val swept = withBusy(listOf(claude(Status.DONE)), mapOf("w1:p1" to 1)).single()
        assertEquals(Status.WORKING, swept.status)
        assertTrue(swept.backgroundBusy)
        assertEquals(Status.IDLE, inputStatus(swept))
        assertTrue(idleForInput(swept))
        assertTrue(idleForRelay(swept))
        // Send now on a queued message goes the normal way, no Force Send confirmation.
        assertEquals(SendNowRoute.NORMAL, sendNowRoute("claude", inputStatus(swept), res("$dir/bg-shell-133.ansi")))
    }

    @Test fun aRealTurnAndOtherAgentsStillCountAsWorking() {
        assertEquals(Status.WORKING, inputStatus(claude(Status.WORKING)))
        assertFalse(idleForInput(claude(Status.WORKING)))
        assertFalse(idleForInput(claude(Status.NEEDS_YOU)))
        val codex = withBusy(listOf(claude(Status.IDLE).copy(agent = "codex")), mapOf("w1:p1" to 1)).single()
        assertEquals(Status.WORKING, inputStatus(codex))
        assertFalse(idleForInput(codex))
    }

    // ---- menu actions on the background-task pane go now -----------------------------------------

    @Test fun aNewSessionGoesToAClaudePaneWithABackgroundShell() {
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING, busy = true))
        vm.newSession("w1:p1")
        settle(6)
        val w = fake.writes()
        assertEquals(w.toString(), 1, w.size)
        assertTrue(w.single(), "'agent' 'prompt' 'w1:p1' '/clear'" in w.single())
        assertNull(vm.error, vm.error)
    }

    @Test fun aModelCommandGoesToAClaudePaneWithABackgroundShellAtEveryWidth() {
        for (f in bgWidths) {
            val fake = Fake(res("$dir/$f"))
            open(fake, claude(Status.WORKING, busy = true))
            vm.runCommand("w1:p1", "/model")
            settle(6)
            assertTrue("$f ${fake.writes()}", fake.writes().any { "'agent' 'prompt' 'w1:p1' '/model'" in it })
            assertNull(f, vm.error)
        }
    }

    @Test fun aUsageCommandGoesToAClaudePaneWithABackgroundShell() {
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING, busy = true))
        vm.sendMessage(claude(Status.WORKING, busy = true), "/usage")
        settle(8)
        assertTrue(fake.writes().toString(), fake.writes().any { "'agent' 'prompt' 'w1:p1' '/usage'" in it })
        assertFalse(vm.sendNoticeFor("w1:p1").orEmpty(), vm.sendNoticeFor("w1:p1").orEmpty().startsWith("Not sent"))
    }

    // ---- a real hold waits, then goes by itself --------------------------------------------------

    @Test fun aMenuActionOnAWorkingPaneWaitsThenGoesOnceItIsIdle() {
        vm.menuWaitPollMs = 300
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING))
        vm.newSession("w1:p1")
        settle(4)
        assertTrue(fake.writes().toString(), fake.writes().isEmpty())
        assertTrue(vm.menuActionWaiting("w1:p1"))
        assertNull(vm.error, vm.error)
        assertNull("a queued row, no note over the chat", vm.notice)
        assertEquals("Waits because Claude is working.", vm.menuWaitWhy("w1:p1"))
        state(vm, "panes", listOf(claude(Status.IDLE)))
        settle(6)
        assertTrue(fake.writes().toString(), fake.writes().any { "'agent' 'prompt' 'w1:p1' '/clear'" in it })
        assertFalse(vm.menuActionWaiting("w1:p1"))
    }

    /** 2.2.20: like a queued message, it waits on its own server while another one is open. */
    @Test fun aWaitingMenuActionOutlivesALookAtAnotherServer() {
        vm.menuWaitPollMs = 300
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING))
        vm.newSession("w1:p1")
        settle(4)
        state(vm, "current", server.copy(id = "fixture-other"))
        state(vm, "panes", listOf(claude(Status.IDLE)))
        settle(4)
        assertTrue("never on the other server: ${fake.writes()}", fake.writes().isEmpty())
        state(vm, "current", server)
        assertEquals("Start a new session", vm.linkWaitFor("w1:p1"))
        settle(6)
        assertTrue(fake.writes().toString(), fake.writes().any { "'agent' 'prompt' 'w1:p1' '/clear'" in it })
        assertFalse(vm.menuActionWaiting("w1:p1"))
    }

    @Test fun aMenuActionHeldByADraftWaitsThenGoesOnceTheBoxIsEmpty() {
        vm.menuWaitPollMs = 300
        val fake = Fake(res("/screens/claude/captured-2.1.329/composer-titled-list-typed.ansi"))
        open(fake, claude(Status.IDLE))
        vm.setThinking("w1:p1", "high")
        settle(6)
        assertTrue(fake.writes().toString(), fake.writes().isEmpty())
        assertTrue(vm.menuWaitWhy("w1:p1").orEmpty(), vm.menuWaitWhy("w1:p1").orEmpty().contains("text is typed in its input box"))
        assertNull(vm.error, vm.error)
        fake.screen = res("/screens/claude/captured-2.1.329/composer-titled-list-empty.ansi")
        settle(10)
        assertTrue(fake.writes().toString(), fake.writes().any { "/effort high" in it })
    }

    /** 2.2.33: it had a limit of ten minutes; a long turn, a lock or a lost link outlasts that. */
    @Test fun aWaitLastsAsLongAsTheTurn() {
        vm.menuWaitPollMs = 300
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING))
        vm.newSession("w1:p1")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(45))
        settle(4)
        assertTrue(fake.writes().isEmpty())
        assertTrue(vm.menuActionWaiting("w1:p1"))
        assertNull(vm.error, vm.error)
    }

    @Test fun aUsageCommandToAWorkingPaneWaitsThenGoesOnceItIsIdle() {
        vm.menuWaitPollMs = 300
        val fake = Fake(res("$dir/bg-shell-133.ansi"))
        open(fake, claude(Status.WORKING))
        vm.sendMessage(claude(Status.WORKING), "/usage")
        settle(4)
        assertTrue(fake.writes().toString(), fake.writes().none { "/usage" in it })
        assertTrue(vm.sendNoticeFor("w1:p1").orEmpty(), vm.sendNoticeFor("w1:p1").orEmpty().startsWith("Waiting to send /usage"))
        state(vm, "panes", listOf(claude(Status.IDLE)))
        settle(10)
        assertTrue(fake.writes().toString(), fake.writes().any { "'agent' 'prompt' 'w1:p1' '/usage'" in it })
    }

    private fun open(fake: Fake, pane: Pane) {
        field(vm, "herdr").set(vm, fake.client)
        state(vm, "servers", listOf(server))
        state(vm, "current", server)
        state(vm, "link", Link.CONNECTED)
        state(vm, "panes", listOf(pane))
        idle()
    }

    private fun settle(n: Int) {
        repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300)); idle() }
    }

    private fun idle() {
        repeat(8) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    /** One Claude pane on a fake herdr that calls it done (as the live capture did); every read gives [screen]. */
    private class Fake(@Volatile var screen: String) : Herdr.Commands {
        val ssh = HerdrSsh("127.0.0.1", 2, "fake", Credentials(null, null), null, { null })
        val client = Herdr(ssh, "/fixture/herdr", Backend.TUI, null, this)
        override var connection: Any? = Any()
        private val paneJson = """{"pane_id":"w1:p1","workspace_id":"w1","tab_id":"w1:t1","agent":"claude","agent_status":"done","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun writes() = commands.filter { "'agent' 'prompt'" in it || "'send-text'" in it || "'send-keys'" in it || "'send'" in it || "'keys'" in it }

        override suspend fun bulk(command: String): ExecResult = answer(command)
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult = answer(command)

        private fun lines(command: String) = Regex("""'--lines' '(\d+)'""").find(command)?.groupValues?.get(1)?.toInt() ?: 200

        private fun answer(command: String): ExecResult {
            commands += command
            return when {
                "'pane' 'list'" in command -> ok("""{"result":{"panes":[$paneJson]}}
@@herdrdroid-tabs@@
{"result":{"tabs":[{"tab_id":"w1:t1","label":"claude"}]}}""")
                "'pane' 'get' 'w1:p1'" in command -> ok("""{"result":{"pane":$paneJson}}""")
                "'--source' 'recent'" in command -> ok(screen.lines().takeLast(lines(command)).joinToString("\n"))
                "'--source' 'visible'" in command -> ok(screen)
                "'agent' 'prompt'" in command || "'send-text'" in command || "'send'" in command || "'keys'" in command -> ok("")
                "'send-keys'" in command -> ok("")
                else -> ExecResult(1, "", "not in the fake: $command")
            }
        }
        private fun ok(out: String) = ExecResult(0, out, "")
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
