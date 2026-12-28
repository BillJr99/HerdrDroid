package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.DraftSeal
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.herdr.approvedAgents
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * S5 composer-menu wiring (PLAN 3.4): "Send to new pane..." appears only for an eligible chat
 * draft, captures the immutable origin at the tap, and opens the sibling host sheet. The real
 * VM flow is exercised by TmpSendVm2217Test; this menu test uses a quiet fake wire and only
 * proves menu eligibility, origin capture, and that the ordinary composer stays intact.
 *
 * Runs at 320 dp wide: the sheet is as wide as other dialogs since 2.2.20, and one with a full-width text field
 * never goes idle under Robolectric at about 340 dp and up (see NewTmpPane2217UiTest).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h1000dp")
class AgentTmpMenu2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tmpmenu", name = "T", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private class QuietWire : Herdr.Commands {
        override val connection: Any? = Any()
        val commands = Collections.synchronizedList(mutableListOf<String>())
        private val pane = """{"pane_id":"p1","workspace_id":"w2","tab_id":"w2:t2","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""

        override suspend fun bulk(command: String): ExecResult {
            commands += command
            // Keep the seeded pane present through AgentScreen's periodic inventory refresh.
            return ExecResult(0, """{"result":{"panes":[$pane]}}
                |@@herdrdroid-tabs@@
                |{"result":{"tabs":[{"tab_id":"w2:t2","label":"pi"}]}}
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

    private fun <T> vmState(v: AppViewModel, name: String): MutableState<T> =
        AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.let {
            @Suppress("UNCHECKED_CAST") it.get(v) as MutableState<T>
        }

    private fun vmWith(wire: QuietWire, launcher: Boolean = true, draft: String = "please run the audit",
        link: Link = Link.CONNECTED, approved: Boolean = true, uploading: Boolean = false): AppViewModel =
        rule.runOnUiThread {
            AppViewModel(app).also { v ->
                AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                    .set(v, Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, wire))
                vmState<Server?>(v, "current").value = server
                vmState<Link>(v, "link").value = link
                // The rendered composer uses a fake wire. Context and work polling still use SSH directly.
                vmState<Boolean>(v, "foreground").value = false
                AppViewModel::class.java.getDeclaredField("lastContextTry").apply { isAccessible = true }.setLong(v, Long.MAX_VALUE)
                vmState<Boolean>(v, "uploading").value = uploading
                v.holdReconnectForTest()
                vmState<List<Pane>>(v, "panes").value = listOf(Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"))
                AppViewModel::class.java.getDeclaredField("lastWorkAt").apply { isAccessible = true }.setLong(v, Long.MAX_VALUE)
                AppViewModel::class.java.getDeclaredField("lastPreviewsAt").apply { isAccessible = true }.setLong(v, Long.MAX_VALUE)
                AppViewModel::class.java.getDeclaredField("readers").apply { isAccessible = true }.set(v, emptySet<String>())
                v.openPane("p1")
                v.setComposerDraft("p1", draft)
                vmState<String>(v, "tmpProbeServerId").value = server.id
                vmState<TmpProbeResult?>(v, "tmpProbeResult").value = TmpProbeResult.Supported(
                    TmpProbe(launcher = launcher, agents = if (approved) listOf(
                        com.billmongan.herdrdroid.herdr.TmpAgent("pi", true, "m1")
                    ) else emptyList(), workspace = "w2", tmp = emptyList())
                )
            }
        }.also { vm = it }

    private fun waitCondition(cond: () -> Boolean) = rule.waitUntil(5_000) {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        cond()
    }

    @Test fun eligibleDraftOffersMenuAndTapOpensHostSheetPreservingDraft() {
        val wire = QuietWire()
        val v = vmWith(wire)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.onNodeWithText("Saved messages").assertExists()
        rule.runOnIdle {
            assertEquals("link at menu open", Link.CONNECTED, v.link)
            assertEquals("pane at menu open", "t1", v.pane("p1")?.terminalId)
            assertEquals("draft at menu open", "please run the audit", v.composerDraft("p1"))
            val probe = v.tmpProbeFor(server.id) as? TmpProbeResult.Supported
            assertTrue("supported launcher at menu open", probe?.probe?.launcher == true)
            assertEquals("approved agent at menu open", "pi", probe?.probe?.approvedAgents()?.singleOrNull()?.name)
        }
        // The dropdown composes after the tap; wait for the item itself, not mere idle.
        waitCondition { rule.onAllNodesWithText("Send to new pane...").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Send to new pane...").assertIsDisplayed().performClick()
        // The sheet's send button is the visible sheet affordance; wait for it composed.
        waitCondition { rule.onAllNodesWithTag("tmp-send-button").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        rule.onNodeWithTag("tmp-send-button").assertIsDisplayed().assertIsEnabled()
        assertEquals("please run the audit", v.composerDraft("p1"))
        assertTrue("menu routing alone must not open a pane: $wire.commands", wire.commands.none { " - open" in it })
    }

    @Test fun blankDraftOmitsNewPaneMenu() {
        val wire = QuietWire()
        val v = vmWith(wire, draft = "")
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send to new pane...").assertDoesNotExist()
        rule.onNode(hasSetTextAction()).assertExists()
        assertEquals("", v.composerDraft("p1"))
    }

    @Test fun disconnectedLinkOmitsNewPaneMenu() {
        val wire = QuietWire()
        val v = vmWith(wire, link = Link.OFFLINE)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send to new pane...").assertDoesNotExist()
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    @Test fun noApprovedAgentsOmitsNewPaneMenu() {
        val wire = QuietWire()
        val v = vmWith(wire, approved = false)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send to new pane...").assertDoesNotExist()
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    @Test fun uploadingOmitsNewPaneMenu() {
        val wire = QuietWire()
        val v = vmWith(wire, uploading = true)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        // While uploading the overflow tool shows "…" instead of "⋯" (Composer.kt:356), so the
        // "⋯" node legitimately does not exist; the item is absent because input is busy. Prove
        // the busy presentation instead of pressing a missing overflow.
        rule.onNodeWithText("…").assertExists()
        rule.onNodeWithText("⋯").assertDoesNotExist()
        rule.onNodeWithText("Send to new pane...").assertDoesNotExist()
        assertEquals("please run the audit", v.composerDraft("p1"))
    }

    @Test fun ordinaryComposerStaysIntactWhenItemOffered() {
        val wire = QuietWire()
        val v = vmWith(wire)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send as subagent").assertExists()
        // Ordinary typing still lands in the composer draft, untouched by the menu delta.
        rule.runOnUiThread { v.setComposerDraft("p1", "ordinary text") }
        rule.waitForIdle()
        assertEquals("ordinary text", v.composerDraft("p1"))
    }

    @Test fun unsupportedLauncherOmitsNewPaneMenu() {
        val wire = QuietWire()
        val v = vmWith(wire, launcher = false)
        rule.setContent { AgentScreen(v, "p1", readScreen = {}) }
        rule.waitForIdle()
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send to new pane...").assertDoesNotExist()
        assertEquals("please run the audit", v.composerDraft("p1"))
    }
}
