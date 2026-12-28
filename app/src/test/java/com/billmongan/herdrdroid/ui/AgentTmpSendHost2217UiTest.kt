package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.TmpSendOutcome
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOpenState
import com.billmongan.herdrdroid.holdReconnectForTest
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
import org.robolectric.annotation.Config

/**
 * S5 sibling host slice (PLAN 3.4): AgentTmpSendHost wraps the send-mode NewTmpPaneDialog for one
 * captured TmpSendOrigin and delegates once through the typed callback. No AgentScreen or VM wiring
 * exists yet, so the flow is a recording fake here: Sent clears open state and dismisses, a stale
 * origin dismisses without delegating, and Refused/Found/Uncertain stay open for read-only recovery
 * with the draft text untouched (the real flow owns any draft clear or registration).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class AgentTmpSendHost2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tmpdrawer", name = "T", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")
    private val origin = TmpSendOrigin(
        serverId = server.id, serverLabel = server.label, paneId = "p1",
        ownerLabel = "pi", text = "please run the audit",
    )
    private val ready = TmpOpenState.Ready("pi-tmp2", "w2:t102", "w2:p102")
    private val target = Pane("w2:p102", "w2:t102", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp2", terminalId = "t102")

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** A quiet fake wire: probe supported, pane/get answers the seeded panes, nothing is sent. */
    private class QuietWire : Herdr.Commands {
        override val connection: Any? = Any()
        val commands = java.util.Collections.synchronizedList(mutableListOf<String>())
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
                " - probe" in command -> ExecResult(0, """{"ok":true,"launcher":true,"workspace":"w2","agents":[{"name":"pi","model_flag":true,"default_model":"m1"}],"tmp":[]}""", "")
                " - status" in command -> ExecResult(0, """{"ok":true,"tmp":[]}""", "")
                else -> ExecResult(0, "", "")
            }
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun vmWith(wire: QuietWire): AppViewModel =
        rule.runOnUiThread {
            com.billmongan.herdrdroid.DraftSeal.seal = { it }
            com.billmongan.herdrdroid.DraftSeal.open = { it }
            AppViewModel(app).also { v ->
                field(v, "herdr").set(v, Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, wire))
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1")))
                v.openPane("p1")
                v.setComposerDraft("p1", "please run the audit")
            }
        }.also { vm = it }

    private fun waitCondition(cond: () -> Boolean) = rule.waitUntil(5_000) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        cond()
    }

    /** It may have gone, so the sheet stays with its draft and the same tap can't send it twice. */
    @Test fun aSendThatBreaksIsSaidAndCannotBeTappedTwice() {
        val v = vmWith(QuietWire())
        val refused = mutableListOf<String>()
        rule.setContent {
            AgentTmpSendHost(vm = v, origin = origin, onSend = { _, _ -> throw java.io.IOException() },
                onDismiss = {}, onRefused = { refused += it })
        }
        waitCondition { v.tmpProbeFor(server.id) is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-send-button").assertIsEnabled().performClick()
        waitCondition { refused.isNotEmpty() }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-send-button").assertIsNotEnabled()
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    @Test fun acknowledgedSentDelegatesOnceClearsOpenStateAndDismisses() {
        val wire = QuietWire()
        val v = vmWith(wire)
        val calls = mutableListOf<Pair<TmpSendOrigin, TmpSendSelection>>()
        val refused = mutableListOf<String>()
        var dismissed = 0
        rule.setContent {
            AgentTmpSendHost(
                vm = v,
                origin = origin,
                onSend = { o, sel -> calls += o to sel; TmpSendOutcome.Sent(ready, target, card = null, originDraftCleared = true) },
                onDismiss = { dismissed++ },
                onRefused = { refused += it },
            )
        }
        rule.waitForIdle()
        waitCondition { v.tmpProbeFor(server.id) is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-send-button").assertIsDisplayed().assertIsEnabled().performClick()
        waitCondition { calls.isNotEmpty() }
        rule.waitForIdle()
        assertEquals("delegated exactly once with the captured origin", listOf(origin to TmpSendSelection("pi", null, "-")), calls)
        assertEquals(1, dismissed)
        assertTrue("no refusal may surface on Sent: $refused", refused.isEmpty())
        assertEquals(TmpOpenState.Idle, v.tmpOpenStateFor(server.id))
    }

    @Test fun staleOriginAtClickDismissesWithoutDelegating() {
        val wire = QuietWire()
        val v = vmWith(wire)
        val calls = mutableListOf<Pair<TmpSendOrigin, TmpSendSelection>>()
        val refused = mutableListOf<String>()
        var dismissed = 0
        rule.setContent {
            AgentTmpSendHost(
                vm = v,
                origin = origin,
                onSend = { o, sel -> calls += o to sel; TmpSendOutcome.Sent(ready, target, card = null, originDraftCleared = true) },
                onDismiss = { dismissed++ },
                onRefused = { refused += it },
            )
        }
        rule.waitForIdle()
        // The user switched away before tapping: live identity no longer matches the origin.
        rule.runOnUiThread { v.screen = Screen.Tabs }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-send-button").performClick()
        rule.waitForIdle()
        assertTrue("stale origin must never delegate: $calls", calls.isEmpty())
        assertEquals(1, dismissed)
        assertTrue(refused.any { it.contains("origin pane changed") })
    }

    @Test fun refusedOutcomeStaysOpenSurfacesOnceAndKeepsDraft() {
        val wire = QuietWire()
        val v = vmWith(wire)
        val refused = mutableListOf<String>()
        var dismissed = 0
        rule.setContent {
            AgentTmpSendHost(
                vm = v,
                origin = origin,
                onSend = { _, _ -> TmpSendOutcome.Refused("origin server not current") },
                onDismiss = { dismissed++ },
                onRefused = { refused += it },
            )
        }
        rule.waitForIdle()
        waitCondition { v.tmpProbeFor(server.id) is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-send-button").assertIsEnabled().performClick()
        waitCondition { refused.isNotEmpty() }
        rule.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(listOf("origin server not current"), refused)
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    @Test fun uncertainOutcomeStaysOpenSurfacesOnceAndKeepsDraft() {
        val wire = QuietWire()
        val v = vmWith(wire)
        val refused = mutableListOf<String>()
        var dismissed = 0
        rule.setContent {
            AgentTmpSendHost(
                vm = v,
                origin = origin,
                onSend = { _, _ -> TmpSendOutcome.Uncertain(ready, target) },
                onDismiss = { dismissed++ },
                onRefused = { refused += it },
            )
        }
        rule.waitForIdle()
        waitCondition { v.tmpProbeFor(server.id) is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-send-button").assertIsEnabled().performClick()
        waitCondition { refused.isNotEmpty() }
        rule.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(1, refused.size)
        assertTrue(refused.single(), refused.single().contains("may have gone through"))
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    /**
     * Mid-flight origin swap: an in-flight send whose origin changes mid-await is cancelled by
     * the keyed scope and must touch neither the new sheet (no dismiss, no clear, no refusal
     * text) nor leave anything to replay.
     */
    @Test fun originSwapCancelsInFlightSendWithoutTouchingNewSheet() {
        val wire = QuietWire()
        val v = vmWith(wire)
        val secondOrigin = origin.copy(text = "a newer draft")
        val sendOrigin = androidx.compose.runtime.mutableStateOf(origin)
        val calls = mutableListOf<TmpSendOrigin>()
        val refused = mutableListOf<String>()
        var dismissed = 0
        var cancelled = false
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val never = kotlinx.coroutines.CompletableDeferred<TmpSendOutcome>()
        rule.setContent {
            AgentTmpSendHost(
                vm = v,
                origin = sendOrigin.value,
                onSend = { o, _ ->
                    calls += o
                    started.complete(Unit)
                    try {
                        never.await()
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        cancelled = true
                        throw c
                    }
                },
                onDismiss = { dismissed++ },
                onRefused = { refused += it },
            )
        }
        rule.waitForIdle()
        waitCondition { v.tmpProbeFor(server.id) is com.billmongan.herdrdroid.herdr.TmpProbeResult.Supported }
        rule.onNodeWithTag("tmp-send-button").assertIsEnabled().performClick()
        waitCondition { started.isCompleted }
        assertEquals(listOf(origin), calls)

        // Swap the origin mid-flight: the keyed scope cancels the suspended send.
        rule.runOnUiThread { sendOrigin.value = secondOrigin }
        waitCondition { cancelled }
        rule.waitForIdle()
        assertEquals("cancellation must not dismiss or refuse on the new sheet", 0, dismissed)
        assertTrue("cancellation must not surface a refusal on the new sheet: $refused", refused.isEmpty())
        assertEquals(listOf(origin), calls)
        assertEquals("please run the audit", v.composerDraft("p1"))
    }
}
