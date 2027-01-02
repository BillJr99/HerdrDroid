package com.billmongan.herdrdroid.ui

import android.graphics.BitmapFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.questions.ASK_CHANGED
import com.billmongan.herdrdroid.questions.AUTH_PROMPT
import com.billmongan.herdrdroid.questions.AskRow
import com.billmongan.herdrdroid.questions.AskTerminal
import com.billmongan.herdrdroid.questions.QUEUE_TOOL
import com.billmongan.herdrdroid.questions.terminalRequest
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.3.9 (hd239-terminal-buttons): Approve and Deny buttons under the approval queue terminal once
 * the whole request and the tool's own yes/no prompt line are on screen. Made-up text only.
 * 2.3.24 (hd-orange-code-card): the same window is the orange approval card of the six-digit code,
 * with its own title on every page.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h800dp-xhdpi")
class AskTerminalButtons239UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val promptLine = "Type yes to approve it, or no to deny it, and send: "

    private fun rig(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try { rig.test() } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun ui(block: () -> Unit) {
        rule.runOnUiThread(block)
        rule.waitForIdle()
    }

    private fun AskRig.maskedRow(id: String = "Q-1"): AskRow {
        rule.runOnUiThread {
            a.ask(id, command = "demo-cli --token=[masked]")
            a.items.getValue(id).put("masked", true)
            read()
        }
        return row(id)
    }

    private fun AskRig.openHost(scale: Float = 1f, dark: Boolean = false) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                HerdrTheme(dark = dark) { AskTerminalHost(vm) }
            }
        }
        rule.waitForIdle()
    }

    /** The whole screen as drawn, so a colour can be looked for anywhere in it. */
    private fun screen(name: String): IntArray {
        val path = "build/reports/tests/orange-terminal/$name.png"
        rule.waitForIdle()
        captureScreenRoboImage(path, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        val bitmap = checkNotNull(BitmapFactory.decodeFile(path)) { path }
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
    }

    private fun orange(pixels: IntArray): Int = pixels.count { it == Palette.Orange.toArgb() }

    @Test fun promptAbsentShowsNoButtons() = rig {
        val t = AskTerminal(maskedRow())
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(t, "Demo", {}, {}) } }
        rule.waitForIdle()

        // Empty output while opening.
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()

        // Partial request with no prompt line yet.
        ui { t.text = "Request Q-1\nCommand: demo-cli --token=real\n" }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()

        // Prompt text quoted inside the command, followed by more request lines.
        ui { t.text = "Request Q-1\nCommand: echo '$promptLine'\nFolder: /work\n" }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()

        // Bare prompt line with no request shown before it.
        ui { t.text = "\n$promptLine" }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
    }

    @Test fun promptPresentShowsApproveAndDenyAndSendsOnceIntoSameTerminal() = rig {
        val r1 = maskedRow("Q-1")
        openHost()
        ui { vm.waiting.chat.openTerminal(r1); idle() }

        val approve = rule.onNodeWithTag("queue-terminal-approve")
        val deny = rule.onNodeWithTag("queue-terminal-deny")
        approve.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        deny.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        // The screen keeps the short lines; the long explanation stays spoken.
        rule.onNodeWithText("It may run this once").assertIsDisplayed()
        rule.onNodeWithText("It is not run").assertIsDisplayed()
        // TalkBack descriptions explain the action.
        val approveDesc = approve.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
        val denyDesc = deny.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
        assertTrue("Approve contentDescription: $approveDesc", "Approve" in approveDesc && "yes" in approveDesc.lowercase()
            && "Types yes and sends it to the terminal" in approveDesc)
        assertTrue("Deny contentDescription: $denyDesc", "Deny" in denyDesc && "no" in denyDesc.lowercase()
            && "Types no and sends it to the terminal" in denyDesc)
        rule.onNodeWithTag("queue-terminal-line").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-send").assertDoesNotExist()

        approve.performClick()
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes"), a.typedLines)
        assertEquals("never falls back to queue decide", emptyList<List<String>>(), a.decided)

        // Deny path on a second request sends "no" into its own terminal.
        val r2 = maskedRow("Q-2")
        ui { vm.waiting.chat.openTerminal(r2); idle() }
        rule.onNodeWithTag("queue-terminal-deny").assertIsDisplayed().performClick()
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes", "no"), a.typedLines)
        assertEquals("never falls back to queue decide", emptyList<List<String>>(), a.decided)
    }

    @Test fun answeredViaButtonHidesButtons() = rig {
        val t = AskTerminal(maskedRow()).apply { text = "Request Q-1\n\n$promptLine" }
        val sent = mutableListOf<String>()
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(t, "Demo", { word -> t.send(word) { sent += it } }, {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(listOf("yes"), sent)
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
    }

    @Test fun onlyTheCompleteOrderedFooterDisappears() {
        val short = QUEUE_TOOL.removePrefix("user-")
        for (tool in listOf(QUEUE_TOOL, short, "demo-team-$short")) {
            val yes = "  yes: $tool decide Q-1 approve --digest 0123456789abcdef"
            val no = "  no:  $tool decide Q-1 deny --digest 0123456789abcdef"
            val footer = listOf(
                yes, no,
                "  A secret is masked in it: yes only in a terminal (an ssh login outside herdr and tmux), no from anywhere.",
                "",
                "To answer, with the code from your authenticator:",
                "  $tool answer CODE yes 1",
                "In a chat put ! in front, and send it when the agent is idle, because a code is good for about a minute.",
            ).joinToString("\n")
            val command = "Request Q-1\nCommand:\n" + footer.prependIndent("    ")
            val request = "$command\n  in /some/folder\n  the approval ends when one of these changes:\n    example.txt"
            val shown = "$request\n$footer\n\n$promptLine"
            assertEquals(request, terminalRequest(shown))
            assertEquals("$request\nOther prompt:", terminalRequest(shown + "\nOther prompt: "))
            assertEquals(command, terminalRequest("$command\n\n$promptLine"))
            val withoutCode = footer.substringBefore("\n\n")
            assertEquals(request, terminalRequest("$request\n$withoutCode\n\n$promptLine"))
            val imitations = listOf(
                footer.replace("$yes\n$no", "$no\n$yes"),
                footer.replace(no, no.replace("Q-1", "Q-2")),
                footer.replace(no, no.replace("abcdef", "abcdee")),
                footer.replace(yes, "  $yes"),
                footer.prependIndent("    "),
                "$footer\nKeep this line",
                footer.replace("$tool answer", "unrelated answer"),
            )
            for (other in imitations) {
                assertEquals("$request\n$other", terminalRequest("$request\n$other\n\n$promptLine"))
            }
            // The server numbers every request and only upwards: the answer names that same number.
            for (n in listOf(1, 27, 214)) {
                val footerN = footer.replace("$tool answer CODE yes 1", "$tool answer CODE yes $n")
                val commandN = "[$n]  Q-1\nCommand:\n" + footerN.prependIndent("    ")
                val requestN = "$commandN\n  in /some/folder"
                val shownN = "$requestN\n$footerN\n\n$promptLine"
                val kept = terminalRequest(shownN)
                assertEquals(requestN, kept)
                assertTrue("the numbered first line stays: $kept", kept.startsWith("[$n]  Q-1"))
            }
            for (answer in listOf("yes 27 no 28", "yes x")) {
                val other = footer.replace("$tool answer CODE yes 1", "$tool answer CODE $answer")
                assertEquals("$request\n$other", terminalRequest("$request\n$other\n\n$promptLine"))
            }
        }
    }

    @Test fun wrongCodeStartsFreshWithoutReusingIt() = rig {
        val r = maskedRow()
        a.terminalAsksCode = true
        a.terminalExit = 7
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("queue-terminal-deny").performClick()
        ui { idle() }
        rule.onNodeWithTag("queue-terminal-confirm").assertTextEquals("Deny")
        rule.onNodeWithTag("queue-terminal-code").performTextInput("123456")
        rule.onNodeWithTag("queue-terminal-confirm").performClick()
        ui { idle() }
        rule.onNodeWithTag("queue-terminal-error").assertTextEquals("Nothing was approved. The code was wrong, expired or already used. Try again with a new code.")
        rule.onNodeWithTag("queue-terminal-retry").performClick()
        ui { idle() }
        assertEquals(2, a.terminals.size)
        assertEquals(a.terminals.first(), a.terminals.last())
        assertEquals(listOf("no", "123456"), a.typedLines)
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()
    }

    @Test fun closedTerminalHidesButtonsAndSendsNothing() = rig {
        val r = maskedRow()
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        val t = checkNotNull(vm.waiting.chat.terminal)
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()

        // Ended terminal process.
        ui { t.running = false }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()

        // Reopen and close explicitly.
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()
        ui { vm.waiting.chat.closeTerminal(); idle() }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
        assertEquals(emptyList<String>(), a.typedLines)
    }

    @Test fun lockedAppHidesButtonsAndRefusesSend() = rig {
        val r = maskedRow()
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()

        ui { vm.refreshAppLock(needsUnlock = true) }
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
        assertEquals(emptyList<String>(), a.typedLines)
    }

    @Test fun linkLostHidesButtonsAndRefusesSend() = rig {
        val r = maskedRow()
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()

        ui { vm.disconnect() }
        rule.onNodeWithTag("queue-terminal-retry").assertExists()
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
        assertEquals(emptyList<String>(), a.typedLines)
    }

    @Test fun doubleTapSendsStrictlyOnce() = rig {
        val r = maskedRow()
        a.terminalAsksCode = true
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }

        // Invoke both click handlers synchronously before recomposition removes the buttons.
        val approveClick = checkNotNull(rule.onNodeWithTag("queue-terminal-approve")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val denyClick = checkNotNull(rule.onNodeWithTag("queue-terminal-deny")
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        rule.runOnUiThread {
            approveClick()
            approveClick()
            denyClick()
        }
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes"), a.typedLines)
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
    }

    @Test fun codeRequestShowsNoButtonsAndKeyboardTypesCode() = rig {
        val r = maskedRow()
        a.terminalAsksCode = true
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        val t = checkNotNull(vm.waiting.chat.terminal)

        // Tap Approve on the yes/no prompt.
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed().performClick()
        rule.waitForIdle()
        ui { idle() }
        assertTrue("Code from your authenticator:" in t.text)
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-line").assertDoesNotExist()
        val confirm = rule.onNodeWithTag("queue-terminal-confirm")
        confirm.assertTextEquals("Approve").assertIsNotEnabled()
        rule.onNodeWithTag("queue-terminal-code").performTextInput("12a345")
        confirm.assertIsNotEnabled()
        rule.onNodeWithTag("queue-terminal-code").performTextInput("6")
        confirm.assertIsEnabled().performClick()
        assertEquals("", t.line)
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes", "123456"), a.typedLines)
        assertEquals("code is never stored in last", "yes", t.last)
    }

    @Test fun codeOnlyPromptShowsNoButtons() = rig {
        val codeOnly = AskTerminal(maskedRow("Q-2")).apply { text = "Request Q-2\nEnter 6-digit code: " }
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(codeOnly, "Demo", {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-line").performTextInput("answer")
        rule.onNodeWithTag("queue-terminal-send").assertIsEnabled()
    }

    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
    @Test fun largeTextKeepsBothChoicesReachableWithoutAKeyboard() = rig {
        val r = maskedRow()
        openHost(scale = 2.0f)
        ui { vm.waiting.chat.openTerminal(r); idle() }

        rule.onNodeWithTag("queue-terminal-text").assertIsDisplayed()
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("queue-terminal-deny").assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("queue-terminal-line").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-send").assertDoesNotExist()

        rule.onNodeWithTag("queue-terminal-approve").performClick()
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes"), a.typedLines)
    }

    @Test fun requestChangedBeforePromptShowsNoButtons() = rig {
        val before = AskTerminal(maskedRow("Q-1")).apply {
            text = "NOT shown: Q-1 changed\n"
            running = false
        }
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(before, "Demo", {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag("queue-terminal-approve").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-deny").assertDoesNotExist()
    }

    @Test fun requestChangedAfterPromptRecordsChangedAndDecidesNothing() = rig {
        val r = maskedRow("Q-2")
        a.terminalExit = 3
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed().performClick()
        rule.waitForIdle()
        ui { idle() }
        assertEquals(ASK_CHANGED, vm.waiting.noteOf(r))
        assertEquals(emptyList<List<String>>(), a.decided)
        assertEquals("open", a.items.getValue("Q-2").getString("status"))
    }

    @Test fun everyPageCarriesTheApprovalCardsTitle() = rig {
        val t = AskTerminal(maskedRow()).apply { text = "Request Q-1\nCommand: demo-cli --token=real" }
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(t, "Demo", {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag("ask-title").assertTextEquals("Approve for Demo?")

        ui { t.text = "Request Q-1\nCommand: demo-cli --token=real\n\n$promptLine" }
        rule.onNodeWithTag("ask-title").assertTextEquals("Approve for Demo?")
        rule.onNodeWithTag("queue-terminal-approve").assertIsDisplayed()

        // The code page, as a terminal that asks for one shows it.
        ui { t.text = "Request Q-1\n$promptLine\n$AUTH_PROMPT"; t.last = "yes" }
        rule.onNodeWithTag("ask-title").assertTextEquals("Code for Demo")

        // A prompt the app does not know keeps the same first-page title and shows its own line.
        ui { t.text = "Request Q-3\nEnter 6-digit code: " }
        rule.onNodeWithTag("ask-title").assertTextEquals("Approve for Demo?")
    }

    @Test fun yesNoAndCodePagesOfferNoSendButton() = rig {
        val t = AskTerminal(maskedRow()).apply { text = "Request Q-1\n\n$promptLine" }
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(t, "Demo", {}, {}) } }
        rule.waitForIdle()
        rule.onNodeWithTag("queue-terminal-send").assertDoesNotExist()
        rule.onNodeWithText("Send").assertDoesNotExist()

        ui { t.text = "Request Q-1\n$promptLine\n$AUTH_PROMPT"; t.last = "yes" }
        rule.onNodeWithTag("queue-terminal-send").assertDoesNotExist()
        rule.onNodeWithText("Send").assertDoesNotExist()
        rule.onNodeWithTag("queue-terminal-line").assertDoesNotExist()
    }

    @Test fun theCardHasTheOrangeEdgeOfTheApprovalCard() = rig {
        val t = AskTerminal(maskedRow()).apply { text = "Request Q-1\nCommand: demo-cli --token=real\n\n$promptLine" }
        rule.setContent { HerdrTheme(dark = false) { AskTerminalDialog(t, "Demo", {}, {}) } }
        assertTrue("orange edge of the card", orange(screen("orange-edge")) > 50)
    }

    /** Both pages, in light and dark, recorded from made-up requests. */
    @Test fun bothPagesAreRecordedLightAndDark() = rig {
        val choose = AskTerminal(maskedRow()).apply { text = "Request Q-1\nCommand: demo-cli --token=[masked]\n\n$promptLine" }
        val code = AskTerminal(maskedRow("Q-2")).apply { text = "Request Q-2\n$promptLine\n$AUTH_PROMPT"; last = "yes" }
        var dark by mutableStateOf(false)
        var codePage by mutableStateOf(false)
        rule.setContent {
            HerdrTheme(dark = dark) {
                if (codePage) AskTerminalDialog(code, "Demo", {}, {}) else AskTerminalDialog(choose, "Demo", {}, {})
            }
        }
        rule.waitForIdle()
        for (d in listOf(false, true)) {
            ui { dark = d }
            screen("orange-terminal-choose-${if (d) "dark" else "light"}")
            ui { codePage = true }
            screen("orange-terminal-code-${if (d) "dark" else "light"}")
            ui { codePage = false }
        }
    }

    @Config(sdk = [34], qualifiers = "w640dp-h320dp-xhdpi")
    @Test fun landscapeReachesEveryControlByScrolling() = rig {
        val r = maskedRow()
        openHost()
        ui { vm.waiting.chat.openTerminal(r); idle() }
        rule.onNodeWithTag("ask-title").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("queue-terminal-text").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("queue-terminal-approve").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("queue-terminal-deny").performScrollTo().assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("queue-terminal-close").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("queue-terminal-approve").performScrollTo().performClick()
        rule.waitForIdle()
        ui { idle() }
        assertEquals(listOf("yes"), a.typedLines)
    }
}
