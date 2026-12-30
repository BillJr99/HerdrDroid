package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaHold
import com.billmongan.herdrdroid.herdr.Status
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
import java.time.Instant

/**
 * dispatch-recovery-1229: the New temporary pane sheet's opt-in ordered fallback. Off by default the
 * sheet behaves exactly as before, including opening a held agent by hand. When the switch is on, a
 * held chosen agent is never opened: the first eligible backup is offered for an explicit
 * confirmation, Use only selects it, and the next Create opens it once through the VM. No held group
 * and no explicit free-route hold is ever bypassed, and no automatic switch or retry happens. Fake
 * wire only; no live opens.
 *
 * Run at 320dp width for the same Robolectric dialog idle reason as NewTmpPane2217UiTest.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class NewTmpFallback1229UiTest {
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
                else -> ExecResult(0, """{"ok":true,"tmp":[]}""", "")
            }
        }
        fun openCommands() = commands.filter { " - open " in it }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as androidx.compose.runtime.MutableState<Any?>).value = value }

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

    private val withCodex = """
        {"name":"pi","model_flag":true,"default_model":"m1"},
        {"name":"codex","model_flag":true,"default_model":null},
        {"name":"omp","model_flag":true,"default_model":null}
    """

    /** A held pane on the target server: [agent] is the reported agent, [tabLabel] its tab label. */
    private fun heldPane(id: String, tabId: String, agent: String, tabLabel: String): Pane =
        Pane(id, tabId, "w2", agent, Status.IDLE, "", "/fixture", tabLabel = tabLabel, quotaHold = PaneQuotaHold(null, Instant.now()))

    private fun waitCondition(cond: () -> Boolean) = rule.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        cond()
    }

    private fun openSheet(v: AppViewModel) {
        rule.setContent { NewTmpPaneDialog(v, server.id, server.label) {} }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.waitForIdle()
    }

    @Test fun optInOffStillOpensAHeldChosenAgent() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").assertIsDisplayed()
        rule.onNodeWithTag("tmp-fallback").assertDoesNotExist()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { wire.openCommands().size == 1 }
        assertTrue(wire.openCommands()[0].contains("--agent 'pi'"))
    }

    @Test fun optInOnBlocksAHeldAgentAndOpensTheConfirmedBackupOnce() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        rule.waitForIdle()
        assertEquals("a held agent must not be opened", 0, wire.openCommands().size)
        rule.onNodeWithTag("tmp-fallback").assertIsDisplayed()
        rule.onNodeWithText("pi is held. Use omp instead?").assertIsDisplayed()

        rule.onNodeWithTag("tmp-use-fallback").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-fallback").assertDoesNotExist()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { wire.openCommands().size == 1 }
        assertTrue(wire.openCommands()[0].contains("--agent 'omp'"))
    }

    private fun clickAction(tag: String) =
        checkNotNull(rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsActions.OnClick].action)

    private fun offerBackup(wire: TmpWire): AppViewModel {
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.onNodeWithTag("tmp-create").performClick()
        rule.onNodeWithTag("tmp-use-fallback").assertExists()
        return v
    }

    private fun holdBeforeTap(tag: String) {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = offerBackup(wire)
        if (tag == "tmp-create") rule.onNodeWithTag("tmp-use-fallback").performClick()
        val tap = clickAction(tag)
        rule.runOnUiThread {
            state(v, "panes", v.panes + heldPane("p3", "w2:t4", "omp", "omp-tmp1"))
            tap()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-fallback-note").assertExists()
        assertEquals(0, wire.openCommands().size)
    }

    @Test fun holdBeforeUseInvalidatesTheOffer() = holdBeforeTap("tmp-use-fallback")

    @Test fun holdAfterUsePreventsCreation() = holdBeforeTap("tmp-create")

    @Test fun withdrawnProbePreventsCreationAfterUse() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = offerBackup(wire)
        rule.onNodeWithTag("tmp-use-fallback").performClick()
        val tap = clickAction("tmp-create")
        rule.runOnUiThread {
            state(v, "tmpProbeResult", TmpProbeResult.Unsupported)
            tap()
        }
        rule.waitForIdle()
        assertEquals(0, wire.openCommands().size)
    }

    @Test fun rapidCreateTapsOpenOnlyOnce() {
        val wire = TmpWire(probeReply(mixedAgents))
        offerBackup(wire)
        rule.onNodeWithTag("tmp-use-fallback").performClick()
        val tap = clickAction("tmp-create")
        rule.runOnUiThread { tap(); tap() }
        waitCondition { wire.openCommands().isNotEmpty() }
        rule.waitForIdle()
        assertEquals(1, wire.openCommands().size)
    }

    @Test fun cancellingTheFallbackOpensNothing() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-fallback").assertIsDisplayed()
        rule.onNodeWithTag("tmp-cancel-fallback").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-fallback").assertDoesNotExist()
        assertEquals("cancelling must not open anything", 0, wire.openCommands().size)
    }

    @Test fun optInOnWithNothingHeldOpensDirectly() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire)
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        waitCondition { wire.openCommands().size == 1 }
        assertTrue(wire.openCommands()[0].contains("--agent 'pi'"))
        rule.onNodeWithTag("tmp-fallback").assertDoesNotExist()
    }

    @Test fun optInOnWithEveryBackupHeldOffersNothingAndOpensNothing() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1"), heldPane("p3", "w2:t4", "omp", "omp-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        rule.waitForIdle()
        assertEquals(0, wire.openCommands().size)
        rule.onNodeWithTag("tmp-fallback").assertDoesNotExist()
        rule.onNodeWithTag("tmp-fallback-note").assertIsDisplayed()
        rule.onNodeWithText("No eligible backup. Check the selection again.").assertIsDisplayed()
    }

    @Test fun groupHoldSkipsTheHeldGroupAndOffersTheNextBackup() {
        val wire = TmpWire(probeReply(withCodex))
        val v = vmWith(wire, listOf(heldPane("p2", "w2:t3", "pi", "pi-tmp1"), heldPane("p3", "w2:t4", "codex-tmp1", "codex-tmp1")))
        openSheet(v)
        rule.onNodeWithTag("tmp-fallback-optin").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-create").performClick()
        rule.waitForIdle()
        assertEquals(0, wire.openCommands().size)
        rule.onNodeWithText("pi is held. Use omp instead?").assertIsDisplayed()
    }

    @Test fun sendModeHidesTheFallbackOptIn() {
        val wire = TmpWire(probeReply(mixedAgents))
        val v = vmWith(wire)
        rule.setContent { NewTmpPaneDialog(v, server.id, server.label, onOpenAndSend = {}) {} }
        waitCondition { v.tmpProbeFor(server.id) is TmpProbeResult.Supported }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-send-button").assertIsDisplayed()
        rule.onNodeWithTag("tmp-fallback-optin").assertDoesNotExist()
        rule.onNodeWithTag("tmp-create").assertDoesNotExist()
    }
}
