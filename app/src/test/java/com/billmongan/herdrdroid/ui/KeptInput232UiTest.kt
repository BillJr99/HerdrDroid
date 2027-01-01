package com.billmongan.herdrdroid.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.board.BoardCard
import com.billmongan.herdrdroid.board.BoardServer
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.AskPick
import com.billmongan.herdrdroid.questions.AskTerminal
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.ShellAsk
import com.billmongan.herdrdroid.questions.ShellStep
import com.billmongan.herdrdroid.update.UpdatePrompt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.2: a turn of the phone keeps what was half typed, and codes go when sent, on cancel, on app lock and with their
 * server or request. The turn is a saved-state restore, which drops everything that only the composition held.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
class KeptInput232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }
    private fun page(content: @androidx.compose.runtime.Composable () -> Unit) = StateRestorationTester(rule).also { it.setContent { HerdrTheme(dark = false) { content() } } }
    private fun turn(page: StateRestorationTester) { page.emulateSavedInstanceStateRestore(); rule.waitForIdle() }
    private fun ui(block: () -> Unit) { rule.runOnUiThread(block); rule.waitForIdle() }

    // ---- The approval code ----

    /** A request whose server wants a code, with "12" of it typed. */
    private fun AskRig.halfTyped() {
        ui { a.ask("Q-1"); a.decideExit = 5; read(); vm.waiting.batch.choose("list", row("Q-1"), AskPick.YES); idle() }
        ui { vm.waiting.batch.type(a.server.id, "12") }
    }
    private fun AskRig.digits() = vm.waiting.batch.digits(a.server.id)

    @Test fun aTurnKeepsAHalfTypedApprovalCode() = rig {
        halfTyped()
        val page = page { ApprovalForm(vm, "list", vm.waiting.open(), 600.dp) }
        rule.onNodeWithTag("code-field").performScrollTo().performTextInput("3")
        turn(page)
        assertEquals("123", digits())
        val said = rule.onNodeWithTag("code-field").fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        assertTrue("$said", said.single().endsWith("3 of 6 typed"))
    }

    @Test fun doNotSendClearsTheCode() = rig { halfTyped(); ui { vm.waiting.batch.stopCode() }; assertEquals("", digits()) }

    @Test fun theSixthDigitSendsTheCodeAndClearsIt() = rig {
        halfTyped()
        ui { vm.waiting.batch.type(a.server.id, "123456"); idle() }
        assertEquals("", digits())
    }

    @Test fun theAppLockClearsTheCode() = rig { halfTyped(); ui { vm.refreshAppLock(needsUnlock = true) }; assertEquals("", digits()) }

    @Test fun leavingTheServerClearsTheCode() = rig { halfTyped(); ui { vm.disconnect() }; assertEquals("", digits()) }

    @Test fun aChangedRequestClearsTheCode() = rig {
        halfTyped()
        ui { a.ask("Q-1", command = "touch another.txt"); read(); idle() }
        assertEquals("", digits())
    }

    // ---- New session ----

    /** 2.3.5: opened before the server was there, "Create" stayed grey, and a turn of the phone took the name. */
    @Test fun newSessionFindsAServerThatConnectsLaterAndATurnKeepsWhatWasTyped() = rig {
        ui { state("link", com.billmongan.herdrdroid.Link.OFFLINE); seed("away") }
        val page = page { NewSessionDialog(vm, installed = { listOf("claude") }) {} }
        val name = rule.onNode(androidx.compose.ui.test.hasText("Name") and androidx.compose.ui.test.hasSetTextAction())
        name.performTextInput("herbs")
        rule.onNodeWithText("Create").assertIsNotEnabled()
        ui { state("link", com.billmongan.herdrdroid.Link.RECONNECTING) }
        rule.onNodeWithText("Reconnecting to ${a.server.label}…").assertExists()
        rule.onNodeWithTag("server-waits", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("Checking what's installed…").assertDoesNotExist()
        ui { state("link", com.billmongan.herdrdroid.Link.CONNECTED) }
        rule.onNodeWithTag("server-waits", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Create").assertIsEnabled()
        turn(page)
        name.assertTextContains("herbs")
        rule.onNodeWithText("Create").assertIsEnabled()
        // The one that was there first goes: no session starts on another by itself.
        ui { seed(null); state("link", com.billmongan.herdrdroid.Link.OFFLINE) }
        rule.onNodeWithText("Create").assertIsNotEnabled()
    }

    // ---- The code setup ----

    private fun AskRig.setup() {
        ui { vm.waiting.code.refresh(a.server.id); idle() }
        ui { vm.waiting.code.begin(a.server); idle() }
        ui { vm.waiting.code.create(); idle() }
        assertEquals(com.billmongan.herdrdroid.questions.CodeStep.KEY, vm.waiting.code.setup?.step)
    }

    @Test fun aTurnKeepsAHalfTypedSetupCodeAndCancelClearsIt() = rig {
        setup()
        val page = page { ApprovalCodeSettings(vm) }
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput("12")
        turn(page)
        rule.onNodeWithTag("code-setup-field").assertTextContains("12")
        rule.onNodeWithTag("code-stop").performClick()
        rule.waitForIdle()
        assertEquals("", vm.waiting.code.typed)
    }

    @Test fun theSetupCodeGoesWhenSent() = rig {
        setup()
        page { ApprovalCodeSettings(vm) }
        rule.onNodeWithTag("code-setup-field").performScrollTo().performTextInput(a.codeTool.codeOf("s1"))
        rule.onNodeWithTag("code-confirm").performClick()
        rule.waitForIdle()
        assertEquals("", vm.waiting.code.typed)
    }

    @Test fun theSetupCodeGoesOnAppLockAndWithTheServer() = rig {
        setup()
        ui { vm.waiting.code.typed = "12"; vm.refreshAppLock(needsUnlock = true) }
        assertEquals("", vm.waiting.code.typed)
        ui { vm.waiting.code.typed = "12"; vm.disconnect() }
        assertEquals("", vm.waiting.code.typed)
    }

    // ---- Run as me ----

    private fun ask() = ShellAsk(
        BangCard("s", Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work/app"), BangCommands.find("`! make`").single(), 1),
        "Demo", "dev", "/home/dev/bin/user-totp", listOf(ShellStep(0, "make")), null, emptyList())

    @Test fun aTurnKeepsAHalfTypedRunAsMeCodeAndCancelClearsIt() = rig {
        ui { vm.bangCards.shellAsk = ask() }
        val page = page { vm.bangCards.shellAsk?.let { ShellConfirm(it, {}, { vm.bangCards.shellAsk = null }, vm.bangCards.shellCode) } }
        rule.onNodeWithTag("shell-code").performScrollTo().performTextInput("12")
        turn(page)
        rule.onNodeWithTag("shell-code").assertTextContains("12")
        rule.onNodeWithTag("shell-cancel").performClick()
        rule.waitForIdle()
        assertEquals("", vm.bangCards.shellCode.value)
    }

    @Test fun theRunAsMeCodeGoesWhenSentAndWithAnotherForm() = rig {
        ui { vm.bangCards.shellAsk = ask() }
        var sent = ""
        page { vm.bangCards.shellAsk?.let { ShellConfirm(it, { c -> sent = c }, {}, vm.bangCards.shellCode) } }
        rule.onNodeWithTag("shell-code").performScrollTo().performTextInput("123456")
        rule.onNodeWithTag("shell-run").performClick()
        rule.waitForIdle()
        assertEquals("123456" to "", sent to vm.bangCards.shellCode.value)
        ui { vm.bangCards.shellCode.value = "12"; vm.bangCards.shellAsk = ask() }
        assertEquals("", vm.bangCards.shellCode.value)
    }

    @Test fun theRunAsMeCodeGoesOnAppLockAndWithTheServer() = rig {
        ui { vm.bangCards.shellAsk = ask(); vm.bangCards.shellCode.value = "12"; vm.refreshAppLock(needsUnlock = true) }
        assertEquals("", vm.bangCards.shellCode.value)
        ui { vm.bangCards.shellCode.value = "12"; vm.disconnect() }
        assertEquals("", vm.bangCards.shellCode.value)
    }

    // ---- The approval terminal ----

    private fun AskRig.terminal(): AskTerminal {
        a.terminalExit = 1
        ui { a.ask("Q-1"); read(); vm.waiting.chat.openTerminal(row("Q-1")); idle() }
        return checkNotNull(vm.waiting.chat.terminal)
    }

    @Test fun aTurnKeepsTheUnsentLineAndSendClearsIt() = rig {
        val t = AskTerminal(request()).apply { text = "Custom prompt: " }
        val sent = mutableListOf<String>()
        val page = page { AskTerminalDialog(t, "Demo", { word -> t.send(word) { sent += it } }, {}) }
        rule.onNodeWithTag("queue-terminal-line").performTextInput("yes")
        turn(page)
        rule.onNodeWithTag("queue-terminal-line").assertTextContains("yes")
        rule.onNodeWithTag("queue-terminal-send").performClick()
        rule.waitForIdle()
        assertEquals(listOf("yes") to "", sent to t.line)
    }

    private fun AskRig.request(): com.billmongan.herdrdroid.questions.AskRow {
        ui { a.ask("Q-1"); read() }
        return row("Q-1")
    }

    @Test fun turningKeepsTheCodeStepButLeavingClearsTheDigits() = rig {
        a.terminalAsksCode = true
        val t = terminal()
        val page = page { AskTerminalHost(vm) }
        rule.onNodeWithTag("queue-terminal-approve").performClick()
        ui { idle() }
        rule.onNodeWithTag("queue-terminal-code").performTextInput("12")
        turn(page)
        rule.onNodeWithTag("queue-terminal-confirm").assertIsNotEnabled()
        assertEquals("12", t.line)
        ui { vm.onBackground() }
        assertEquals("", t.line)
        ui { vm.waiting.chat.closeTerminal(); idle() }
        assertEquals(listOf("yes"), a.typedLines)
    }

    @Test fun theUnsentLineGoesOnCloseOnAppLockAndWithTheServer() = rig {
        var t = terminal()
        ui { t.line = "12"; vm.waiting.chat.closeTerminal() }
        assertEquals("", t.line)
        t = terminal()
        ui { t.line = "12"; vm.refreshAppLock(needsUnlock = true) }
        assertEquals("", t.line)
        ui { t.line = "12"; vm.disconnect() }
        assertEquals("", t.line)
    }

    @Test fun backClosesTheTerminalAndNewLinesLeaveAReaderWhereTheyAre() = rig {
        val t = AskTerminal(request()).apply { text = (1..200).joinToString("\n") { "line $it" } }
        var closed = 0
        page { AskTerminalDialog(t, "Demo", {}, { closed++ }) }
        fun at() = rule.onNodeWithTag("queue-terminal-text").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].let { it.value() to it.maxValue() }
        rule.waitForIdle()
        assertEquals("opens at the end", at().second, at().first)
        ui { t.text += "\nmore" }
        assertEquals("follows at the end", at().second, at().first)
        rule.onNodeWithTag("queue-terminal-text").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
        rule.waitForIdle()
        ui { t.text += "\nand more" }
        assertEquals(0f, at().first)
        rule.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(1, closed)
    }

    // ---- The board note ----

    @Test fun aTurnKeepsABoardNoteAndCancelDropsIt() {
        val card = BoardCard(JSONObject().put("id", "a").put("title", "Alpha").put("status", "doing").put("rev", "a".repeat(40)).put("incarnation", "i1"))
        val page = page {
            BoardScreen(servers = listOf(BoardSource("one", "First")), state = mapOf("one" to BoardServer("store", loaded = true, cards = mapOf("a" to card))),
                onMenu = {}, onBack = {}, onRefresh = {}, onDetail = { _, _ -> null }, onCreate = { _, _ -> }, onEdit = { _, _, _ -> },
                onNote = { _, _, _ -> }, onResolve = { _, _, _ -> }, initialCard = "one" to "a")
        }
        rule.onNodeWithText("Add note").performScrollTo().performClick()
        rule.onNodeWithText("Note").performTextInput("half a note")
        turn(page)
        rule.onNodeWithText("half a note").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Add note").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("half a note").assertDoesNotExist()
    }

    // ---- A failed update ----

    @Test fun aFailedUpdateIsANoteAndNoDialog() = rig {
        ui { vm.updates.installResult(android.content.pm.PackageInstaller.STATUS_FAILURE, "no room") }
        val said = mutableListOf<String>()
        page { UpdatePrompt(vm.updates) { said += it } }
        rule.waitForIdle()
        assertEquals(listOf("Update not installed. The update wasn't installed: no room"), said)
        assertNull(vm.updates.dialog)
        rule.onNodeWithText("OK").assertDoesNotExist()
    }
}
