package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * S2 drawer slice (pane-features-PLAN 3.2): the drawer's long-press menu offers "Close temporary
 * pane…" only after a fresh pinned status match on the exact label and tab id, and confirming it
 * routes to `closeTmpSession` (the guarded route). The generic "Close session…" stays independent
 * on every tab, temporary-looking ones included. Fake transport only; no real pane operations.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class DrawerTmpClose2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "tmpdrawer", name = "T", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    /** A fake wire answering the status and close scripts; anything else stays quiet. */
    private class TmpWire(var statusOut: String, var paneJson: String = "", var tabId: String = "", var tabLabel: String = "") : Herdr.Commands {
        override val connection: Any? = Any()
        /**
         * Synchronized: the drawer's status read and the background reads (the tmp probe, and since
         * hd-flaky-stalestatus-1215 the work, git, work-count, log-model and context reads, which now
         * come to this fake instead of dialing the fixture host) reach it from the main thread and from
         * Dispatchers.IO at once. A plain list could throw inside the drawer's status read and leave
         * the menu without its temporary item until the wait ran out.
         */
        val commands: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        /** The client this wire answers for, so the expected status command matches the runtime's own quoting. */
        internal var client: Herdr? = null
        /** Seen from the test thread while the status read runs on Dispatchers.IO. */
        val statusReads = java.util.concurrent.atomic.AtomicInteger(0)
        val allowRevalidation = CompletableDeferred<Unit>()
        /**
         * Holds the registry's answer until the menu is on screen ([openMenu]). Compose's test rule resumes
         * an effect on whichever thread finished its work, so an answer that came back at once set the
         * drawer's state from a Dispatchers.IO thread while the menu was still in its first composition,
         * and that change was sometimes never drawn (3 of 81 runs: menu open, answer read, item absent for
         * 20 s). The app resumes the effect on the main thread, where this can't happen.
         */
        val allowStatus = CompletableDeferred<Unit>()
        @Volatile var closedPm: String? = null

        override suspend fun bulk(command: String): ExecResult {
            commands += command
            val tabs = if (tabId.isBlank()) "[]" else """[{"tab_id":"$tabId","label":"$tabLabel"}]"""
            return ExecResult(0, """{"result":{"panes":[$paneJson]}}
                |@@herdrdroid-tabs@@ 0
                |{"result":{"tabs":$tabs}}
            """.trimMargin(), "")
        }
        val immediatePinned: MutableList<Any?> = java.util.Collections.synchronizedList(mutableListOf())

        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
            commands += command
            immediatePinned += expectedConnection
            return when {
                // The combined pane+tab reply panesOn reads through its pinned immediate lane.
                // shq() quotes every word, so the combined command carries "'pane' 'list'" and
                // "'tab' 'list'"; a bare 'tab' substring would also match 'tab_id' elsewhere.
                "@@herdrdroid-tabs@@" in command && "'pane' 'list'" in command -> {
                    // Simulate a slow pinned revalidation after the confirmation dialog closes.
                    allowRevalidation.await()
                    val tabs = if (tabId.isBlank()) "[]" else """[{"tab_id":"$tabId","label":"$tabLabel"}]"""
                    ExecResult(0, """{"result":{"panes":[$paneJson]}}
                    |@@herdrdroid-tabs@@ 0
                    |{"result":{"tabs":$tabs}}
                    """.trimMargin(), "")
                }
                // A bare pane list: the same panes, labels resolved through panes0Cache when present.
                command.endsWith("'pane' 'list'") -> ExecResult(
                    0,
                    """{"result":{"panes":[$paneJson]}}""",
                    "",
                )
                "close" in command && "tmp_pane" !in command -> ExecResult(0, "", "")
                else -> ExecResult(0, "", "")
            }
        }
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            commands += command
            return when {
                // Exact match for tmp_pane.py status command
                command == "HERDR_BIN_PATH=${client?.herdr} ${client?.PY} -I -B - status" -> {
                    statusReads.incrementAndGet()
                    allowStatus.await()
                    ExecResult(0, statusOut, "")
                }
                // tmp_pane.py close command
                " close " in command && " --tab " in command && " --label " in command -> {
                    closedPm = command
                    ExecResult(0, """{"ok":true,"state":"closed","label":"$tabLabel","tab":"$tabId"}""", "")
                }
                else -> ExecResult(0, "", "")
            }
        }
    }

    private fun field(v: AppViewModel, name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) { (field(v, "$name\$delegate").get(v) as MutableState<Any?>).value = value }

    private fun vmWith(wire: TmpWire, tabLabel: String, tabId: String): AppViewModel {
        wire.paneJson = livePaneJson(tabId, tabLabel)
        wire.tabId = tabId
        wire.tabLabel = tabLabel
        return rule.runOnUiThread {
            AppViewModel(app).also { v ->
                val h = Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, wire)
                wire.client = h
                field(v, "herdr").set(v, h)
                state(v, "current", server)
                state(v, "link", Link.CONNECTED)
                v.holdReconnectForTest()
                state(v, "panes", listOf(Pane("p1", tabId, "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = tabLabel, terminalId = "t1")))
                v.openPane("p1")
            }
        }.also { vm = it }
    }

    private fun livePaneJson(tabId: String, tabLabel: String): String =
        """{"pane_id":"p1","workspace_id":"w2","tab_id":"$tabId","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","terminal_title_stripped":"pi","scroll":{"offset_from_bottom":0}}"""

    /** Long-presses the session's row, then lets the registry answer, on the main thread, once the menu shows. */
    private fun openMenu(v: AppViewModel, wire: TmpWire) {
        // A temporary pane is under its server's "Temporary" line (2.3.1): open it first.
        rule.runOnUiThread { if (v.pane("p1")!!.tabLabel.contains("-tmp")) v.toggleTemporary(v.current!!.id) }
        val name = rule.runOnIdle { sessionName(v.pane("p1")!!) }
        rule.onNodeWithText(name).performTouchInput { longClick() }
        waitCondition { wire.statusReads.get() > 0 }
        rule.onNodeWithText("Close session…").assertIsDisplayed()
        rule.onNodeWithText("Close temporary pane…").assertDoesNotExist()
        rule.runOnUiThread { wire.allowStatus.complete(Unit) }
        rule.waitForIdle()
    }

    // Background script reads resume on Robolectric's paused main looper. The status read runs on
    // Dispatchers.IO in real time, so this is a cap, not a delay: 5 s timed out once on a loaded CI
    // runner (run 49677079873, hd-flaky-stalestatus-1215), and a passing run still returns at once.
    private fun waitCondition(cond: () -> Boolean) = try {
        rule.waitUntil(20_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            cond()
        }
    } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
        throw AssertionError("${e.message}; ${seen()}", e)
    }

    /** What the drawer and the fake computer had done when a wait ran out, so a rare timeout names its step. */
    private fun seen(): String {
        val v = checkNotNull(vm)
        val h = field(v, "herdr").get(v) as Herdr?
        val wire = h?.let { Herdr::class.java.getDeclaredField("commands").apply { isAccessible = true }.get(it) } as? TmpWire
        return "menu=${rule.onAllNodesWithText("Close session…").fetchSemanticsNodes().size} client=${h != null} " +
            "statusReads=${wire?.statusReads?.get()} link=${v.link} panes=${v.panes.map { "${it.id}/${it.tabId}/${it.tabLabel}/${it.status}" }} screen=${v.screen} " +
            "commands=${wire?.commands?.let { c -> synchronized(c) { c.map { x -> x.take(60) } } }?.takeLast(12)}"
    }

    @Test fun registeredTemporaryPaneOffersGuardedCloseAndRetainsGeneric() {
        val wire = TmpWire("""{"ok":true,"tmp":[{"label":"pi-tmp1","tab":"w2:t101","owner":"claude","card":"-","live":true}]}""")
        val v = vmWith(wire, "pi-tmp1", "w2:t101")
        rule.setContent { SessionDrawer(v) }
        openMenu(v, wire)
        waitCondition { rule.onAllNodesWithText("Close temporary pane…").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Close temporary pane…").assertIsDisplayed()
        rule.onNodeWithText("Close session…").assertIsDisplayed()
        rule.onNodeWithTag("drawer-close-tmp-p1").assertIsDisplayed().performClick()
        rule.onNodeWithText("Close session").assertIsDisplayed()
        rule.onNodeWithText("This ends its agent. Its folder is not touched and its row in the temporary panes list is removed.").assertIsDisplayed()
        rule.onNodeWithText("Close session").performClick()
        // Compose can be idle while the pinned lookup and script reads are still pending.
        rule.waitForIdle()
        assertNull("no close before revalidation", wire.closedPm)
        wire.allowRevalidation.complete(Unit)
        waitCondition { wire.closedPm != null }
        rule.runOnIdle {
            assertTrue("the guarded close script went out", wire.closedPm != null && " - close " in wire.closedPm!!)
            assertTrue(
                "the pinned revalidation read stayed on the confirmed connection",
                synchronized(wire.immediatePinned) { wire.immediatePinned.toList() }.let { pinned -> pinned.isNotEmpty() && pinned.all { it === wire.connection } },
            )
        }
    }

    @Test fun unregisteredTemporaryLookingTabOffersNoGuardedItem() {
        // Fresh pinned status has no row for this label/tab: no temporary item, generic stays.
        val wire = TmpWire("""{"ok":true,"tmp":[]}""")
        val v = vmWith(wire, "pi-tmp1", "w2:t101")
        rule.setContent { SessionDrawer(v) }
        // The item never appears here: the registry has answered, and it stays off the open menu.
        openMenu(v, wire)
        rule.onNodeWithText("Close temporary pane…").assertDoesNotExist()
        rule.onNodeWithText("Close session…").assertIsDisplayed()
    }

    @Test fun baseTabOffersNoTemporaryItem() {
        val wire = TmpWire("""{"ok":true,"tmp":[]}""")
        val v = vmWith(wire, "claude", "w2:t9")
        rule.setContent { SessionDrawer(v) }
        // The item never appears here: the registry has answered, and it stays off the open menu.
        openMenu(v, wire)
        rule.onNodeWithText("Close temporary pane…").assertDoesNotExist()
        rule.onNodeWithText("Close session…").assertIsDisplayed()
    }
}
