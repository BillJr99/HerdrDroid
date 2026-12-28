package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.20 (card hd2220-keys-toggle): the composer's Show keys / Hide keys choice is the key strip's
 * one source of truth in Chat and Terminal view alike. Before, AgentScreen's `fullTerminal ||` pinned
 * the strip on in Terminal view, so both menu labels left the keys on. Hide also lets go of a held
 * modifier, so a latched Ctrl/Alt/Shift cannot keep the strip up where its own key cannot be seen.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class KeysToggle2220Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null
    private val server = Server(id = "keystog", name = "T", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")

    @Before fun plainSeal() {
        DraftSeal.seal = { it }
        DraftSeal.open = { it }
    }

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    private class QuietWire : Herdr.Commands {
        override val connection: Any? = Any()
        private val pane = """{"pane_id":"p1","workspace_id":"w2","tab_id":"w2:t2","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"t1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, """{"result":{"panes":[$pane]}}
            |@@herdrdroid-tabs@@
            |{"result":{"tabs":[{"tab_id":"w2:t2","label":"pi"}]}}
        """.trimMargin(), "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult =
            if (command.contains("'pane' 'read'")) ExecResult(0, "──\n❯ \n──", "") else ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult = when {
            " - probe" in command -> ExecResult(0, """{"ok":true,"launcher":false,"agents":[],"tmp":[]}""", "")
            " - status" in command -> ExecResult(0, """{"ok":true,"tmp":[]}""", "")
            else -> ExecResult(0, "", "")
        }
    }

    private fun <T> vmState(v: AppViewModel, name: String): MutableState<T> =
        AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.let {
            @Suppress("UNCHECKED_CAST") it.get(v) as MutableState<T>
        }

    private fun harness() {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { v ->
                AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                    .set(v, Herdr(HerdrSsh("[IP_ADDRESS]", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, QuietWire()))
                vmState<Server?>(v, "current").value = server
                vmState<Link>(v, "link").value = Link.CONNECTED
                v.holdReconnectForTest()
                vmState<Boolean>(v, "watching").value = true
                vmState<List<Pane>>(v, "panes").value = listOf(Pane("p1", "w2:t2", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi", terminalId = "t1"))
                v.openPane("p1")
                v.setKeysShown(false)
            }
        }
        vm = v
    }

    private fun openComposerMenu() {
        rule.onNodeWithText("⋯").performClick()
        rule.waitForIdle()
    }

    private fun enterTerminalView() {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Terminal view").performClick()
        rule.waitForIdle()
    }

    @Test fun showKeysAndHideKeysWorkInChatAndTerminal() {
        harness()
        rule.setContent { AgentScreen(vm!!, "p1", readScreen = {}) }
        rule.waitForIdle()

        // Chat: hidden by default, and the label says what the next tap does.
        rule.onNodeWithTag("key-space").assertDoesNotExist()
        openComposerMenu()
        rule.onNodeWithText("Show keys").assertIsDisplayed()
        rule.onNodeWithText("Show keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertIsDisplayed()
        openComposerMenu()
        rule.onNodeWithText("Hide keys").assertIsDisplayed()
        rule.onNodeWithText("Hide keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertDoesNotExist()

        // Terminal view: the strip shows by default there, and the same choice turns it off and on.
        enterTerminalView()
        rule.onNodeWithTag("key-space").assertIsDisplayed()
        openComposerMenu()
        rule.onNodeWithText("Hide keys").assertIsDisplayed()
        rule.onNodeWithText("Hide keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertDoesNotExist()
        openComposerMenu()
        rule.onNodeWithText("Show keys").assertIsDisplayed()
        rule.onNodeWithText("Show keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertIsDisplayed()
    }

    @Test fun hideKeysLeavesTheSlashCommandOpen() {
        harness()
        rule.setContent { AgentScreen(vm!!, "p1", readScreen = {}) }
        rule.onNode(hasSetTextAction()).performTextInput("/model")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("/model: use the keys to choose").assertExists()
        rule.onNodeWithTag("key-space").assertIsDisplayed()

        openComposerMenu()
        rule.onNodeWithText("Hide keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertDoesNotExist()
        rule.onNodeWithText("/model: use the keys to choose").assertExists()

        openComposerMenu()
        rule.onNodeWithText("Show keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertIsDisplayed()
    }

    @Test fun hideKeysReleasesAHeldModifier() {
        harness()
        rule.setContent { AgentScreen(vm!!, "p1", readScreen = {}) }
        rule.waitForIdle()

        openComposerMenu()
        rule.onNodeWithText("Show keys").performClick()
        rule.waitForIdle()
        // Hold Ctrl for the next key: the strip shows, with its hint.
        rule.onNodeWithText("Ctrl").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertIsDisplayed()
        rule.onNodeWithText("Ctrl goes with the next key or letter you type.", substring = true).assertIsDisplayed()

        // Hide: the strip goes and Ctrl is let go, so no modifier stays latched unseen.
        openComposerMenu()
        rule.onNodeWithText("Hide keys").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("key-space").assertDoesNotExist()
        rule.onNodeWithText("Ctrl goes with the next key or letter you type.", substring = true).assertDoesNotExist()
    }
}
