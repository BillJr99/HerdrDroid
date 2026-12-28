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
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    /** What the panes' logs hold. */
    private var log: List<Pair<String, String>> = emptyList()

    /** What the server keeps private. */
    private var private: List<String> = emptyList()

    private inner class Computer : Herdr.Commands {
        override val connection: Any? = Any()
        override suspend fun bulk(command: String) = ExecResult(0, "", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            if (command.endsWith(" privacy")) return ExecResult(0,
                JSONObject().put("ok", true).put("agents", JSONArray()).put("tmp", JSONArray()).put("private", JSONArray(private)).toString(), "")
            if ("\"pane\"" !in command) return ExecResult(0, "", "")
            val items = JSONArray(log.mapIndexed { i, (kind, text) -> JSONObject().put("k", "i$i").put("t", kind).put("text", text) })
            return ExecResult(0, JSONObject().put("ok", true).put("cur", JSONObject()).put("items", items).toString(), "")
        }
    }

    private fun pane(id: String, agent: String, status: Status = Status.IDLE, tab: String = "") =
        Pane(id, "tab-$id", "w1", agent, status, "", "/work", tabLabel = tab, terminalId = "t-$id", scrollOffset = 0)

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(v) as MutableState<Any?>).value = value
    }

    private fun vm(vararg panes: Pane, private: List<String>? = emptyList()) = rule.runOnUiThread {
        this.private = private.orEmpty()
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
        rule.onAllNodes(hasText("busy", substring = true))[0].assertIsDisplayed()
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

    private fun AppViewModel.sent() = askTwoLive.values.flatMap { it.sides.map { s -> s.paneId } }

    @Test fun answersShowAsTabsCopyPerSide() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoReadMs = 0L
        show(v)
        rule.onNodeWithTag("ask-two-question").performTextInput("Which is better?")
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-ask").performClick()
        rule.runOnIdle { assertEquals(listOf("p1", "p2"), v.sent()) }
        // The fake wire cannot deliver, but the log holds both answers after the marked question.
        val id = v.askTwoLive.values.single().id
        log = listOf("user" to "Which is better?\n\nASK TWO $id", "text" to "Codex wins.")
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Codex wins.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-answer-p1").assertIsDisplayed()
        rule.onNodeWithTag("ask-two-copy-p1").assertIsDisplayed()
        rule.onNodeWithTag("ask-two-tab-p2").performClick()
        rule.onNodeWithTag("ask-two-answer-p2").assertIsDisplayed()
    }

    @Test fun compareAsksAThirdAndShowsItsVerdict() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"), pane("p3", "grok"))
        v.askTwoReadMs = 0L
        show(v)
        rule.onNodeWithTag("ask-two-question").performTextInput("Which is better?")
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-ask").performClick()
        val id = rule.runOnIdle { v.askTwoLive.values.single().id }
        log = listOf("user" to "Which is better?\n\nASK TWO $id", "text" to "Use X.")
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Use X.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-compare-third-p3").performClick()
        rule.onNodeWithTag("ask-two-compare").performClick()
        log = listOf("user" to "Both answers.\n\nASK TWO $id COMPARE", "text" to "X wins.")
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("X wins.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-compare-answer").assertIsDisplayed()
    }

    @Test fun closedPairStaysInEarlierAndOpensAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoReadMs = 0L
        show(v)
        rule.onNodeWithTag("ask-two-question").performTextInput("Which is better?")
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-ask").performClick()
        val id = rule.runOnIdle { v.askTwoLive.values.single().id }
        log = listOf("user" to "Which is better?\n\nASK TWO $id", "text" to "Use X.")
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Use X.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-close").performClick()
        rule.onNodeWithText("Earlier", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("ask-two-history-open-$id").performClick()
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Use X.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-answer-p1").assertIsDisplayed()
    }

    @Test fun aFailedSideOffersAskAgain() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoReadMs = 0L
        show(v)
        rule.onNodeWithTag("ask-two-question").performTextInput("Which is better?")
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-ask").performClick()
        val id = rule.runOnIdle { v.askTwoLive.values.single().id }
        // The queue drops the row, as if its pane closed: the side fails and offers one more tap.
        rule.runOnIdle { v.queued.filter { id in it.text }.forEach { v.leaveQueue(it.id) } }
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Not sent", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask-two-again-p1").assertIsDisplayed()
        rule.onNodeWithTag("ask-two-again-p1").performClick()
        // The tap queues the question again: the tap goes away and the row is back.
        rule.onNodeWithTag("ask-two-again-p1").assertDoesNotExist()
        rule.runOnIdle { assert(v.queued.any { id in it.text }) }
    }

    @Test
    @Config(qualifiers = "w800dp-h2000dp")
    fun answersShowSideBySideWhenWide() {
        val v = vm(pane("p1", "claude"), pane("p2", "codex"))
        v.askTwoReadMs = 0L
        show(v)
        rule.onNodeWithTag("ask-two-question").performTextInput("Which is better?")
        rule.onNodeWithTag("ask-two-first-p1").performClick()
        rule.onNodeWithTag("ask-two-second-p2").performClick()
        rule.onNodeWithTag("ask-two-ask").performClick()
        val id = rule.runOnIdle { v.askTwoLive.values.single().id }
        log = listOf("user" to "Which is better?\n\nASK TWO $id", "text" to "Codex wins.")
        rule.waitUntil(20_000) { rule.onAllNodes(hasText("Codex wins.", substring = true)).fetchSemanticsNodes().size == 2 }
    }
}
