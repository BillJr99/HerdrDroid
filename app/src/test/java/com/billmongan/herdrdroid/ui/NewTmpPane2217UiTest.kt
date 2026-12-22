package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * S3 drawer slice (pane-features-PLAN 3.1): the drawer's "New temporary pane" entry appears only when the
 * pinned probe supports it; the picker sheet offers only approved agents, and Create starts exactly one
 * open (a second tap sends nothing). An unsure outcome offers read-only status reconciliation instead of
 * reopening. Fake wire only; no live opens.
 *
 * Run at 320dp width: under Robolectric an AlertDialog with a full-width OutlinedTextField never goes
 * idle at widths of about 340dp and up (robolectric/robolectric#8460), spinning layout frames until
 * Espresso throws AppNotIdleException; at 320dp it idles while keeping every assertion unchanged.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class NewTmpPane2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tmpdrawer", name = "T", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** A fake wire answering probe/open/status scripts in order; anything else stays quiet. */
    private class TmpWire(var probeReply: ExecResult) : Herdr.Commands {
        override val connection: Any? = Any()
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
        val statusReplies = ArrayDeque<ExecResult>()
        var openReply: ExecResult = ExecResult(0, """{"ok":true,"state":"ready","label":"pi-tmp2","tab":"w2:t102","pane":"w2:p102"}""", "")

        override suspend fun bulk(command: String): ExecResult {
            commands += command
            return ExecResult(0, """{"result":{"panes":[]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[]}}
            """.trimMargin(), "")
        }
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            return ExecResult(0, """{"result":{"panes":[]}}""", "")
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            commands += command
            return when {
                " - probe" in command -> probeReply
                " - open " in command -> openReply
                " - status" in command -> if (statusReplies.isNotEmpty()) statusReplies.removeFirst() else ExecResult(0, """{"ok":true,"tmp":[]}""", "")
                else -> ExecResult(0, "", "")
            }
        }
        fun openCommands() = commands.filter { " - open " in it }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun vmWith(wire: TmpWire, extraPanes: List<Pane> = emptyList()): AppViewModel {
        return rule.runOnUiThread {
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, wire))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1")) + extraPanes)
                v.openPane("p1")
            }
        }.also { vm = it }
    }

    private fun probeReply(agents: String) =
        ExecResult(0, """{"ok":true,"launcher":true,"workspace":"w2","agents":[$agents],"tmp":[]}""", "")

    private val mixedAgents = """
        {"name":"pi","model_flag":true,"default_model":"m1"},
        {"name":"copilot","model_flag":true,"default_model":null},
        {"name":"hermes-telegram","model_flag":null,"default_model":null},
        {"name":"omp","model_flag":true,"default_model":null}
    """

    private fun tmpPane(id: String, tabId: String) =
        Pane(id, tabId, "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp2", terminalId = "t-$id")

    private fun waitCondition(cond: () -> Boolean) = rule.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        cond()
    }

    @Test fun supportedProbeShowsEntryAndPickerOpensExactlyOnce() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(tmpPane("pX", "w2:t102"), tmpPane("w2:p102", "w2:t102")))
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithText("＋ New temporary pane").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("New temporary pane").assertIsDisplayed()
        rule.onNodeWithTag("tmpagent-pi").assertIsDisplayed()
        rule.onNodeWithTag("tmpagent-omp").assertIsDisplayed()
        // Excluded agents never appear, even though the fake probe offered them.
        rule.onNodeWithTag("tmpagent-copilot").assertDoesNotExist()
        rule.onNodeWithTag("tmpagent-hermes-telegram").assertDoesNotExist()

        rule.onNodeWithTag("tmp-card").performTextInput("c1")
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle && wire.openCommands().size == 1 }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        val open = wire.openCommands()[0]
        assertTrue(open, open.contains("--agent 'pi'"))
        assertTrue(open, open.contains("--card 'c1'"))
        assertTrue(open, open.contains("--owner 'bill'"))
        // Ready transitions to the verified pane's chat (exact pane ID, not the same-tab decoy) and
        // dismisses the sheet: no duplicate tap is possible.
        rule.onNodeWithText("New temporary pane").assertDoesNotExist()
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
    }

    @Test fun unsupportedProbeHidesTheEntry() {
        val wire = TmpWire(ExecResult(3, """{"ok":false,"phase":"probe","why":"no launcher"}""", ""))
        val v = vmWith(wire)
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) == TmpProbeResult.Unsupported }
        rule.onNodeWithText("＋ New temporary pane").assertDoesNotExist()
        rule.onNodeWithTag("tmpagent-pi").assertDoesNotExist()
    }

    /** 2.2.20: the way on from an opened pane appears beside the status, not where Cancel or Create was. */
    @Test fun cancelAndCreateStayWhereTheyAreWhenThePaneIsOpen() {
        val v = vmWith(TmpWire(probeReply(mixedAgents)))
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithText("＋ New temporary pane").performClick()
        rule.waitForIdle()
        fun places() = listOf(rule.onNodeWithText("Cancel"), rule.onNodeWithTag("tmp-create")).map { it.fetchSemanticsNode().positionOnScreen.y }
        val before = places()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Ready }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed()
        assertEquals(before, places())
    }

    @Test fun readyWithNoMatchingPanePreservesResultAndRetriesNavigation() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire) // no pane with w2:t102/w2:p102 in the target server's inventory
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithText("＋ New temporary pane").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Ready }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        // Unverified: the sheet stays on the visible result, Create is disabled (a second tap sends
        // nothing and preserves Ready), and Open pane retries navigation read-only.
        rule.onNodeWithText("New temporary pane").assertIsDisplayed()
        rule.onNodeWithTag("tmp-status").assertIsDisplayed()
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals("Create must not reopen while Ready is still visible", 1, wire.openCommands().size)
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Ready)
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed().assertIsEnabled()

        // The pane joins the target server's inventory; retrying navigation verifies and transitions.
        rule.runOnUiThread {
            state(v, "panes", listOf(
                Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                tmpPane("w2:p102", "w2:t102"),
            ))
        }
        rule.onNodeWithTag("tmp-open-pane").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
        rule.onNodeWithText("New temporary pane").assertDoesNotExist()
    }

    @Test fun unsureOutcomeOffersReadOnlyReconcileNotReopen() {
        val wire = TmpWire(probeReply(mixedAgents))
        // Open reply is lost/ambiguous (cleanup-failed note): the coordinator stays Unknown and latched.
        wire.openReply = ExecResult(5, """{"ok":false,"phase":"create","why":"cleanup failed: could not close tab w2:t102 (close boom); no recovery row was written for it"}""", "")
        val found = """{"ok":true,"tmp":[{"label":"pi-tmp2","tab":"w2:t102","owner":"bill","card":"c1","live":true}]}"""
        // Status reads in order: baseline (empty), coordinator reconcile (empty: nothing new yet),
        // then the manual Check status read (the late row has landed).
        wire.statusReplies.addAll(listOf(
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, found, ""),
        ))
        val v = vmWith(wire, listOf(tmpPane("w2:p102", "w2:t102")))
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithText("＋ New temporary pane").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-card").performTextInput("c1")
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Unknown }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithTag("tmp-reconcile").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("tmp-reconcile").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertEquals("reconciliation is read-only: still exactly one open", 1, wire.openCommands().size)
        // Found transitions to the pane's chat and dismisses the sheet.
        rule.onNodeWithText("New temporary pane").assertDoesNotExist()
    }

    @Test fun foundWithNoMatchingPaneDisablesCreateAndRetriesNavigationWithoutReopen() {
        val wire = TmpWire(probeReply(mixedAgents))
        wire.openReply = ExecResult(5, """{"ok":false,"phase":"create","why":"cleanup failed: could not close tab w2:t102 (close boom); no recovery row was written for it"}""", "")
        val found = """{"ok":true,"tmp":[{"label":"pi-tmp2","tab":"w2:t102","owner":"bill","card":"c1","live":true}]}"""
        wire.statusReplies.addAll(listOf(
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, found, ""),
        ))
        val v = vmWith(wire) // no matching pane in inventory yet when Found arrives
        rule.setContent { SessionDrawer(v) }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithText("＋ New temporary pane").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-card").performTextInput("c1")
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Unknown }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithTag("tmp-reconcile").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Found }
        rule.waitForIdle()
        assertEquals("reconciliation is read-only: still one open", 1, wire.openCommands().size)

        // Found without a matching pane preserves Found, disables Create (repeated tap sends nothing),
        // and exposes read-only Open pane retry.
        rule.onNodeWithText("New temporary pane").assertIsDisplayed()
        rule.onNodeWithTag("tmp-status").assertIsDisplayed()
        rule.onNodeWithTag("tmp-create").assertIsDisplayed().assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals("Create must not reopen while Found is still visible", 1, wire.openCommands().size)
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Found)
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed().assertIsEnabled()

        // Once the pane appears in inventory, Open pane verifies and transitions with no extra open.
        rule.runOnUiThread {
            state(v, "panes", listOf(
                Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                tmpPane("w2:p102", "w2:t102"),
            ))
        }
        rule.onNodeWithTag("tmp-open-pane").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
        rule.onNodeWithText("New temporary pane").assertDoesNotExist()
    }

    @Test fun sendModeInvokesOnOpenAndSendOnceLatchesRapidDuplicateAndNeverCallsVmOpen() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire)
        val selections = mutableListOf<TmpSendSelection>()
        var dismissed = 0
        rule.setContent {
            NewTmpPaneDialog(
                vm = v,
                serverId = server.id,
                serverLabel = server.label,
                sendPreview = "line 1\nline 2\nline 3\nline 4",
                onOpenAndSend = { selections += it },
            ) { dismissed += 1 }
        }
        rule.waitForIdle()
        // Read-only preview (first 3 lines + normalized summary); Create button is replaced by Open and send.
        rule.onNodeWithTag("tmp-send-preview").assertIsDisplayed()
        rule.onNodeWithTag("tmp-send-message").assertIsDisplayed()
        rule.onNodeWithText("line 1\nline 2\nline 3").assertIsDisplayed()
        rule.onNodeWithText("line 4", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Agent: pi").assertIsDisplayed()
        rule.onNodeWithText("Model: Default").assertIsDisplayed()
        rule.onNodeWithText("Card: -").assertIsDisplayed()
        rule.onNodeWithTag("tmp-send-button").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithText("Open and send").assertIsDisplayed()
        rule.onNodeWithTag("tmp-create").assertDoesNotExist()

        // Clicking the read-only preview does nothing.
        rule.onNodeWithTag("tmp-send-preview").performClick()
        rule.waitForIdle()
        assertEquals(0, wire.openCommands().size)
        assertTrue(selections.isEmpty())

        // Trimmed model and whitespace-only card normalize identically to Create.
        rule.onNodeWithTag("tmp-model").performTextInput("  m2  ")
        rule.onNodeWithTag("tmp-card").performTextInput("   ")
        rule.waitForIdle()
        rule.onNodeWithText("Model: m2").assertIsDisplayed()
        rule.onNodeWithText("Card: -").assertIsDisplayed()

        // First tap latches locally and calls onOpenAndSend once without calling vm.openTmpPane.
        val button = rule.onNodeWithTag("tmp-send-button").fetchSemanticsNode()
        val action = checkNotNull(button.config[SemanticsActions.OnClick].action)
        rule.runOnUiThread {
            action.invoke()
            action.invoke() // rapid duplicate click before recomposition
        }
        rule.waitForIdle()
        assertEquals(listOf(TmpSendSelection("pi", "m2", "-")), selections)
        assertEquals("send mode must never call vm.openTmpPane directly", 0, wire.openCommands().size)
        assertEquals("caller owns dismissal", 0, dismissed)
        rule.onNodeWithTag("tmp-send-button").assertIsNotEnabled()
        rule.onNodeWithTag("tmp-send-button").performClick()
        rule.onNodeWithTag("tmpagent-omp").performClick()
        rule.waitForIdle()
        assertEquals(listOf(TmpSendSelection("pi", "m2", "-")), selections)
        assertEquals(0, wire.openCommands().size)

        // Cached inventory updates never re-invoke onOpenAndSend or auto-dismiss.
        rule.runOnUiThread {
            state(v, "panes", listOf(
                Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                tmpPane("w2:p102", "w2:t102"),
            ))
        }
        rule.waitForIdle()
        assertEquals(listOf(TmpSendSelection("pi", "m2", "-")), selections)
        assertEquals(0, dismissed)
        assertEquals(0, wire.openCommands().size)
    }

    @Test fun sendModeReconcileWithCachedTargetRequiresExplicitNavigationAndNeverSends() {
        val wire = TmpWire(probeReply(mixedAgents))
        wire.openReply = ExecResult(5, """{"ok":false,"phase":"create","why":"cleanup failed: could not close tab w2:t102 (close boom); no recovery row was written for it"}""", "")
        val found = """{"ok":true,"tmp":[{"label":"pi-tmp2","tab":"w2:t102","owner":"bill","card":"-","live":true}]}"""
        wire.statusReplies.addAll(listOf(
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, found, ""),
        ))
        val v = vmWith(wire, listOf(tmpPane("w2:p102", "w2:t102")))
        val selections = mutableListOf<TmpSendSelection>()
        val sendMode = mutableStateOf(false)
        setContentSeedThenSend(v, selections, sendMode) { NewTmpPaneDialog(v, server.id, server.label) {} }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-create").assertIsEnabled().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Unknown }
        rule.runOnUiThread { sendMode.value = true }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-reconcile").assertIsDisplayed().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Found }
        rule.waitForIdle()
        assertTrue(selections.isEmpty())
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
        assertTrue(selections.isEmpty())
        assertEquals(1, wire.openCommands().size)
    }

    /**
     * One setContent per test (AndroidComposeUiTest forbids a second): a create-mode sheet
     * seeds the unresolved state, then a fresh keyed send sheet mounts over it with no latch.
     */
    private fun setContentSeedThenSend(
        v: AppViewModel,
        selections: MutableList<TmpSendSelection>,
        sendMode: MutableState<Boolean>,
        seed: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        rule.setContent {
            if (sendMode.value) {
                androidx.compose.runtime.key("send") {
                    NewTmpPaneDialog(
                        vm = v,
                        serverId = server.id,
                        serverLabel = server.label,
                        sendPreview = "run check",
                        onOpenAndSend = { selections += it },
                    ) {}
                }
            } else {
                androidx.compose.runtime.key("create") { seed() }
            }
        }
    }

    /**
     * Ready (including when the matching pane later enters cached inventory) never triggers
     * onOpenAndSend or a second open, and read-only Open pane recovery still navigates safely.
     */
    @Test fun sendModeSemanticsClickInUnresolvedReadyOpensNothing() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire)
        val selections = mutableListOf<TmpSendSelection>()
        val sendMode = mutableStateOf(false)
        setContentSeedThenSend(v, selections, sendMode) { NewTmpPaneDialog(v, server.id, server.label) {} }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Ready }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        rule.runOnUiThread { sendMode.value = true }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-send-button").assertIsNotEnabled()
        val button = rule.onNodeWithTag("tmp-send-button").fetchSemanticsNode()
        val action = checkNotNull(button.config[SemanticsActions.OnClick].action) { "disabled button must still carry its OnClick action" }
        rule.runOnUiThread { action.invoke() }
        rule.waitForIdle()
        assertEquals("semantics click must not reopen while Ready is visible", 1, wire.openCommands().size)
        assertTrue("Ready must never invoke onOpenAndSend", selections.isEmpty())
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Ready)

        // Even when the pane enters cached inventory, send mode never invokes onOpenAndSend;
        // explicit read-only Open pane navigates without calling onOpenAndSend or reopening.
        rule.runOnUiThread {
            state(v, "panes", listOf(
                Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                tmpPane("w2:p102", "w2:t102"),
            ))
        }
        rule.waitForIdle()
        assertTrue("cached inventory arrival must not trigger onOpenAndSend", selections.isEmpty())
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Ready)
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertTrue(selections.isEmpty())
        assertEquals(1, wire.openCommands().size)
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
    }

    /**
     * Found (including after Check status reconcile and with matching pane in cached inventory)
     * never invokes onOpenAndSend or reopens, while read-only Open pane recovery still works.
     */
    @Test fun sendModeSemanticsClickInUnresolvedFoundOpensNothing() {
        val wire = TmpWire(probeReply(mixedAgents))
        wire.openReply = ExecResult(5, """{"ok":false,"phase":"create","why":"cleanup failed: could not close tab w2:t102 (close boom); no recovery row was written for it"}""", "")
        val found = """{"ok":true,"tmp":[{"label":"pi-tmp2","tab":"w2:t102","owner":"bill","card":"-","live":true}]}"""
        wire.statusReplies.addAll(listOf(
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, """{"ok":true,"tmp":[]}""", ""),
            ExecResult(0, found, ""),
        ))
        val v = vmWith(wire)
        val selections = mutableListOf<TmpSendSelection>()
        val sendMode = mutableStateOf(false)
        setContentSeedThenSend(v, selections, sendMode) { NewTmpPaneDialog(v, server.id, server.label) {} }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Unknown }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        rule.onNodeWithTag("tmp-reconcile").performClick()
        waitCondition { v.tmpOpenStateFor(server.id) is TmpOpenState.Found }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        rule.runOnUiThread { sendMode.value = true }
        rule.waitForIdle()
        assertTrue(selections.isEmpty())
        rule.onNodeWithTag("tmp-send-button").assertIsNotEnabled()
        val button = rule.onNodeWithTag("tmp-send-button").fetchSemanticsNode()
        val action = checkNotNull(button.config[SemanticsActions.OnClick].action) { "disabled button must still carry its OnClick action" }
        rule.runOnUiThread { action.invoke() }
        rule.waitForIdle()
        assertEquals("semantics click must not reopen while Found is visible", 1, wire.openCommands().size)
        assertTrue("Found must never invoke onOpenAndSend", selections.isEmpty())
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Found)

        // Matching pane in cached inventory still never triggers onOpenAndSend; Open pane navigates read-only.
        rule.runOnUiThread {
            state(v, "panes", listOf(
                Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"),
                tmpPane("w2:p102", "w2:t102"),
            ))
        }
        rule.waitForIdle()
        assertTrue(selections.isEmpty())
        assertTrue(v.tmpOpenStateFor(server.id) is TmpOpenState.Found)
        rule.onNodeWithTag("tmp-open-pane").assertIsDisplayed().performClick()
        waitCondition { v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertTrue(selections.isEmpty())
        assertEquals(1, wire.openCommands().size)
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
    }

    @Test fun createModeLeavesSendUiHiddenAndOpensNormally() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(tmpPane("w2:p102", "w2:t102")))
        var dismissed = 0
        rule.setContent { NewTmpPaneDialog(v, server.id, server.label) { dismissed += 1 } }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-create").assertIsDisplayed()
        rule.onNodeWithTag("tmp-send-button").assertDoesNotExist()
        rule.onNodeWithTag("tmp-send-preview").assertDoesNotExist()
        rule.onNodeWithTag("tmp-create").assertIsEnabled().performClick()
        waitCondition { wire.openCommands().size == 1 && v.tmpOpenStateFor(server.id) == TmpOpenState.Idle }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
        assertEquals("w2:p102", rule.runOnIdle { (v.screen as? Screen.Agent)?.paneId })
        assertEquals(1, dismissed)
    }
}
