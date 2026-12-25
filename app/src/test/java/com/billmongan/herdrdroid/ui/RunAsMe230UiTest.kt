package com.billmongan.herdrdroid.ui

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.BangCommands
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SHELL_APPROVAL
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.questions.AsMe
import com.billmongan.herdrdroid.questions.BangCard
import com.billmongan.herdrdroid.questions.BangRun
import com.billmongan.herdrdroid.questions.BangState
import com.billmongan.herdrdroid.questions.ShellAsk
import com.billmongan.herdrdroid.questions.ShellPart
import com.billmongan.herdrdroid.questions.ShellRun
import com.billmongan.herdrdroid.questions.ShellStep
import com.billmongan.herdrdroid.questions.oddNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.0: the "Run as me" button, its form, its results and its setting, as they are drawn and tapped. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
class RunAsMe230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun card(command: String = "make test") =
        BangCard("s", Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/work/app"), BangCommands.find("`! $command`").single(), 1)
    private fun ask(vararg commands: String, note: String? = null) = ShellAsk(card(), "Demo", "dev", "/home/dev/bin/user-totp",
        commands.mapIndexed { i, c -> ShellStep(i, c) }, note, commands.flatMap(::oddNames))
    private fun secure() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    @Test fun theFormShowsAllOfItAndSendsOnlyAWholeCodeOnce() {
        val long = "cat <<'END'\n" + (1..200).joinToString("\n") { "line $it" } + "\nEND"
        val codes = mutableListOf<String>()
        var shown by mutableStateOf<ShellAsk?>(ask(long))
        rule.setContent { shown?.let { ShellConfirm(it, { c -> codes += c }, { shown = null }) } }
        rule.onNodeWithTag("shell-command").assertTextEquals(long)
        rule.onNodeWithTag("shell-where").assertTextEquals("Server Demo · login dev · folder /work/app")
        rule.onNodeWithTag("shell-by").assertTextContains("Claude proposed this, not you.", substring = true)
        assertTrue("no screenshot", secure())
        rule.onNodeWithTag("shell-run").assertIsNotEnabled()
        rule.onNodeWithTag("shell-code").performScrollTo().performTextInput("48 291")
        rule.onNodeWithTag("shell-run").assertIsNotEnabled()
        rule.onNodeWithTag("shell-code").performTextInput("5")
        assertEquals("the sixth digit sends nothing by itself", emptyList<String>(), codes)
        rule.onNodeWithTag("shell-run").assertIsEnabled().performClick()
        rule.onNodeWithTag("shell-run").assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf("482915"), codes)
        rule.onNodeWithTag("shell-cancel").performClick()
        rule.waitForIdle()
        assertFalse(secure())
    }

    @Test fun severalStandOneBelowTheOther() {
        rule.setContent { ShellConfirm(ask("make", "make test", "ls"), {}, {}) }
        for ((i, c) in listOf("make", "make test", "ls").withIndex()) rule.onAllNodesWithTag("shell-command")[i].assertTextEquals(c)
        rule.onAllNodesWithTag("shell-code").fetchSemanticsNodes().let { assertEquals("one code", 1, it.size) }
    }

    @Test fun aHiddenCharacterIsMarkedAndNamedAndThereIsNoPlaceForACode() {
        rule.setContent { ShellConfirm(ask("echo a\u202eb"), {}, {}) }
        rule.onNodeWithTag("shell-command").assertTextEquals("echo a\u2039U+202E\u203Ab")
        rule.onNodeWithTag("shell-odd").assertTextContains("U+202E right-to-left override", substring = true)
        rule.onNodeWithTag("shell-code").assertDoesNotExist()
        rule.onNodeWithTag("shell-run").assertDoesNotExist()
    }

    @Test fun theCardOffersItOnlyWhereItIsTurnedOn() {
        var on by mutableStateOf(AsMe.OFF)
        val taps = mutableListOf<String>()
        rule.setContent { BangCommandCard(card(), BangRun(BangState.READY), {}, {}, {}, asMe = on, onShell = { taps += "form" }, onSetUp = { taps += "settings" }) }
        rule.onNodeWithTag("bang-shell").assertDoesNotExist()
        rule.onNodeWithTag("bang-shell-setup").assertDoesNotExist()
        rule.runOnIdle { on = AsMe.NEEDS_TOOL }
        rest()
        rule.onNodeWithTag("bang-shell").assertDoesNotExist()
        rule.onNodeWithText("Needs the code tool").performClick()
        for ((state, words) in listOf(AsMe.NEEDS_CODE to "Set up your code", AsMe.OLD_TOOL to "Update the code tool", AsMe.REFUSED to "The server does not take this login for it")) {
            rule.runOnIdle { on = state }
            rest()
            rule.onNodeWithText(words).assertExists()
            rule.onNodeWithText("Needs the code tool").assertDoesNotExist()
        }
        rule.runOnIdle { on = AsMe.READY }
        rest()
        rule.onNodeWithText("Run as me").performClick()
        rule.waitForIdle()
        assertEquals(listOf("settings", "form"), taps)
    }
    private fun rest() { rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle() }

    @Test fun aRefusedApprovalCommandLeadsToItsOwnForm() {
        var opened = 0
        rule.setContent { BangCommandCard(card(), BangRun(BangState.READY), {}, {}, {}, asMe = AsMe.READY, shell = ShellRun(false, SHELL_APPROVAL), onQueue = { opened++ }) }
        rest()
        rule.onNodeWithTag("shell-queue").performClick()
        rule.waitForIdle()
        assertEquals(1, opened)
    }

    @Test fun eachResultIsOnTheCardAndALongOneOnAPage() {
        var stopped = 0
        var shell by mutableStateOf(ShellRun(true, "Command 2 of 2 is running as you…", listOf(ShellPart(0, "make", "exit code 0", "built\n"),
            ShellPart(1, "make test", "running", (1..300).joinToString("\n") { "row $it" })), stop = { stopped++ }))
        rule.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { BangCommandCard(card(), BangRun(BangState.READY), {}, {}, {}, asMe = AsMe.READY, shell = shell) } }
        rest()
        rule.onNodeWithTag("bang-run").assertIsNotEnabled()
        rule.onAllNodesWithTag("shell-part")[0].assertTextEquals("1. make: exit code 0")
        rule.onAllNodesWithTag("shell-output")[1].assertTextEquals((289..300).joinToString("\n") { "row $it" })
        rule.onNodeWithTag("shell-stop").performScrollTo().performClick()
        assertEquals(1, stopped)
        rule.onNodeWithTag("shell-all").performScrollTo().performClick()
        rule.onNodeWithTag("shell-page").assertExists()
        rule.onNodeWithText("row 1").assertExists()
        rule.onNodeWithTag("shell-page-close").performClick()
        rule.onNodeWithTag("shell-page").assertDoesNotExist()
        rule.runOnIdle { shell = shell.copy(running = false, terminal = true) }
        rest()
        rule.onNodeWithTag("shell-stop").assertDoesNotExist()
        rule.onNodeWithTag("shell-terminal").assertExists()
    }

    @Test fun theSwitchIsOffAtFirstAndIsPerServer() {
        val rig = AskRig()
        try {
            rule.setContent { HerdrTheme(dark = false) { Column(Modifier.verticalScroll(rememberScrollState())) { ApprovalCodeSettings(rig.vm) } } }
            fun own(tag: String) = rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("approval-code-fixture-a")))
            own("run-as-me-switch").performScrollTo().assertIsOff().performClick()
            own("run-as-me-switch").assertIsOn()
            assertEquals(setOf(rig.a.server.id), rig.vm.runAsMeServers)
            own("run-as-me-needs").assertExists()
        } finally { rule.runOnUiThread { rig.close() } }
    }
}
