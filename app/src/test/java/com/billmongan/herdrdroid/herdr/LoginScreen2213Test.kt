package com.billmongan.herdrdroid.herdr

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 2.2.13: the sign-in flows each harness shows. Every `golden/<harness>/login-*.screen.txt` has a
 * `.login.json` that says what [detectLogin] must return for it (or `"none": true`), plus negatives:
 * ordinary screens that only mention a login must never raise a card.
 */
class LoginScreen2213Test {
    private val root = File(javaClass.classLoader!!.getResource("golden")!!.toURI())
    private fun screens() = root.walkTopDown().filter { it.isFile && it.name.startsWith("login-") && it.name.endsWith(".screen.txt") }
        .sortedBy { it.path }.toList()

    private fun harnessOf(f: File) = f.relativeTo(root).path.substringBefore('/')

    @Test fun everyLoginFixtureMatchesItsExpectedFlow() {
        val failures = mutableListOf<String>()
        for (s in screens()) {
            val want = JSONObject(File(s.path.removeSuffix(".screen.txt") + ".login.json").readText())
            val got = detectLogin(harnessOf(s), s.readText())
            if (want.optBoolean("none")) {
                if (got != null) failures += "${s.name}: wanted no login, got $got"
                continue
            }
            if (got == null) { failures += "${s.name}: no login found"; continue }
            if (want.getString("flow") != got.flow.name) failures += "${s.name} flow: want ${want.getString("flow")} got ${got.flow}"
            if (want.optString("url", "").ifEmpty { null } != got.url) failures += "${s.name} url: want ${want.opt("url")} got ${got.url}"
            val code = if (want.isNull("deviceCode")) null else want.getString("deviceCode")
            if (code != got.deviceCode) failures += "${s.name} code differs"
            val command = if (want.isNull("loginCommand")) null else want.getString("loginCommand")
            if (command != got.loginCommand) failures += "${s.name} login command: want $command got ${got.loginCommand}"
            val cancel = if (want.isNull("cancelKey")) null else want.getString("cancelKey")
            if (cancel != got.cancelKey) failures += "${s.name} cancel key: want $cancel got ${got.cancelKey}"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun busyPanesKeepLinksAcrossSupportedHarnessesWithoutOfferingInput() {
        for (shot in screens()) {
            val screen = shot.readText()
            val agent = harnessOf(shot)
            val idle = detectLogin(agent, screen) ?: continue
            if (idle.url == null) continue
            val busy = checkNotNull(loginForCard(agent, screen, true))
            assertEquals(idle.url, busy.url)
            assertEquals(idle.deviceCode, busy.deviceCode)
            assertTrue(busy.displayOnly)
            assertFalse(idle.sameAs(busy))
            assertNull(busy.cancelKey)
            assertNull(busy.loginCommand)
        }
    }

    @Test fun fixtureCountAndEveryParsedHarnessHasAFlowFixture() {
        val shots = screens()
        assertEquals(20, shots.size)
        val withFlow = shots.filter { !JSONObject(File(it.path.removeSuffix(".screen.txt") + ".login.json").readText()).optBoolean("none") }
            .map(::harnessOf).toSet()
        // vibe signs in with an API key only: it is out of scope and never shows a flow.
        assertEquals(setOf("claude", "codex", "agy", "grok", "copilot", "kiro", "muse", "hermes", "pi", "omp", "opencode"), withFlow)
        assertTrue("vibe" in LOGIN_OUT_OF_SCOPE)
    }

    @Test fun fixturesCarryNoRealLinkParametersAndOnlyPlaceholderCodes() {
        for (s in screens()) {
            val text = s.readText()
            assertFalse("${s.name} holds a long query", Regex("""\?[^\s]{0,3}[A-Za-z0-9_-]{40,}""").containsMatchIn(text.replace(Regex("PLACEHOLDER_QUERY_"), "")))
            for (m in Regex("""\b[A-Z0-9]{4}-[A-Z0-9]{4,6}\b""").findAll(text)) assertTrue("${s.name}: ${m.value}", m.value.startsWith("ABCD-"))
        }
    }

    @Test fun wrappedLinksAreJoinedAcrossRows() {
        val pi = detectLogin("pi", File(root, "pi/login-paste-back.screen.txt").readText())!!
        assertTrue(pi.url!!.length > 300)
        assertTrue(pi.url!!.endsWith("PLACEHOLDER_QUERY_"))
        assertFalse(pi.url!!.any(Char::isWhitespace))
        val omp = detectLogin("omp", File(root, "omp/login-paste-back.screen.txt").readText())!!
        assertFalse(omp.url!!.contains('│'))
        assertTrue(omp.url!!.startsWith("https://claude.ai/oauth/authorize?q="))
    }

    @Test fun opencodeVariantPaneUsesOpenCodeScreens() {
        val screen = File(root, "opencode/login-device-code.screen.txt").readText()
        assertEquals(LoginFlow.DEVICE_CODE, detectLogin("opencode-work", screen)!!.flow)
        assertEquals("/connect", detectLogin("OpenCode", screen)!!.loginCommand)
    }

    @Test fun aScreenIsOnlyReadForItsOwnHarness() {
        val claude = File(root, "claude/login-paste-back.screen.txt").readText()
        assertNull(detectLogin("codex", claude))
        assertNull(detectLogin(null, claude))
        assertNull(detectLogin("shell", claude))
        assertNotNull(detectLogin("claude", claude))
    }

    @Test fun ordinaryScreensThatMentionLoginNeverRaiseACard() {
        val chat = listOf(
            "● I looked at the login handler and the /login route.",
            "  The login page redirects to https://example.com/login?next=/home when the session ends.",
            "  You can sign in with your code from the app. Enter code 1234 to continue.",
            "  Please run /login after the tests finish.",
            "",
            "❯ fix the login bug and paste the code here",
        ).joinToString("\n")
        for (agent in listOf("claude", "codex", "agy", "grok", "copilot", "kiro", "muse", "hermes", "pi", "omp", "opencode", "vibe"))
            assertNull("$agent", detectLogin(agent, chat))
        val notes = "Login to the staging server\nhttps://example.com/docs/login\n" + "\n...\n".repeat(30) + "Paste the code below:\n"
        assertNull(detectLogin("pi", notes))
        val urlOnly = "Login with SSH\nhttps://example.com/help\n"
        assertNull(detectLogin("opencode", urlOnly))
        assertNull(detectLogin("claude", ""))
    }

    @Test fun aSignedOutMessageIsOfferedOnlyWhileItIsTheLastThingOnScreen() {
        val composer = "────\n❯ \n────\n  ? for shortcuts"
        assertEquals(LoginFlow.SIGNED_OUT, detectLogin("claude", "● Not logged in · Please run /login\n$composer")!!.flow)
        assertEquals(LoginFlow.SIGNED_OUT,
            detectLogin("claude", "● Login reached its time limit · Please run /login\n$composer")!!.flow)
        assertNull(detectLogin("claude", "● Login reached its time limit · Please run /login\n\n● Done\n$composer"))
        assertNull(detectLogin("codex", "● Login reached its time limit · Please run /login\n$composer"))
    }

    @Test fun aCancelledOrFinishedFlowIsNotOfferedAgain() {
        val base = File(root, "hermes/login-paste-back.screen.txt").readText()
        assertNotNull(detectLogin("hermes", base))
        assertNull(detectLogin("hermes", base.trimEnd() + " ^CAnthropic OAuth login did not return credentials.\n$ "))
        val grok = File(root, "grok/login-device-code.screen.txt").readText()
        assertNotNull(detectLogin("grok", grok))
        assertNull(detectLogin("grok", grok + "Login successful.\n"))
        assertNull(detectLogin("grok", grok + "^C\n$ \n"))
    }

    @Test fun theCodeIsNeverInTheTextForm() {
        val prompt = detectLogin("codex", File(root, "codex/login-device-code.screen.txt").readText())!!
        assertEquals("ABCD-12345", prompt.deviceCode)
        assertFalse(prompt.toString().contains("ABCD"))
        assertFalse(prompt.toString().contains("openai"))
    }

    @Test fun onlyAnUnbrokenPrintableCodeIsSendable() {
        assertTrue(loginCodeIsSendable("abc123_-#xyz"))
        assertTrue(loginCodeIsSendable("  padded-code  "))
        assertFalse(loginCodeIsSendable(""))
        assertFalse(loginCodeIsSendable("   "))
        assertFalse(loginCodeIsSendable("two words"))
        assertFalse(loginCodeIsSendable("code\nsecond command"))
        assertFalse(loginCodeIsSendable("code\u0003"))
        assertFalse(loginCodeIsSendable("x".repeat(2049)))
    }

    private fun codexDevice() = File(root, "codex/login-device-code.screen.txt").readText()

    // Finding 1: Codex's token-refresh failure.
    @Test fun codexRefreshFailureOffersQuitThenDeviceSignIn() {
        val app = detectLogin("codex", File(root, "codex/login-token-expired.screen.txt").readText())!!
        assertEquals(LoginFlow.TOKEN_EXPIRED, app.flow)
        assertFalse(app.atShell)
        assertEquals("/quit", app.loginCommand)
        assertNull(app.cancelKey)
        val shell = detectLogin("codex", File(root, "codex/login-token-expired-shell.screen.txt").readText())!!
        assertTrue(shell.atShell)
        assertEquals("codex login --device-auth", shell.loginCommand)
        assertNull(detectLogin("claude", File(root, "codex/login-token-expired.screen.txt").readText()))
        assertFalse(app.sameAs(shell))
    }

    @Test fun theRefreshFailureShowsTheDeviceCardOnceTheDeviceScreenAppearsAndNothingWhenStale() {
        val notice = File(root, "codex/login-token-expired-shell.screen.txt").readText().lines().first()
        // The device sign-in typed in the shell below the notice: the device card wins.
        val device = detectLogin("codex", "$notice\n\n" + codexDevice())!!
        assertEquals(LoginFlow.DEVICE_CODE, device.flow)
        assertEquals("C-c", device.cancelKey)
        // A cancelled device sign-in leaves the notice far above a long output: no card.
        val after = "$notice\n\n" + codexDevice().trimEnd() + "\n^C\n$\n"
        assertNull(detectLogin("codex", after))
        // A later turn after the notice (a reply or a new bullet) means it is not current.
        assertNull(detectLogin("codex", "$notice\n\n• Working on it\n\n› next"))
        assertNull(detectLogin("codex", "The log said: not refreshed.\n› hello"))
    }

    // Finding 2: a replacement authorization is a different step.
    @Test fun twoConsecutivePasteBackPromptsFromOneHarnessAreDifferentSteps() {
        val first = File(root, "claude/login-paste-back.screen.txt").readText()
        val second = first.replace("authorize?q=PLACEHOLDER", "authorize?q=PLACEHOLDER2")
        assertTrue(second != first)
        val a = detectLogin("claude", first)!!
        val b = detectLogin("claude", second)!!
        assertEquals(LoginFlow.PASTE_BACK, a.flow)
        assertNull(a.deviceCode)
        assertNull(b.deviceCode)
        assertTrue(a.sameAs(detectLogin("claude", first)))
        assertFalse(a.sameAs(b))
        assertFalse(b.sameAs(a))
        assertFalse(a.authKey!!.contains("claude.ai"))
        assertFalse(a.toString().contains(a.authKey!!))
    }

    // Finding 3: the cancel key follows the screen, not the harness.
    @Test fun cancelKeyDependsOnTheScreenNotTheHarness() {
        val standaloneCodex = codexDevice()
        assertEquals("C-c", detectLogin("codex", standaloneCodex)!!.cancelKey)
        // The in-app browser sign-in screen shows its own Esc hint: Esc.
        assertEquals("esc", detectLogin("codex", File(root, "codex/login-browser.screen.txt").readText())!!.cancelKey)
        // The standalone screen with its launcher scrolled off is still the standalone screen: Ctrl+C.
        val truncated = standaloneCodex.lines().drop(1).joinToString("\n")
        assertEquals("C-c", detectLogin("codex", truncated)!!.cancelKey)
        // Neither the launcher, the banner nor the app's Esc hint is on screen: unknown, so no Cancel.
        val unknown = "Follow these steps to sign in with ChatGPT:\n\n1. Open this link in your browser and sign in\n   https://auth.openai.com/codex/device\n\n2. Enter this one-time code\n   ABCD-12345\n"
        val noEvidence = detectLogin("codex", unknown)!!
        assertEquals(LoginFlow.DEVICE_CODE, noEvidence.flow)
        assertNull(noEvidence.cancelKey)
        // Both kinds of evidence at once: no guess either.
        assertNull(detectLogin("codex", standaloneCodex + "\nPress Esc to cancel\n")!!.cancelKey)
        val standaloneCopilot = File(root, "copilot/login-device-code.screen.txt").readText()
        assertEquals("C-c", detectLogin("copilot", standaloneCopilot)!!.cancelKey)
        assertNull(detectLogin("copilot", standaloneCopilot.lines().drop(1).joinToString("\n"))!!.cancelKey)
        // The launcher many rows above the anchor still counts (it does not have to sit right above).
        assertEquals("C-c", detectLogin("codex", "$ codex login --device-auth\n" + "\n".repeat(12) + standaloneCodex.lines().drop(1).joinToString("\n"))!!.cancelKey)
        val inApp = File(root, "codex/login-browser.screen.txt").readText()
        assertFalse(detectLogin("codex", standaloneCodex)!!.sameAs(detectLogin("codex", inApp)))
        // Unverified (synthetic) screens offer no Cancel.
        assertNull(detectLogin("agy", File(root, "agy/login-paste-back.screen.txt").readText())!!.cancelKey)
        assertNull(detectLogin("kiro", File(root, "kiro/login-device-code.screen.txt").readText())!!.cancelKey)
        assertNull(detectLogin("claude", File(root, "claude/login-signed-out.screen.txt").readText())!!.cancelKey)
    }

    // Round 3: launcher evidence is scoped to the current harness and the latest launcher above the prompt.
    @Test fun launcherEvidenceIsScopedToTheCurrentHarnessAndPrompt() {
        val unknown = "Follow these steps to sign in with ChatGPT:\n\n1. Open this link in your browser and sign in\n   https://auth.openai.com/codex/device\n\n2. Enter this one-time code\n   ABCD-12345\n"
        val oldCopilot = "$ copilot login\nTo authenticate, visit https://github.com/login/device and enter code ABCD-1234\n^C\n$ \n"
        // Codex's scenario: a retained Copilot launcher row, then an in-app Codex prompt with no banner or Esc hint.
        assertNull(detectLogin("codex", oldCopilot + unknown)!!.cancelKey)
        // The current harness's own launcher above the prompt still gives Ctrl+C.
        assertEquals("C-c", detectLogin("codex", "$ codex login --device-auth\n" + unknown)!!.cancelKey)
        // Another harness's launcher only: no Cancel.
        assertNull(detectLogin("codex", "$ grok login\n" + unknown)!!.cancelKey)
        // The latest launcher is another harness's, even with an older codex launcher before it.
        assertNull(detectLogin("codex", "$ codex login --device-auth\n$ copilot login\n" + unknown)!!.cancelKey)
        // The latest launcher is codex's, with an older copilot one before it.
        assertEquals("C-c", detectLogin("codex", oldCopilot + "$ codex login --device-auth\n" + unknown)!!.cancelKey)
        // A launcher below the prompt is not evidence for it.
        assertNull(detectLogin("codex", unknown + "$ codex login --device-auth\n")!!.cancelKey)
    }

    // Finding 4: a link that carries the device code is as sensitive as the code.
    @Test fun aLinkCarryingTheDeviceCodeIsSensitive() {
        assertTrue(detectLogin("grok", File(root, "grok/login-device-code.screen.txt").readText())!!.linkIsSensitive)
        assertTrue(detectLogin("kiro", File(root, "kiro/login-device-code.screen.txt").readText())!!.linkIsSensitive)
        assertFalse(detectLogin("codex", codexDevice())!!.linkIsSensitive)
        assertFalse(detectLogin("claude", File(root, "claude/login-paste-back.screen.txt").readText())!!.linkIsSensitive)
        assertFalse(detectLogin("copilot", File(root, "copilot/login-device-code.screen.txt").readText())!!.linkIsSensitive)
    }

    // Non-blocking review item: the broad agy anchor and first-link search.
    @Test fun agyInstructionsThatLinkAnywhereButGoogleOrFarAwayAreNotASignIn() {
        val good = File(root, "agy/login-paste-back.screen.txt").readText()
        assertNotNull(detectLogin("agy", good))
        assertNull(detectLogin("agy", good.replace("https://accounts.google.com/o/oauth2/v2/auth", "https://docs.example.com/provider/setup")))
        val far = "Please visit the following URL to learn more\n" + "\n".repeat(9) + "https://accounts.google.com/o/oauth2/v2/auth?q=X\n\nEnter the authorization code:\n"
        assertNull(detectLogin("agy", far))
    }

    // Round 2, finding 1: the terminal wraps the refresh notice.
    private fun wrapAt(text: String, width: Int): String {
        val out = mutableListOf<String>()
        var line = ""
        for (word in text.split(' ')) {
            if (line.isNotEmpty() && line.length + 1 + word.length > width) { out += line; line = word } else line = if (line.isEmpty()) word else "$line $word"
        }
        return (out + line).joinToString("\n")
    }

    @Test fun theRefreshNoticeIsRecognisedWhenTheTerminalWrapsIt() {
        val appScreen = File(root, "codex/login-token-expired.screen.txt").readText()
        val shellScreen = File(root, "codex/login-token-expired-shell.screen.txt").readText()
        val notice = appScreen.lines().first { it.startsWith("■") }
        for (screen in listOf(appScreen, shellScreen)) {
            val base = detectLogin("codex", screen)!!
            assertEquals(LoginFlow.TOKEN_EXPIRED, base.flow)
            val n = screen.lines().first { it.startsWith("■") }
            for (width in listOf(80, 60, 40)) {
                val wrapped = screen.replace(n, wrapAt(n, width))
                assertTrue("width $width wraps", wrapped.lines().size > screen.lines().size)
                val got = detectLogin("codex", wrapped)
                assertNotNull("width $width", got)
                assertEquals(LoginFlow.TOKEN_EXPIRED, got!!.flow)
                assertEquals(base.loginCommand, got.loginCommand)
                assertEquals(base.atShell, got.atShell)
            }
        }
        assertTrue(notice.length > 80)
    }

    @Test fun anUnrelatedWrappedParagraphRaisesNoRefreshCard() {
        val para = wrapAt("■ Your access token could not be read from the cache file so the status line is blank until the next refresh finishes.", 60)
        assertNull(detectLogin("codex", "$para\n\n› next"))
        // A wrapped notice with a later turn after it is stale, as an unwrapped one is.
        val notice = File(root, "codex/login-token-expired.screen.txt").readText().lines().first { it.startsWith("■") }
        assertNull(detectLogin("codex", wrapAt(notice, 60) + "\n\n• Working on it\n\n› next"))
        // A blank row ends the run: half a notice and a separate half do not join.
        val (a, b) = wrapAt(notice, 60).lines().let { it.first() to it.drop(1).joinToString(" ") }
        assertNull(detectLogin("codex", "$a\n\n$b\n\n› next"))
    }
}

class DeviceCard2231Test {
    private val device = """
        Welcome to Codex
        Follow these steps to sign in with ChatGPT using
        device code authorization:
        1. Open this link in your browser and sign
        in to your account
        https://auth.openai.com/codex/device
        2. Enter this one-time code
        TEST-12345
        Continue only if you started this login in Codex.
    """.trimIndent()

    @Test fun workingDeviceCardsFollowTheCurrentScreenWithoutEnablingTerminalActions() {
        for (name in listOf("codex", "codex-tmp42", null)) {
            val prompt = checkNotNull(loginForCard(name, device, true))
            assertEquals(LoginFlow.DEVICE_CODE, prompt.flow)
            assertEquals("TEST-12345", prompt.deviceCode)
            assertEquals("https://auth.openai.com/codex/device", prompt.url)
            assertNull(prompt.cancelKey)
            assertNull(prompt.loginCommand)
            assertFalse(prompt.toString().contains("TEST-12345"))
            assertNull(loginForCard(name, device + "\nSuccessfully logged in", true))
            assertNull(loginForCard(name, device + "\nCode expired", true))
            assertNull(loginForCard(name, device + "\n^C", true))
            assertNull(loginForCard(name, "", true))
        }
        assertNull(loginForCard("claude", device, true))
        assertNull(loginForCard(null, device.replace("auth.openai.com","example.org"), true))
    }

    @Test fun workingCannotEnableLoginCommandsAndAdjacentCodeIsNotPartOfLink() {
        val screen = "Open this page to sign in:\nhttps://example.org/test\nTEST-1234"
        val card = checkNotNull(loginForCard("muse-tmp2", screen, true))
        assertEquals("https://example.org/test",card.url)
        assertEquals("TEST-1234",card.deviceCode)
        assertNull(loginForCard("claude","Login expired · Please run /login",true))
    }
}
