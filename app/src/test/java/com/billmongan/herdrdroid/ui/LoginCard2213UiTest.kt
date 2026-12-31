package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.LoginPrompt
import com.billmongan.herdrdroid.herdr.detectLogin
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** 2.2.13: the sign-in card shows the link, the device code or the paste field, and clears what was pasted once it was sent. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class LoginCard2213UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val golden = File(javaClass.classLoader!!.getResource("golden")!!.toURI())
    private fun prompt(agent: String, file: String) = checkNotNull(detectLogin(agent, File(golden, file).readText()))

    private class Calls {
        val opened = mutableListOf<String>()
        val copied = mutableListOf<Triple<String, String, Boolean>>()
        val sent = mutableListOf<String>()
        var command = 0
        var cancel = 0
        var result = AppViewModel.LoginResult.SENT
    }

    private fun show(agent: String, file: String, calls: Calls) = rule.setContent {
        LoginCard(
            prompt = prompt(agent, file), agentName = "Agent",
            onOpenLink = { calls.opened += it }, onCopy = { label, text, sensitive -> calls.copied += Triple(label, text, sensitive) },
            onSendCode = { code, done -> calls.sent += code; done(calls.result) },
            onRunLogin = { calls.command++ }, onCancel = { calls.cancel++ },
        )
    }

    @Test fun pasteOnlyAcceptsTextWithoutTerminalControlKeys() {
        assertTrue(directTerminalText("type this without Enter", blocked = false))
        for (value in listOf("", "one\ntwo", "one\r", "\u001b[A", "a\tb", "a\u2028b", "a\u2029b")) {
            assertTrue(!directTerminalText(value, blocked = false))
        }
    }

    @Test fun terminalPasteCannotChooseAnAnswerWithoutEnter() {
        for (value in listOf("1", "0", "y", "n", "ordinary text")) {
            assertTrue(directTerminalText(value, blocked = false))
            assertTrue(!directTerminalText(value, blocked = true))
        }
    }

    @Test fun terminalUsesTheGuardedPasteFieldOnlyDuringSignIn() {
        val shot = File(golden, "claude/login-paste-back.screen.txt").readText()
        val login = checkNotNull(terminalLogin("claude", shot, false))
        assertTrue(!login.displayOnly)
        assertTrue(checkNotNull(terminalLogin("claude", shot, true)).displayOnly)
        assertNull(terminalLogin("claude", shot + "\nLogin successful.\n", false))
        assertNull(terminalLogin("claude", "ordinary chat", false))
        assertNull(terminalLogin("codex", File(golden, "codex/login-device-code.screen.txt").readText(), false))
        var complete: ((AppViewModel.LoginResult) -> Unit)? = null
        var sends = 0
        rule.setContent {
            LoginCard(login, "Claude", {}, { _, _, _ -> }, { _, done -> sends++; complete = done }, {}, {})
        }
        rule.onNodeWithTag("login-code-field").performTextInput("sample-only")
        rule.onNodeWithTag("login-send-code").performClick().assertIsNotEnabled()
        rule.runOnIdle { checkNotNull(complete)(AppViewModel.LoginResult.SENT) }
        rule.onNodeWithTag("login-send-code").assertIsNotEnabled()
        assertEquals(1, sends)
    }

    @Test fun pasteBackCardOpensTheLinkSendsTheCodeAndClearsTheField() {
        val calls = Calls()
        show("claude", "claude/login-paste-back.screen.txt", calls)
        rule.onNodeWithTag("login-link").performClick()
        rule.onNodeWithTag("login-copy-link").performClick()
        assertEquals(listOf("https://claude.ai/oauth/authorize?q=PLACEHOLDER"), calls.opened)
        assertEquals(listOf(Triple("Sign-in link", "https://claude.ai/oauth/authorize?q=PLACEHOLDER", false)), calls.copied)
        rule.onNodeWithTag("login-send-code").assertIsNotEnabled()
        rule.onNodeWithTag("login-code-field").performTextInput("abc123#state")
        rule.onNodeWithTag("login-send-code").assertIsEnabled().performClick()
        assertEquals(listOf("abc123#state"), calls.sent)
        // Sent: the field is empty again and Send is off.
        rule.onNodeWithTag("login-send-code").assertIsNotEnabled()
        rule.onNodeWithTag("login-notice").assertDoesNotExist()
        rule.onNodeWithTag("login-cancel").performClick()
        assertEquals(1, calls.cancel)
    }

    @Test fun aRefusedSendKeepsTheFieldAndSaysNothingWasSentWithoutRepeatingTheCode() {
        val calls = Calls().apply { result = AppViewModel.LoginResult.NOT_SENT }
        show("pi", "pi/login-paste-back.screen.txt", calls)
        rule.onNodeWithTag("login-code-field").performTextInput("keep-me-9")
        rule.onNodeWithTag("login-send-code").performClick()
        rule.onNodeWithTag("login-send-code").assertIsEnabled()
        rule.onNodeWithTag("login-notice").assertExists()
        rule.onNodeWithText("Nothing was sent", substring = true).assertExists()
        rule.onNodeWithText("keep-me-9", substring = true).assertDoesNotExist()
    }

    @Test fun aMaybeSentCodeStillLeavesTheScreen() {
        val calls = Calls().apply { result = AppViewModel.LoginResult.MAYBE_SENT }
        show("hermes", "hermes/login-paste-back.screen.txt", calls)
        rule.onNodeWithTag("login-code-field").performTextInput("maybe-1")
        rule.onNodeWithTag("login-send-code").performClick()
        rule.onNodeWithTag("login-send-code").assertIsNotEnabled()
    }

    @Test fun workingAndIdleBothShowTheCurrentDeviceCodeUntilCompletion() {
        val shot = File(golden, "codex/login-device-code.screen.txt").readText()
        val screen = mutableStateOf(shot)
        val busy = mutableStateOf(false)
        rule.setContent {
            com.billmongan.herdrdroid.herdr.loginForCard("codex", screen.value, busy.value)?.let {
                LoginCard(it, "Codex", {}, { _, _, _ -> }, { _, _ -> }, {}, {})
            }
        }
        rule.onNodeWithTag("login-device-code").assertTextEquals("ABCD-12345")
        rule.runOnIdle { busy.value = true }
        rule.onNodeWithTag("login-link").assertIsEnabled()
        rule.onNodeWithTag("login-device-code").assertTextEquals("ABCD-12345")
        rule.onNodeWithTag("login-cancel").assertDoesNotExist()
        rule.runOnIdle { screen.value = shot.replace("ABCD-12345", "ABCD-54321") }
        rule.onNodeWithTag("login-device-code").assertTextEquals("ABCD-54321")
        rule.runOnIdle { screen.value += "\nSuccessfully logged in" }
        rule.onNodeWithTag("login-card").assertDoesNotExist()
    }

    @Test fun deviceCodeCardShowsTheCodeLargeWithACopyButtonAndNoPasteField() {
        val calls = Calls()
        show("codex", "codex/login-device-code.screen.txt", calls)
        rule.onNodeWithTag("login-device-code").assertTextEquals("ABCD-12345")
        rule.onNodeWithTag("login-copy-code").performClick()
        assertEquals(listOf(Triple("Device code", "ABCD-12345", true)), calls.copied)
        rule.onNodeWithTag("login-code-field").assertDoesNotExist()
        rule.onNodeWithTag("login-link").performClick()
        assertEquals(listOf("https://auth.openai.com/codex/device"), calls.opened)
        rule.onNodeWithTag("login-cancel").performClick()
        assertEquals(1, calls.cancel)
    }

    @Test fun signedOutCardOffersTheLoginCommandAndNoCancel() {
        val calls = Calls()
        show("claude", "claude/login-signed-out.screen.txt", calls)
        rule.onNodeWithText("Run /login").performClick()
        assertEquals(1, calls.command)
        rule.onNodeWithTag("login-link").assertDoesNotExist()
        rule.onNodeWithTag("login-code-field").assertDoesNotExist()
        rule.onNodeWithTag("login-cancel").assertDoesNotExist()
        assertNull(calls.sent.firstOrNull())
        assertTrue(calls.opened.isEmpty())
    }

    @Test fun aLinkThatCarriesTheDeviceCodeIsCopiedAsSensitive() {
        val calls = Calls()
        show("grok", "grok/login-device-code.screen.txt", calls)
        rule.onNodeWithTag("login-copy-link").performClick()
        rule.onNodeWithTag("login-copy-code").performClick()
        assertEquals(listOf(
            Triple("Sign-in link", "https://accounts.x.ai/oauth2/device?user_code=ABCD-1234", true),
            Triple("Device code", "ABCD-1234", true)), calls.copied)
    }

    @Test fun sensitiveClipsCarryTheSensitiveFlagWhereTheSystemSupportsIt() {
        val flag = "android.content.extra.IS_SENSITIVE"
        val link = loginClip("Sign-in link", "https://accounts.x.ai/oauth2/device?user_code=ABCD-1234", true, sdk = 33)
        assertTrue(link.description.extras!!.getBoolean(flag))
        assertEquals("https://accounts.x.ai/oauth2/device?user_code=ABCD-1234", link.getItemAt(0).text.toString())
        assertNull(loginClip("Sign-in link", "https://claude.ai/x", false, sdk = 33).description.extras)
        assertNull(loginClip("Sign-in link", "https://accounts.x.ai/x?user_code=ABCD-1234", true, sdk = 32).description.extras)
    }

    @Test fun aReplacementAuthorizationStartsWithAnEmptyField() {
        val first = prompt("claude", "claude/login-paste-back.screen.txt")
        val second = checkNotNull(detectLogin("claude", File(golden, "claude/login-paste-back.screen.txt").readText()
            .replace("authorize?q=PLACEHOLDER", "authorize?q=PLACEHOLDER2")))
        val current = mutableStateOf(first)
        val calls = Calls()
        rule.setContent {
            LoginCard(prompt = current.value, agentName = "Agent", onOpenLink = {}, onCopy = { _, _, _ -> },
                onSendCode = { code, done -> calls.sent += code; done(calls.result) }, onRunLogin = {}, onCancel = {})
        }
        rule.onNodeWithTag("login-code-field").performTextInput("old-code-1")
        rule.onNodeWithTag("login-send-code").assertIsEnabled()
        current.value = second
        rule.waitForIdle()
        // The old text is gone and nothing could be sent for the new authorization.
        rule.onNodeWithTag("login-send-code").assertIsNotEnabled()
        assertTrue(calls.sent.isEmpty())
    }

    @Test fun noCancelWhereItsKeyIsUnverified() {
        show("agy", "agy/login-paste-back.screen.txt", Calls())
        rule.onNodeWithTag("login-link").assertExists()
        rule.onNodeWithTag("login-cancel").assertDoesNotExist()
    }

    @Test fun cancelIsOfferedWhereItsKeyIsVerified() {
        show("copilot", "copilot/login-device-code.screen.txt", Calls())
        rule.onNodeWithTag("login-cancel").assertExists()
    }

    @Test fun codexRefreshFailureCardExplainsQuitAndOffersTheNextStep() {
        val calls = Calls()
        show("codex", "codex/login-token-expired.screen.txt", calls)
        rule.onNodeWithText("Quit Codex (/quit)").performClick()
        assertEquals(1, calls.command)
        rule.onNodeWithTag("login-cancel").assertDoesNotExist()
        rule.onNodeWithText("/logout quits Codex", substring = true).assertExists()
    }
}
