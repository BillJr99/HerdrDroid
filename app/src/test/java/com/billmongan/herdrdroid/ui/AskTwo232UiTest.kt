package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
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
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpProbe
import com.billmongan.herdrdroid.herdr.TmpProbeResult
import com.billmongan.herdrdroid.holdReconnectForTest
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

/** hd232-ask-two step 1: one question box and two pickers; a private pane is never offered, a busy one is greyed. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class AskTwo232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = Server(id = "asktwo232", name = "Main", host = "127.0.0.1", port = 1, user = "u", herdrPath = "herdr")
    private val made = mutableListOf<AppViewModel>()

    @Before fun plainSeal() { DraftSeal.seal = { it }; DraftSeal.open = { it } }
    @After fun close() { rule.runOnUiThread { made.forEach { it.clearForTest() } } }

    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, "", "")
    }

    private fun pane(id: String, agent: String, status: Status = Status.IDLE, tab: String = "") =
        Pane(id, "tab-$id", "w1", agent, status, "", "/work", tabLabel = tab, terminalId = "t-$id", scrollOffset = 0)

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(v) as MutableState<Any?>).value = value
    }

    private fun vm(vararg panes: Pane, private: List<String>? = emptyList()) = rule.runOnUiThread {
        AppViewModel(app).also { v ->
            made += v
            v.holdReconnectForTest()
            AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                .set(v, Herdr(HerdrSsh("127.0.0.1", 1, "u", Credentials(null, null), null, { null }), "herdr", Backend.TUI, null, Computer()))
            state(v, "current", server)
            state(v, "link", Link.CONNECTED)
            state(v, "panes", panes.toList())
            state(v, "tmpProbeServerId", server.id)
            state(v, "tmpProbeResult", TmpProbeResult.Supported(TmpProbe(true, emptyList(), null, emptyList(), privateAgents = private)))
        }
    }

    private fun show(v: AppViewModel) = rule.setContent { AskTwoScreen(v) }

    @Test fun twoPickersOfferIdlePanesAndNeverAPrivateOne() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok", Status.WORKING),
            pane("p4", "opencode", tab = "opencode-private"), private = listOf("opencode-private"))
        show(v)
        rule.onNodeWithTag("ask-two-question").assertIsDisplayed()
        rule.onNodeWithTag("ask-two-first-p1").assertIsDisplayed()
        rule.onNodeWithTag("ask-two-first-p4").assertDoesNotExist()
        rule.onNodeWithTag("ask-two-first-p3").assertIsNotEnabled()
        rule.onNode(hasText("busy", substring = true)).assertIsDisplayed()
        // A busy pane cannot be picked; two different idle ones can.
        rule.onNodeWithTag("ask-two-first-p3").performClick()
        rule.onNodeWithTag("ask-two-first-p3").assertIsNotSelected()
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-first-p1").assertIsSelected()
        rule.onNodeWithTag("ask-two-second-p2").assertIsSelected()
        // The other picker's row for the same pane is greyed.
        rule.onNodeWithTag("ask-two-second-p1").assertIsNotEnabled()
    }

    @Test fun noConnectedAgentSaysSo() {
        show(vm())
        rule.onNodeWithText("No idle agent is connected.", substring = true).assertIsDisplayed()
    }
}
