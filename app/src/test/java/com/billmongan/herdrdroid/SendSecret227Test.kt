package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.SecretDrop
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.sha256Hex
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.CommandForm
import com.billmongan.herdrdroid.ui.SEND_SECRET_ITEM
import com.billmongan.herdrdroid.ui.SecretDraft
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.7 Send a secret: the "⋯" item, the masked box, and only the path in the message box. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class SendSecret227Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val secret = "gho_FIXTUREnotRealSecret123"

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = mutableListOf<String>()
        val inputs = mutableListOf<Pair<String, ByteArray>>()
        private fun pane(id: String, agent: String) = """{"pane_id":"$id","workspace_id":"w1","tab_id":"tab-$id","agent":"$agent","agent_status":"idle","cwd":"/fixture","terminal_id":"t-$id","scroll":{"offset_from_bottom":0}}"""
        private val panes = pane("p1", "claude") + "," + pane("p2", "codex")
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$panes]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.contains("send-") || command.contains("'agent' 'prompt'")) writes += command
            if (command.endsWith("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":${pane("p1", "claude")}}}""", "")
            if (command.endsWith("'pane' 'get' 'p2'")) return ExecResult(0, """{"result":{"pane":${pane("p2", "codex")}}}""", "")
            // An idle input line, so the screen is read as ready (an empty read keeps a loading state up).
            if (command.contains("'pane' 'read'")) return ExecResult(0, "──\n❯ \n──", "")
            return ExecResult(0, "", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            inputs += command to input.copyOf()
            if (".herdrdroid/secrets" !in command) return ExecResult(0, "", "")
            val name = Regex("chmod 600 [^ ]*secrets'/'([^']+)'").find(command)!!.groupValues[1]
            return ExecResult(0, "${SecretDrop.MARKER}\n/home/u/.herdrdroid/secrets/$name\n${input.size}\n${sha256Hex(input)}\n600\n700\n", "")
        }
    }

    private fun setUp(commands: Computer): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "secret-fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        rule.runOnUiThread {
            field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, commands))
            state<Server?>("current").value = server
            state<Link>("link").value = Link.CONNECTED
            state<List<Pane>>("panes").value = listOf(
                Pane("p1", "tab-p1", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "claude", terminalId = "t-p1"),
                Pane("p2", "tab-p2", "w1", "codex", Status.IDLE, "", "/fixture", tabLabel = "codex", terminalId = "t-p2"),
            )
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            // A read that gets past the fake marks the link lost; no real reconnect may follow it.
            vm.holdReconnectForTest()
            vm.openPane("p1")
        }
        return vm
    }

    private fun holdsText(t: String) = SemanticsMatcher("text contains $t") { n ->
        (n.config.getOrElseNullable(SemanticsProperties.EditableText) { null }?.text?.contains(t) == true) ||
            n.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().any { it.text.contains(t) }
    }

    /**
     * Some reads (agent versions, quotas) go past the fake to a connection that is refused and
     * mark the link lost, as in SendSecret227Test's setUp; the send only needs the link up when it
     * starts. The reconnect stays held (holdReconnectForTest), so nothing dials after the loss.
     */
    private fun relink(vm: AppViewModel) {
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field("link\$delegate").get(vm) as MutableState<Link>).value = Link.CONNECTED
    }

    private fun target(vm: AppViewModel, paneId: String): com.billmongan.herdrdroid.herdr.SecretTarget {
        relink(vm)
        return vm.secretTargets().single { it.paneId == paneId }
    }

    @Test fun telegramReceiptStaysWithItsConversationAndClearsOnLock() {
        val vm = setUp(Computer())
        try {
            rule.runOnUiThread {
                val target = com.billmongan.herdrdroid.herdr.SecretTarget(
                    "secret-fixture", "hermes:one", "Fixture", "Work chat", hermesId = "one")
                vm.finishSecret(com.billmongan.herdrdroid.herdr.SecretOutcome.Delivered(target, "/fixture/path", true, ""))
                val receipt = vm.hermesReceipts("one").single().message
                assertTrue(receipt.contains("/fixture/path"))
                assertTrue(receipt.contains("Hermes (Telegram): Work chat"))
                assertTrue(vm.hermesReceipts("two").isEmpty())
                assertTrue(vm.hermesReceipts(null).isEmpty())
                assertTrue(vm.paneReceipts(checkNotNull(vm.pane("p1"))).isEmpty())
                assertFalse(vm.notice.orEmpty().contains("/fixture/path"))
                vm.forgetTyped()
                assertTrue(vm.hermesReceipts("one").isEmpty())
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    // Known gap (2.2.7): with a text field in the dialog, Robolectric never went idle once the dialog
    // was open (lanes hd227s2-s17, also with every guard and element varied), so these tests open the
    // menu and drive the send through the view model the dialog calls; the dialog itself is tried on the phone.

    /**
     * 2.2.17 (the user, 2026-12-08: a secret went out once as Hermes's "User attached file" message and its path was
     * also left in the input line as a draft): one delivery is exactly one sent message holding only the path, and
     * the message box keeps only what was typed in it.
     */
    @Test fun theMenuOffersSendASecretAndTheOpenPaneIsSentThePathOnceWithNoDraft() {
        DiagLog.clear()
        val pc = Computer()
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("read this:")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_SECRET_ITEM).assertExists()
            rule.onNodeWithText("Attach a file").assertExists()
            rule.onNodeWithText("Run a command…").assertExists()
            rule.runOnUiThread {
                relink(vm)
                val targets = vm.secretTargets()
                assertEquals(listOf("p1", "p2"), targets.map { it.paneId })
                vm.sendSecret(target(vm, "p1"), "oauth", secret.toByteArray())
            }
            rule.waitUntil(5_000) { pc.writes.any { ".herdrdroid/secrets" in it } }
            rule.runOnIdle {
                val sent = pc.writes.filter { ".herdrdroid/secrets" in it }
                assertEquals("exactly one message: $sent", 1, sent.size)
                assertTrue(sent[0], sent[0].contains("'agent' 'prompt' 'p1' 'Secret file: /home/u/.herdrdroid/secrets/") && sent[0].contains("-oauth.txt'"))
                assertFalse(sent[0].contains(secret))
                assertEquals("the message box keeps only what was typed", "read this:", vm.composerDraft("p1"))
                assertEquals("", vm.composerDraft("p2"))
                val writes = pc.inputs.filter { ".herdrdroid/secrets" in it.first }
                assertEquals(1, writes.size)
                assertArrayEquals(secret.toByteArray(), writes[0].second)
                assertFalse("never in the command", writes[0].first.contains(secret))
                assertTrue("not through the attach inbox", pc.inputs.none { ".herdrdroid/inbox" in it.first })
                assertFalse(vm.notice.orEmpty().contains(".herdrdroid/secrets"))
                val receipt = vm.paneReceipts(checkNotNull(vm.pane("p1"))).single().message
                assertTrue(receipt.startsWith("Saved on Fixture as /home/u/.herdrdroid/secrets/"))
                assertTrue(receipt.contains(" and sent to ") && receipt.endsWith("Only the path went in the message."))
                assertFalse(receipt.contains(secret))
                assertTrue(vm.paneReceipts(checkNotNull(vm.pane("p2"))).isEmpty())
                assertFalse(DiagLog.text().contains(secret))
                assertFalse(DiagLog.text().contains(".herdrdroid/secrets"))
            }
            rule.onAllNodes(holdsText(secret), useUnmergedTree = true).assertCountEquals(0)
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    // ---- 2.3.2: a turn of the phone ----

    private fun chat(test: (AppViewModel, androidx.compose.ui.test.junit4.StateRestorationTester) -> Unit) {
        val vm = setUp(Computer())
        try {
            val page = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
            page.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            test(vm, page)
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    private fun turn(page: androidx.compose.ui.test.junit4.StateRestorationTester) { page.emulateSavedInstanceStateRestore(); rule.waitForIdle() }
    private fun kept(vm: AppViewModel) = vm.keptPane.at("secret-fixture", "p1")
    private fun openSecret(vm: AppViewModel) {
        rule.runOnUiThread { relink(vm) }
        rule.onNodeWithText("⋯").performClick()
        rule.onNodeWithText(SEND_SECRET_ITEM).performClick()
        rule.onNodeWithContentDescription("Secret text").performTextInput(secret)
    }

    @Test @Config(qualifiers = "w320dp-h1000dp") fun aTurnKeepsTheSecretDialogAndCancelClearsIt() = chat { vm, page ->
        openSecret(vm)
        turn(page)
        rule.onNodeWithContentDescription("Secret text").assertExists()
        assertEquals(secret, kept(vm).secret?.secret)
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertNull(kept(vm).secret)
    }

    @Test @Config(qualifiers = "w320dp-h1000dp") fun savingTheSecretClearsIt() = chat { vm, _ ->
        openSecret(vm)
        rule.runOnUiThread { relink(vm) }
        rule.onNodeWithText("Save on server").performClick()
        rule.waitForIdle()
        assertNull(kept(vm).secret)
    }

    @Test fun theAppLockClearsTheSecret() = chat { vm, _ ->
        rule.runOnUiThread { kept(vm).secret = SecretDraft().also { it.secret = secret }; vm.refreshAppLock(needsUnlock = true) }
        assertNull(kept(vm).secret)
    }

    @Test fun leavingTheServerClearsTheSecret() = chat { vm, _ ->
        val held = kept(vm)
        rule.runOnUiThread { held.secret = SecretDraft(); vm.disconnect() }
        assertNull(held.secret)
    }

    @Test fun anotherPaneClearsTheSecret() = chat { vm, _ ->
        val held = kept(vm)
        rule.runOnUiThread { held.secret = SecretDraft(); vm.openPane("p2") }
        assertNull(held.secret)
    }

    @Test @Config(qualifiers = "w320dp-h1000dp") fun aTurnKeepsWaitingForTheModelListAndCancelEndsIt() = chat { vm, page ->
        rule.runOnUiThread { kept(vm).reading = true }
        rule.waitForIdle()
        turn(page)
        rule.onNodeWithText("Reading the model menu…").assertExists()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Reading the model menu…").assertDoesNotExist()
        assertEquals(false, kept(vm).reading)
    }

    @Test @Config(qualifiers = "w320dp-h1000dp") fun aTurnKeepsAMessageOpenFullScreen() = chat { vm, page ->
        rule.runOnUiThread { kept(vm).opened = "A long reply to read" }
        rule.waitForIdle()
        turn(page)
        rule.onNodeWithText("A long reply to read", substring = true).assertExists()
    }

    @Test fun runMenuDefaultsToOpenPaneAndLetsMeChooseAnotherWithoutSending() {
        val pc = Computer()
        val vm = setUp(pc)
        try {
            // Robolectric never idles with a text field inside a dialog. Render the same form in the test window.
            rule.runOnUiThread { relink(vm) }
            rule.setContent { CommandForm(vm, "p1", androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }) {} }
            rule.onNodeWithTag("command-target").assertTextContains("p1", substring = true)
            rule.onNodeWithTag("command-input").performTextInput("pwd && date")
            rule.onNodeWithTag("command-preview").assertTextEquals("pwd && date")
            rule.onNodeWithTag("command-target").performClick()
            rule.onNodeWithTag("command-p2").performClick()
            rule.onNodeWithTag("command-target").assertTextContains("p2", substring = true)
            rule.onNodeWithTag("command-run").assertIsNotFocused()
            rule.onNodeWithText("Recommended").assertDoesNotExist()
            assertTrue(pc.writes.isEmpty())
            assertTrue(pc.inputs.isEmpty())
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun aCommandWithATokenShowsItsExactTextInTheField() {
        val pc = Computer()
        val vm = setUp(pc)
        try {
            rule.runOnUiThread { relink(vm) }
            rule.setContent { CommandForm(vm, "p1", androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }) {} }
            // Token-shaped text is built here so the repository never holds a literal that looks like one.
            val token = "sk-" + "ant" + "-abcde" + "fghij" + "1234567890"
            val command = "curl -H 'Authorization: Bearer $token' https://example.test/x"
            rule.onNodeWithTag("command-input").performTextInput(command)
            // The exact command must be readable before tapping Run, never dots.
            rule.onNodeWithTag("command-input").assert(hasText(command))
            rule.onNodeWithTag("command-preview").assertTextEquals("curl -H 'Authorization: Bearer sk-•••' https://example.test/x")
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun tappingRunAfterThePaneVanishedSaysSoAndRunsNothing() {
        val pc = Computer()
        val vm = setUp(pc)
        try {
            rule.runOnUiThread { relink(vm) }
            rule.setContent { CommandForm(vm, "p1", androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }) {} }
            rule.onNodeWithTag("command-input").performTextInput("pwd")
            // The pane the sheet was opened from is gone by the time Run is tapped.
            rule.runOnUiThread {
                val f = AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (f.get(vm) as MutableState<List<com.billmongan.herdrdroid.herdr.Pane>>).value = emptyList()
            }
            rule.onNodeWithTag("command-run").performClick()
            rule.onNodeWithText("Not run: that pane is gone or moved. Close this and open its chat again.")
                .assertIsDisplayed()
            assertTrue("nothing ran", pc.inputs.isEmpty())
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun runWithNoLinkQueuesTheCommandAndClosesTheSheet() {
        val pc = Computer()
        val vm = setUp(pc)
        var closed = false
        fun down() = rule.runOnUiThread {
            @Suppress("UNCHECKED_CAST")
            (AppViewModel::class.java.getDeclaredField("link\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Link>).value = Link.OFFLINE
        }
        try {
            down()
            rule.setContent { CommandForm(vm, "p1", androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }) { closed = true } }
            rule.onNodeWithTag("command-input").performTextInput("pwd")
            down()
            rule.onNodeWithTag("command-run").performClick()
            rule.runOnIdle {
                assertEquals(listOf("! pwd"), vm.queued.map { it.text })
                assertTrue(closed)
                assertNull(vm.notice)
                assertTrue(pc.writes.isEmpty() && pc.inputs.isEmpty())
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun anotherPaneOnTheOpenServerIsSentThePathWithNoDraft() {
        val pc = Computer()
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.runOnUiThread { vm.sendSecret(target(vm, "p2"), null, secret.toByteArray()) }
            rule.waitUntil(5_000) { pc.writes.any { ".herdrdroid/secrets" in it } }
            rule.runOnIdle {
                val sent = pc.writes.filter { ".herdrdroid/secrets" in it }
                assertEquals(1, sent.size)
                assertTrue(sent[0], sent[0].contains("'agent' 'prompt' 'p2' '/home/u/.herdrdroid/secrets/"))
                assertEquals("", vm.composerDraft("p2"))
                assertFalse("the open pane's box is untouched", vm.composerDraft("p1").contains(".herdrdroid"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun aPaneGoneBeforeTheSaveGetsNothing() {
        val pc = Computer()
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.runOnUiThread {
                val codex = target(vm, "p2")
                val f = AppViewModel::class.java.getDeclaredField("panes\$delegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (f.get(vm) as MutableState<List<Pane>>).value = vm.panes.filter { it.id == "p1" }
                vm.sendSecret(codex, null, secret.toByteArray())
            }
            rule.waitUntil(5_000) { vm.notice != null }
            rule.runOnIdle {
                assertTrue(vm.notice!!, vm.notice!!.contains("nothing was saved"))
                assertTrue(pc.inputs.none { ".herdrdroid/secrets" in it.first })
                assertEquals("", vm.composerDraft("p2"))
                assertFalse(vm.composerDraft("p1").contains(".herdrdroid"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
