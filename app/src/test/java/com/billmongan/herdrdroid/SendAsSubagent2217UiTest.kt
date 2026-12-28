package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.SubagentTemplates
import com.billmongan.herdrdroid.herdr.UsageOverlay
import com.billmongan.herdrdroid.herdr.isClaudeWriteInChoice
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.AgentScreen
import com.billmongan.herdrdroid.ui.SEND_AS_SUBAGENT_ITEM
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.17: "Send as subagent" in the composer "⋯" menu, on every agent tab, through the normal send path. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class SendAsSubagent2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    private class Computer(
        val agent: String?,
        val paneStatus: Status = Status.IDLE,
        @Volatile var blockInputLine: Boolean = false,
    ) : Herdr.Commands {
        override val connection: Any? = Any()
        val writes = mutableListOf<String>()
        private val agentJson = if (agent == null) "null" else "\"$agent\""
        private val statusJson = if (paneStatus == Status.NEEDS_YOU) "blocked" else "idle"
        private val p = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab-p1","agent":$agentJson,"agent_status":"$statusJson","cwd":"/fixture","terminal_id":"t-p1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$p]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            if (command.contains("send-") || command.contains("'agent' 'prompt'")) writes += command
            if (command.endsWith("'pane' 'get' 'p1'")) return ExecResult(0, """{"result":{"pane":$p}}""", "")
            if (command.contains("'pane' 'read'")) return ExecResult(0, if (blockInputLine) "──\n❯ typed at the computer\n──" else "──\n❯ \n──", "")
            return ExecResult(0, "", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, "", "")
    }

    private fun setUp(pc: Computer): AppViewModel {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(id = "sub-fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
        fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        fun <T> state(name: String) = field("$name\$delegate").get(vm) as MutableState<T>
        rule.runOnUiThread {
            field("herdr").set(vm, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, pc))
            state<Server?>("current").value = server
            state<Link>("link").value = Link.CONNECTED
            state<List<Pane>>("panes").value = listOf(Pane("p1", "tab-p1", "w1", pc.agent, pc.paneStatus, "", "/fixture", tabLabel = pc.agent ?: "shell", terminalId = "t-p1"))
            field("lastWorkAt").setLong(vm, Long.MAX_VALUE)
            field("lastPreviewsAt").setLong(vm, Long.MAX_VALUE)
            field("readers").set(vm, emptySet<String>())
            vm.holdReconnectForTest()
            vm.openPane("p1")
        }
        return vm
    }

    private fun waitFor(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(50)
            if (rule.runOnIdle { done() }) return
            Thread.sleep(10)
        }
        fail("timed out")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> vmState(vm: AppViewModel, name: String): MutableState<T> =
        AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<T>

    private fun relink(vm: AppViewModel) {
        vmState<Link>(vm, "link").value = Link.CONNECTED
    }

    private fun itemOn(agent: String) {
        val vm = setUp(Computer(agent))
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).assertExists()
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun claudeTabHasIt() = itemOn("claude")
    @Test fun codexTabHasIt() = itemOn("codex")
    @Test fun grokTabHasIt() = itemOn("grok")
    @Test fun museTabHasIt() = itemOn("muse")
    @Test fun vibeTabHasIt() = itemOn("vibe")
    @Test fun ompTabHasIt() = itemOn("omp")
    @Test fun piTabHasIt() = itemOn("pi")
    @Test fun opencodeTabHasIt() = itemOn("opencode")
    @Test fun agyTabHasIt() = itemOn("agy")
    @Test fun kiroTabHasIt() = itemOn("kiro")
    @Test fun hermesTabHasIt() = itemOn("hermes")
    @Test fun copilotTabHasIt() = itemOn("copilot")

    @Test fun aTypedMessageGoesOutWrappedThroughTheNormalSendAndTheBoxClears() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Summarize the README")
            rule.onNodeWithText("⋯").performClick()
            // Reads that go past the fake mark the link lost; the send needs it up when it starts.
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            try { waitFor { pc.writes.any { "'agent' 'prompt' 'p1'" in it } || pc.writes.any { "send-text" in it } } } catch (e: AssertionError) {
                throw AssertionError("draft=${vm.composerDraft("p1")} notice=${vm.notice} writes=${pc.writes} log=${com.billmongan.herdrdroid.diag.DiagLog.text().takeLast(1500)}", e)
            }
            rule.runOnIdle {
                val sent = pc.writes.first { "'agent' 'prompt' 'p1'" in it || "send-text" in it }
                assertTrue(sent, sent.contains("Agent tool"))
                assertTrue(sent, sent.contains("Summarize the README"))
                assertTrue(sent, sent.contains("TASK BEGINS (id "))
                assertTrue(sent, sent.contains(SubagentTemplates.REPLY_LINE))
                assertEquals("", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun anEmptyBoxSendsNothingAndSaysWhy() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals(SubagentTemplates.blockedReason(""), vm.notice)
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun aSlashCommandIsNotWrapped() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("/model")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals("/model", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun h1_refusedSendPreservesOriginalDraftWithoutWrapping() {
        val pc = Computer("hermes")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Check build status")
            rule.runOnUiThread {
                val rearm = AppViewModel::class.java.getDeclaredMethod(
                    "rearmHermesRebindHold", String::class.java, String::class.java, Pane::class.java
                ).apply { isAccessible = true }
                rearm.invoke(vm, "sub-fixture|p1", "p1", vm.pane("p1"))
                assertTrue(vm.hermesUnconfirmed("p1"))
            }
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals("Check build status", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun h1_backgroundDrawerOverlayPreservesDraftAndNeverPastes() {
        val pc = Computer("opencode")
        val vm = setUp(pc)
        try {
            val drawerScreen = "Subagents  Shell  Terminals\nesc  show inactive  ctrl+a  tabs"
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.runOnUiThread {
                vmState<String>(vm, "paneTextPane").value = "p1"
                vmState<String?>(vm, "paneReadProblem").value = null
                vmState<String>(vm, "paneText").value = drawerScreen
            }
            rule.onNode(hasSetTextAction()).performTextInput("Investigate logs")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals("Investigate logs", vm.composerDraft("p1"))
            }
            rule.onNodeWithText("Show terminal").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("Terminal note")
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue("Background drawer must block terminal paste from Send as subagent", pc.writes.isEmpty())
            }
            rule.onNode(hasSetTextAction()).assertTextEquals("Terminal note")
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun h1_openWriteInQuestionQueuesTheWrappedTaskAndClearsTheDraft() {
        val pc = Computer("claude", paneStatus = Status.NEEDS_YOU)
        val vm = setUp(pc)
        try {
            val askScreen = checkNotNull(javaClass.getResource("/captures/claude-2214-composer/question.txt")).readText().trimEnd()
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.runOnUiThread {
                vmState<String>(vm, "paneTextPane").value = "p1"
                vmState<String?>(vm, "paneReadProblem").value = null
                vmState<String>(vm, "paneText").value = askScreen
                vmState<AppViewModel.CardTarget?>(vm, "paneTextTarget").value = vm.cardTarget("p1")
                val card = vm.questionCardFor("p1", vm.cardParse("p1", askScreen), "Claude", askScreen)
                val confirmed = checkNotNull(vm.confirmedComposerQuestion(card, preview = false))
                assertTrue(confirmed.choices.any { confirmed.isClaudeWriteInChoice(it) })
            }
            rule.onNode(hasSetTextAction()).performTextInput("Audit the parser")
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertNull("Open write-in question must not be answered via Send as subagent", vm.chatAnswerDraft("sub-fixture", "p1"))
                assertEquals("", vm.composerDraft("p1"))
                val queued = vm.queued.single()
                val id = queued.text.substringAfter("TASK BEGINS (id ").substringBefore(")")
                assertEquals(SubagentTemplates.wrap("claude", "Audit the parser", id), queued.text)
                assertEquals(vm.pane("p1"), queued.occupant)
                assertTrue(pc.writes.isEmpty())
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun m1_pendingUploadOrAttachedFileBlocksSubagentAndKeepsDraft() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Check report")
            rule.runOnUiThread { vmState<Boolean>(vm, "uploading").value = true }
            rule.onNodeWithText("…").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertEquals("Check report", vm.composerDraft("p1"))
                assertEquals(SubagentTemplates.blockedReason("Check report", hasPendingAttachment = true), vm.notice)
            }

            rule.runOnUiThread {
                vmState<Boolean>(vm, "uploading").value = false
                vmState<AppViewModel.AttachedPath?>(vm, "attachedPath").value =
                    AppViewModel.AttachedPath("sub-fixture", "p1", "/home/fixture/.herdrdroid/inbox/doc.txt")
                val directRoute = vm.sendAsSubagent(
                    pane = vm.pane("p1"),
                    rawText = "Check report",
                    liveQuestion = null,
                    terminalView = false,
                    displayedServer = "sub-fixture",
                )
                assertEquals(AppViewModel.ComposerRoute.NONE, directRoute)
                assertTrue(pc.writes.isEmpty())
                assertEquals("Check report", vm.composerDraft("p1"))
            }

            // Composition transfers attachedPath into the message box via withAttachment; Send as subagent must still block.
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(pc.writes.isEmpty())
                assertTrue(vm.composerDraft("p1").contains("/home/fixture/.herdrdroid/inbox/doc.txt"))
                assertTrue(vm.notice.orEmpty().contains("Attachments cannot be sent as a subagent task"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun m2_plainShellPaneHidesItemAndRefusesDirectSubagentSend() {
        val pc = Computer(null)
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("echo hi")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).assertDoesNotExist()
            rule.runOnUiThread {
                val route = vm.sendAsSubagent(
                    pane = vm.pane("p1"),
                    rawText = "echo hi",
                    liveQuestion = null,
                    terminalView = false,
                    displayedServer = "sub-fixture",
                )
                assertEquals(AppViewModel.ComposerRoute.NONE, route)
                assertTrue(pc.writes.isEmpty())
                assertEquals("echo hi", vm.composerDraft("p1"))
                assertEquals(SubagentTemplates.blockedReason("echo hi", isAgentPane = false), vm.notice)
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun bangCommandIsNotWrapped() {
        val bangPc = Computer("claude")
        val bangVm = setUp(bangPc)
        try {
            rule.setContent { AgentScreen(bangVm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("!git status")
            rule.onNodeWithText("⋯").performClick()
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue(bangPc.writes.isEmpty())
                assertEquals("!git status", bangVm.composerDraft("p1"))
                assertEquals(SubagentTemplates.blockedReason("!git status"), bangVm.notice)
            }
        } finally {
            rule.runOnUiThread { bangVm.clearForTest() }
        }
    }

    @Test fun fallbackAgentWrapsCleanly() {
        val piPc = Computer("pi")
        val piVm = setUp(piPc)
        try {
            rule.setContent { AgentScreen(piVm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Inspect tests")
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(piVm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            waitFor { piPc.writes.any { "send-text" in it || "'agent' 'prompt' 'p1'" in it } }
            rule.runOnIdle {
                val sent = piPc.writes.first { "send-text" in it || "'agent' 'prompt' 'p1'" in it }
                assertTrue(sent, sent.contains("fresh subagent"))
                assertTrue(sent, sent.contains("Inspect tests"))
                assertEquals("", piVm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { piVm.clearForTest() }
        }
    }

    @Test fun normalSendRemainsUnchanged() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Plain hello")
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithContentDescription("Send").performClick()
            waitFor { pc.writes.any { "'agent' 'prompt' 'p1'" in it || "send-text" in it } }
            rule.runOnIdle {
                val sent = pc.writes.first { "'agent' 'prompt' 'p1'" in it || "send-text" in it }
                assertTrue(sent, sent.contains("Plain hello"))
                assertFalse(sent, sent.contains("TASK BEGINS"))
                assertEquals("", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun pendingRowRemovalRecoversRawDraftAndRetryWrapsOnlyOnce() {
        val pc = Computer("claude", blockInputLine = true)
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Summarize the README")
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()

            waitFor { vm.removableSendsFor("p1").any { it.waiting } }
            rule.runOnIdle {
                assertTrue("held send must not write yet", pc.writes.isEmpty())
                assertEquals("while pending row is up, composer draft stays suppressed", "", vm.composerDraft("p1"))
            }

            rule.runOnUiThread {
                vm.removableSendsFor("p1").forEach { vm.dismissPending(it.id) }
            }
            rule.runOnIdle {
                assertEquals("Summarize the README", vm.composerDraft("p1"))
                assertFalse(vm.composerDraft("p1").contains("TASK BEGINS"))
            }

            pc.blockInputLine = false
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()

            waitFor { pc.writes.any { "'agent' 'prompt' 'p1'" in it || "send-text" in it } }
            rule.runOnIdle {
                val sent = pc.writes.single { "'agent' 'prompt' 'p1'" in it || "send-text" in it }
                assertTrue(sent, sent.contains("Summarize the README"))
                assertEquals(1, Regex("TASK BEGINS \\(id ").findAll(sent).count())
                assertEquals(1, Regex("TASK ENDS \\(id ").findAll(sent).count())
                vm.removableSendsFor("p1").forEach { vm.dismissPending(it.id) }
                assertEquals("", vm.composerDraft("p1"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun usagePanelBlocksSubagentAndHoldsExactDraft() {
        val pc = Computer("grok")
        val vm = setUp(pc)
        try {
            // The synthetic grok usage dialog (GrokUsageDialog214Test's fixture), opened in this pane:
            // openUsage is set exactly as the pane-read pipeline sets it, at the current visit, for the
            // pane's own agent and client, so AgentScreen's usageBlocksInput is genuinely true.
            val dialog = checkNotNull(javaClass.getResource("/screens/grok/reconstructed-1.0.92/usage-dialog.txt")).readText()
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.onNode(hasSetTextAction()).performTextInput("Check the usage")
            // The pane-read pipeline is what marks this overlay live: hold the link up through it
            // and keep the entered text in the box, so the overlay binds to this exact pane/visit.
            rule.runOnUiThread { relink(vm) }
            rule.runOnUiThread {
                val chatVisit = AppViewModel::class.java.getDeclaredField("chatVisit").apply { isAccessible = true }.get(vm)
                val visit = chatVisit.javaClass.getDeclaredField("revision").apply { isAccessible = true }.getLong(chatVisit)
                val client = AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }.get(vm) as Herdr
                vmState<String>(vm, "paneTextPane").value = "p1"
                vmState<String?>(vm, "paneReadProblem").value = null
                vmState<String>(vm, "paneText").value = dialog
                vmState<AppViewModel.OpenUsage?>(vm, "openUsage").value =
                    AppViewModel.OpenUsage("sub-fixture", "p1", visit, client, "grok", UsageOverlay("occ", dialog), client.connectionIdentity)
                assertNotNull("fixture must be a live usage overlay", vm.usageOverlayFor("p1"))
            }
            rule.onNodeWithText("⋯").performClick()
            rule.runOnIdle { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            rule.runOnIdle {
                assertTrue("usage panel must emit no terminal writes: ${pc.writes}", pc.writes.isEmpty())
                assertEquals("Check the usage", vm.composerDraft("p1"))
                assertTrue(vm.notice.orEmpty().contains("Close the open panel"))
            }
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun cleanTerminalSendsWrappedOnceAndClearsLocalInput() {
        val pc = Computer("claude")
        val vm = setUp(pc)
        try {
            rule.setContent { AgentScreen(vm, "p1", readScreen = {}) }
            rule.runOnUiThread {
                vmState<String>(vm, "paneTextPane").value = "p1"
                vmState<String?>(vm, "paneReadProblem").value = null
                vmState<String>(vm, "paneText").value = "❯ \n"
            }
            // Full Terminal through the real idle-pane overflow entry (TerminalSendUi2215Test:92-93):
            // "More" then "Terminal view" flips fullTerminal, so the composer is the terminal draft
            // and Send as subagent routes terminalView=true. Keep the link up.
            rule.onNodeWithContentDescription("More").performClick()
            rule.onNodeWithText("Terminal view").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNode(hasSetTextAction()).performTextInput("Terminal task")
            rule.onNodeWithText("⋯").performClick()
            rule.runOnUiThread { relink(vm) }
            rule.onNodeWithText(SEND_AS_SUBAGENT_ITEM).performClick()
            waitFor { pc.writes.any { "'agent' 'prompt' 'p1'" in it || "send-text" in it } }
            rule.runOnIdle {
                val sent = pc.writes.filter { "'agent' 'prompt' 'p1'" in it || "send-text" in it }
                assertEquals("exactly one wrapped send goes out: ${pc.writes}", 1, sent.size)
                assertTrue(sent[0], sent[0].contains("TASK BEGINS (id "))
                assertTrue(sent[0], sent[0].contains("Terminal task"))
                assertTrue(sent[0], sent[0].contains(SubagentTemplates.REPLY_LINE))
            }
            rule.onNodeWithText("Terminal task").assertDoesNotExist()
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
