package com.billmongan.herdrdroid.ui

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.ContextReading
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.WorkInfo
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Duration
import kotlinx.coroutines.launch
import androidx.lifecycle.viewModelScope
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.20 (Bill, 2026-12-18: "The agent name and quota don't fit in the title bar with the other things let's make the
 * agent name smaller and not bother with the quota in the title bar to make it fit. The C in the box can be removed
 * from the title bar too"). The real chat screen with everything its title bar can hold, on three phone widths and two
 * font sizes: the agent's name is never cut, the letter tile is gone, the quota shows only whole, and every control can be tapped.
 * The pictures land in build/reports/tests/pane-title.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaneTitleFit2220UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "fixture", name = "Server one", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val mainView = checkNotNull(javaClass.classLoader?.getResource("screens/claude/view-switch-2.1.341/main-view.txt")).readText()

    @After fun tearDown() {
        vm.clearForTest()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) { (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value }

    private inner class Fake(val agent: String) : Herdr.Commands {
        val client = Herdr(HerdrSsh("127.0.0.1", 1, "fix", Credentials(null, null), null, { null }), "/fixture/herdr", Backend.TUI, null, this)
        override val connection: Any? = Any()
        private val json = """{"pane_id":"p1","workspace_id":"w1","tab_id":"tab","agent":"$agent","agent_status":"working","cwd":"/fixture","terminal_id":"term-1","scroll":{"offset_from_bottom":0}}"""
        override suspend fun bulk(command: String) = ExecResult(0, "{\"result\":{\"panes\":[$json]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, when {
            command.endsWith("'pane' 'list'") -> """{"result":{"panes":[$json]}}"""
            command.endsWith("'pane' 'get' 'p1'") -> """{"result":{"pane":$json}}"""
            command.contains("'pane' 'read' 'p1'") -> if (agent == "claude") mainView else ""
            else -> ""
        }, "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any) = ExecResult(0, "", "")
    }

    /** The chat screen of [agent] in the tab [tab], with the running pill, the context pie, the stale badge and (Claude) the view chip. */
    private fun open(agent: String, tab: String) {
        val pane = Pane("p1", "tab", "w1", agent, Status.WORKING, "", "/fixture", tabLabel = tab, scrollOffset = 0, terminalId = "term-1")
        field("herdr").set(vm, Fake(agent).client)
        field("lastContextTry").set(vm, System.currentTimeMillis())
        state("servers", listOf(server)); state("current", server); state("link", Link.CONNECTED)
        vm.holdReconnectForTest()
        state("foreground", true); state("locked", false)
        state("panes", listOf(pane))
        vm.openPane("p1")
        val read = vm.viewModelScope.launch { vm.readTerminalPane("p1") }
        repeat(40) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); Thread.sleep(2) }
        assertTrue(read.isCompleted)
        // The screen's own loops read nothing from here on.
        state("foreground", false)
        state("panes", listOf(pane))
        state("paneTextPane", "p1"); state("paneText", if (agent == "claude") mainView else "")
        state("stalePanes", setOf("fixture|p1"))
        state("work", mapOf("p1" to WorkInfo(emptyList(), emptyList(), emptyList(), reportedBackgroundShells = 2, subagentsVerified = true, reportedSubagents = 1)))
        state("contextUse", mapOf(tab to ContextReading(41.0, System.currentTimeMillis()), agent to ContextReading(41.0, System.currentTimeMillis())))
        val warning = Class.forName("com.billmongan.herdrdroid.AppViewModel\$WarningReading").declaredConstructors.first { it.parameterCount == 4 }
            .apply { isAccessible = true }.newInstance(pane, 2, android.os.SystemClock.elapsedRealtime(), null)
        state("warningBatch", Class.forName("com.billmongan.herdrdroid.AppViewModel\$WarningBatch").declaredConstructors.first { it.parameterCount == 4 }
            .apply { isAccessible = true }.newInstance("fixture", vm.herdr, vm.herdr!!.connectionIdentity, mapOf("p1" to warning)))
        state("models", mapOf("p1" to "Opus 5.5 · high"))
        state("quotas", mapOf(agent to QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("Claude weekly", 55.0, null)))))
    }

    private fun SemanticsNodeInteraction.cut(): Boolean {
        val out = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out.first().let { it.isLineEllipsized(0) || it.getLineRight(0) > it.size.width + 1 }
    }

    private var width by mutableStateOf(360)
    private var scale by mutableStateOf(1f)

    private fun check(agent: String, tab: String, shownName: String, controls: List<String>) {
        open(agent, tab)
        lateinit var view: android.view.View
        rule.setContent {
            view = LocalView.current
            val config = android.content.res.Configuration(LocalConfiguration.current).apply { screenWidthDp = width; fontScale = scale }
            CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(LocalDensity.current.density, scale)) {
                HerdrTheme(dark = false) { Box(Modifier.width(width.dp).height(760.dp).testTag("phone")) { AgentScreen(vm, "p1", readScreen = {}) } }
            }
        }
        val wrong = mutableListOf<String>()
        for (keyboard in listOf(false, true)) for (w in listOf(320, 360, 411)) for (s in listOf(1f, 1.3f)) {
            width = w; scale = s
            rule.runOnUiThread {
                val ime = WindowInsetsCompat.Type.ime()
                ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, if (keyboard) 300 else 0)).setVisible(ime, keyboard).build())
            }
            rule.waitForIdle()
            val keys = if (keyboard) "-keyboard" else ""
            val at = "$shownName at ${w}dp x$s$keys"
            rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/pane-title/$agent-$w-$s$keys.png",
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
            val names = rule.onAllNodes(hasText(shownName)).fetchSemanticsNodes()
            if (names.isEmpty()) { wrong += "$at: no such name"; continue }
            if (rule.onAllNodes(hasText(shownName))[0].cut()) wrong += "$at: the name is cut"
            val top = names.first().boundsInRoot.top
            fun beside(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().any { it.boundsInRoot.top < top + 120 * 2 }
            val quota = rule.onAllNodes(hasText("Quota", substring = true))
            if (quota.fetchSemanticsNodes().isNotEmpty() && quota[0].cut()) wrong += "$at: the quota is cut"
            if (agent == "claude" && w >= 360 && s == 1f && !beside("Quota week 55%")) wrong += "$at: the quota has room and is missing"
            val bar = rule.onAllNodes(hasTestTag("pane-title-bar")).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            // 12 dp of padding round 19 sp of name and 30 dp of chips is 61 dp; Hermes's arrow adds half a dp from its own font.
            if (s == 1f && (bar == null || bar.height > 63 * 2)) wrong += "$at: the title bar is ${bar?.height} px high, over 63 dp"
            if (rule.onAllNodes(hasText(shownName.take(1).uppercase())).fetchSemanticsNodes().isNotEmpty()) wrong += "$at: the letter tile is in the title bar"
            for (c in controls) {
                val found = rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(c, substring = true) or hasText(c)).fetchSemanticsNodes()
                val node = found.firstOrNull()
                if (node == null) { wrong += "$at: no $c"; continue }
                val b = node.boundsInRoot
                val touch = node.touchBoundsInRoot
                if (b.width < 8 || b.right > w * 2 + 1) wrong += "$at: $c is squeezed out ($b)"
                if (touch.width < 95 || touch.height < 95) wrong += "$at: $c can't be tapped (${touch.width} x ${touch.height} px)"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun aTemporaryClaudePaneShowsItsWholeName() =
        check("claude", "claude-tmp12", "claude-tmp12", listOf("All agents", "2 warnings", "Input: main", "2 shells", "ontext", "More"))

    @Test fun theHermesNameShowsWhole() =
        check("hermes", "hermes", "Hermes · this pane  ▾", listOf("All agents", "2 warnings", "2 shells", "More"))

    @Test fun aLongOpenCodeNameShowsWhole() =
        check("opencode", "opencode-schools", "opencode-schools", listOf("All agents", "2 warnings", "2 shells", "More"))
}
