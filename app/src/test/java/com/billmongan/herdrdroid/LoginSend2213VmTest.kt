package com.billmongan.herdrdroid

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.DeliveryUncertain
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.LoginFlow
import com.billmongan.herdrdroid.herdr.LoginPrompt
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.detectLogin
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * 2.2.13: the sign-in card's sends. The pasted code goes to the shown pane only, with Enter, through the guarded
 * terminal path; nothing is typed when the screen no longer shows that sign-in; and the code is never logged.
 */
@RunWith(RobolectricTestRunner::class)
class LoginSend2213VmTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private val golden = File(javaClass.classLoader!!.getResource("golden")!!.toURI())
    private fun fixture(name: String) = File(golden, name).readText()
    private val code = "pasted-CODE_1234#secret-marker"

    private fun fixture(agent: String, screen: String, block: Fixture.() -> Unit) {
        DiagLog.clear()
        val f = Fixture(agent, screen)
        try { f.block() } finally {
            f.vm.clearForTest()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun theCodeIsTypedWithEnterIntoOnlyTheShownPane() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        val result = send(Herdr.LoginAction.CODE, code)
        assertEquals(AppViewModel.LoginResult.SENT, result)
        val sent = writes()
        assertEquals(1, sent.size)
        assertTrue(sent.single(), sent.single().contains("'pane' 'run' 'p1' '$code'"))
        assertFalse(sent.single().contains("'p2'"))
        // The occupant and the exact screen are checked in the same command, before anything is typed.
        assertTrue(sent.single().indexOf("&& echo") < sent.single().indexOf("'pane' 'run'"))
        // Reads never carry the code.
        assertTrue(commands.filterNot { it in sent }.none { it.contains(code) })
        assertNothingLogged()
    }

    @Test fun theCodeIsTrimmedButNeverSplitOrKeptAsTwoCommands() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, "one two"))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, "one\ntwo"))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, "  "))
        assertTrue(writes().isEmpty())
        assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CODE, "  $code  "))
        assertTrue(writes().single().contains("'run' 'p1' '$code'"))
    }

    @Test fun nothingIsTypedWhenTheScreenNoLongerShowsTheSignIn() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        val shown = checkNotNull(detectLogin("pi", viewport))
        viewport = "● All set. Back to the chat.\n❯ "
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, code, shown))
        assertTrue(writes().isEmpty())
        assertNothingLogged()
    }

    @Test fun aDeviceCodeFlowTakesNoPastedCode() = fixture("codex", fixture("codex/login-device-code.screen.txt")) {
        assertEquals(LoginFlow.DEVICE_CODE, shown().flow)
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, code))
        assertTrue(writes().isEmpty())
    }

    @Test fun cancelPressesTheHarnessesOwnKeyOnly() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CANCEL, null))
        val write = writes().single()
        assertTrue(write, write.contains("'pane' 'send-keys' 'p1' 'esc'"))
        assertFalse(write.contains("'pane' 'run'"))
    }

    @Test fun signedOutRunsTheLoginCommandOnlyOnTheSignedOutMessage() = fixture("claude", fixture("claude/login-signed-out.screen.txt")) {
        assertEquals(LoginFlow.SIGNED_OUT, shown().flow)
        assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.COMMAND, null))
        assertTrue(writes().single().contains("'pane' 'run' 'p1' '/login'"))
    }

    @Test fun aCodeIsNotAcceptedByTheSignedOutScreenAndCommandNotByAPasteScreen() {
        fixture("claude", fixture("claude/login-signed-out.screen.txt")) {
            assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, code))
            assertTrue(writes().isEmpty())
        }
        fixture("claude", fixture("claude/login-paste-back.screen.txt")) {
            assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.COMMAND, null))
            assertTrue(writes().isEmpty())
        }
    }

    @Test fun anUncertainSendIsReportedWithoutTheCodeAndAWrongPaneIsRefused() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        val results = mutableListOf<AppViewModel.LoginResult>()
        vm.runLoginAction(pane.id, Herdr.LoginAction.CODE, shown(), code, results::add) { _, _, _ -> throw DeliveryUncertain("may have gone") }
        assertEquals(listOf(AppViewModel.LoginResult.MAYBE_SENT), results)
        vm.runLoginAction("other", Herdr.LoginAction.CODE, shown(), code, results::add) { _, _, _ -> error("wrong pane reached submit") }
        assertEquals(AppViewModel.LoginResult.NOT_SENT, results.last())
        assertNothingLogged()
    }

    @Test fun theSendLosesPermissionWhenThePaneChangesOwner() = fixture("pi", fixture("pi/login-paste-back.screen.txt")) {
        var results = emptyList<AppViewModel.LoginResult>()
        vm.runLoginAction(pane.id, Herdr.LoginAction.CODE, shown(), code, { results = results + it }) { _, text, allowed ->
            assertEquals(code, text)
            assertTrue(allowed())
            replaceOccupant()
            assertFalse(allowed())
            false
        }
        assertEquals(listOf(AppViewModel.LoginResult.NOT_SENT), results)
    }

    // Finding 2: the card made for an older authorization cannot send once a replacement is on screen.
    @Test fun anOlderPasteBackAuthorizationCannotSendAfterAReplacementAppears() = fixture("claude", fixture("claude/login-paste-back.screen.txt")) {
        val old = shown()
        viewport = viewport.replace("authorize?q=PLACEHOLDER", "authorize?q=PLACEHOLDER2")
        val replacement = shown()
        assertFalse(old.sameAs(replacement))
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CODE, code, old))
        assertTrue(writes().isEmpty())
        // The current card still can.
        assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CODE, code, replacement))
        assertEquals(1, writes().size)
        assertNothingLogged()
    }

    // Finding 3: the key follows the screen.
    @Test fun standaloneCodexCancelsWithCtrlCAndTheAppScreenWithEsc() {
        val standalone = fixture("codex/login-device-code.screen.txt")
        fixture("codex", standalone) {
            assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CANCEL, null))
            assertTrue(writes().single(), writes().single().contains("'pane' 'send-keys' 'p1' 'C-c'"))
        }
        // The launcher scrolled off the viewport: still the standalone screen, still Ctrl+C.
        fixture("codex", standalone.lines().drop(1).joinToString("\n")) {
            assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CANCEL, null))
            assertTrue(writes().single(), writes().single().contains("'pane' 'send-keys' 'p1' 'C-c'"))
        }
        // The app's own sign-in screen shows its Esc hint.
        fixture("codex", fixture("codex/login-browser.screen.txt")) {
            assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.CANCEL, null))
            assertTrue(writes().single(), writes().single().contains("'pane' 'send-keys' 'p1' 'esc'"))
        }
        // Evidence for neither: no Cancel is offered and nothing is sent.
        fixture("codex", "Sign in:\n\n1. Open this link in your browser and sign in to your account\n   https://auth.openai.com/codex/device\n\n2. Enter this one-time code\n   ABCD-12345\n") {
            assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CANCEL, null))
            assertTrue(writes().isEmpty())
        }
    }

    @Test fun nothingIsSentToCancelAScreenWithNoVerifiedKey() = fixture("agy", fixture("agy/login-paste-back.screen.txt")) {
        assertEquals(null, shown().cancelKey)
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CANCEL, null))
        assertTrue(writes().isEmpty())
    }

    // Finding 1: quit Codex first, then the device sign-in at the shell.
    @Test fun refreshFailureQuitsCodexThenRunsTheDeviceSignInAtTheShell() {
        fixture("codex", fixture("codex/login-token-expired.screen.txt")) {
            assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.COMMAND, null))
            assertTrue(writes().single(), writes().single().contains("'pane' 'run' 'p1' '/quit'"))
            assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.CANCEL, null))
        }
        fixture("codex", fixture("codex/login-token-expired-shell.screen.txt")) {
            assertEquals(AppViewModel.LoginResult.SENT, send(Herdr.LoginAction.COMMAND, null))
            assertTrue(writes().single(), writes().single().contains("'pane' 'run' 'p1' 'codex login --device-auth'"))
        }
    }

    @Test fun theQuitCommandIsNotSentOnceTheShellIsShowing() = fixture("codex", fixture("codex/login-token-expired.screen.txt")) {
        val atCodex = shown()
        viewport = fixture("codex/login-token-expired-shell.screen.txt")
        assertEquals(AppViewModel.LoginResult.NOT_SENT, send(Herdr.LoginAction.COMMAND, null, atCodex))
        assertTrue(writes().isEmpty())
    }

    private class Fixture(val agent: String, screen: String) : Herdr.Commands {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        private val server = Server(id = "source", name = "Board source", host = "example.invalid", port = 1,
            user = "reader", herdrPath = "herdr")
        private val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        override val connection = Any()
        private val client = Herdr(ssh, server.herdrPath, Backend.TUI, null, this)
        var pane = Pane("p1", "tab", "w1", agent, Status.IDLE, "", ".", scrollOffset = 0, terminalId = "terminal-1")
            private set
        var viewport: String = screen
        val commands = mutableListOf<String>()

        init {
            field("herdr").set(vm, client)
            state("current", server)
            state("link", Link.CONNECTED)
            state("panes", listOf(pane))
            vm.screen = Screen.Agent(pane.id)
        }

        fun shown(): LoginPrompt = checkNotNull(detectLogin(agent, viewport)) { "fixture shows no sign-in" }

        fun writes() = commands.filter { it.contains("'pane' 'run'") || it.contains("'pane' 'send-keys'") }

        fun send(action: Herdr.LoginAction, text: String?, shown: LoginPrompt = shown()): AppViewModel.LoginResult {
            var result: AppViewModel.LoginResult? = null
            vm.runLoginAction(pane.id, action, shown, text) { result = it }
            repeat(50) { if (result == null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) } }
            return checkNotNull(result) { "no result" }
        }

        fun replaceOccupant() {
            pane = pane.copy(terminalId = "terminal-2")
            state("panes", listOf(pane))
        }

        override suspend fun bulk(command: String): ExecResult = error("Unexpected command")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            val data = when {
                "'pane' 'get'" in command -> """{"result":{"pane":{"pane_id":"${pane.id}","workspace_id":"w1",
                    "tab_id":"tab","agent":"${pane.agent}","agent_status":"idle","cwd":".","terminal_id":"${pane.terminalId}",
                    "scroll":{"offset_from_bottom":0}}}}"""
                "'pane' 'read'" in command -> viewport
                "'pane' 'run'" in command || "'pane' 'send-keys'" in command -> ""
                else -> error("Unexpected command: $command")
            }
            return ExecResult(0, data, "")
        }

        private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        private fun state(name: String, value: Any) {
            (field("${name}\$delegate").get(vm) as MutableState<Any>).value = value
        }
    }

    private fun Fixture.assertNothingLogged() {
        assertFalse("the log holds the code", DiagLog.text().contains(code))
        assertFalse("the log holds a sign-in link", DiagLog.text().contains("claude.ai/oauth"))
        assertNotNull(vm)
    }
}
