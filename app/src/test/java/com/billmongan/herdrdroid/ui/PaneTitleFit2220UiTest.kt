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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.20 (asked for: "The agent name and quota don't fit in the title bar with the other things let's make the
 * agent name smaller and not bother with the quota in the title bar to make it fit. The C in the box can be removed
 * from the title bar too"). The real chat screen with everything its title bar can hold, on three phone widths and two
 * font sizes: the agent's name is never cut, the letter tile is gone, the quota shows only whole, and every control can be tapped.
 * The pictures land in build/reports/tests/pane-title.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w620dp-h800dp-xhdpi")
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
        warn(2)
        state("models", mapOf("p1" to "Opus 5.5 · high"))
        state("quotas", mapOf(agent to QuotaReading(System.currentTimeMillis(), listOf(QuotaItem("Claude weekly", 55.0, null)))))
    }

    private fun warn(count: Int) {
        val warning = Class.forName("com.billmongan.herdrdroid.AppViewModel\$WarningReading").declaredConstructors.first { it.parameterCount == 4 }
            .apply { isAccessible = true }.newInstance(vm.panes.single(), count, android.os.SystemClock.elapsedRealtime(), null)
        state("warningBatch", Class.forName("com.billmongan.herdrdroid.AppViewModel\$WarningBatch").declaredConstructors.first { it.parameterCount == 4 }
            .apply { isAccessible = true }.newInstance("fixture", vm.herdr, vm.herdr!!.connectionIdentity, mapOf("p1" to warning)))
    }

    private fun SemanticsNodeInteraction.cut(): Boolean {
        val out = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out.first().let { it.isLineEllipsized(0) || it.getLineRight(0) > it.size.width + 1 }
    }

    private var width by mutableStateOf(360)
    private var scale by mutableStateOf(1f)

    private lateinit var view: android.view.View

    private fun showKeyboard(up: Boolean) {
        val ime = WindowInsetsCompat.Type.ime()
        ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder().setInsets(ime, Insets.of(0, 0, 0, if (up) 300 else 0)).setVisible(ime, up).build())
    }

    private fun mount() {
        rule.setContent {
            view = LocalView.current
            val config = android.content.res.Configuration(LocalConfiguration.current).apply { screenWidthDp = width; fontScale = scale }
            CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(LocalDensity.current.density, scale)) {
                HerdrTheme(dark = false) { Box(Modifier.width(width.dp).height(760.dp).testTag("phone")) { AgentScreen(vm, "p1", readScreen = {}) } }
            }
        }
    }

    private fun check(agent: String, tab: String, shownName: String, controls: List<String>) {
        open(agent, tab)
        mount()
        val wrong = mutableListOf<String>()
        for (keyboard in listOf(false, true)) for (w in listOf(320, 360, 411, 600)) for (s in listOf(1f, 1.3f, 2f)) {
            width = w; scale = s
            rule.runOnUiThread { showKeyboard(keyboard) }
            rule.waitForIdle()
            val keys = if (keyboard) "-keyboard" else ""
            val at = "$shownName at ${w}dp x$s$keys"
            rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/pane-title/$agent-$w-$s$keys.png",
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
            val names = rule.onAllNodes(hasText(shownName)).fetchSemanticsNodes()
            if (names.isEmpty()) { wrong += "$at: no such name"; continue }
            // Sixteen letters of double size are wider than a 320 dp phone has between the two buttons.
            if ((w > 320 || s < 2f || agent == "claude") && rule.onAllNodes(hasText(shownName))[0].cut()) wrong += "$at: the name is cut"
            val top = names.first().boundsInRoot.top
            fun beside(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().any { it.boundsInRoot.top < top + 120 * 2 }
            val quota = rule.onAllNodes(hasText("Quota", substring = true))
            if (quota.fetchSemanticsNodes().isNotEmpty() && quota[0].cut()) wrong += "$at: the quota is cut"
            if (agent == "claude" && w >= 360 && s == 1f && !beside("Quota week 55%")) wrong += "$at: the quota has room and is missing"
            val bar = rule.onAllNodes(hasTestTag("pane-title-bar")).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            // 12 dp of padding round 19 sp of name and 30 dp of chips is 61 dp; Hermes's arrow adds half a dp from its own font.
            if (s == 1f && (bar == null || bar.height > 63 * 2)) wrong += "$at: the title bar is ${bar?.height} px high, over 63 dp"
            if (rule.onAllNodes(hasText(shownName.take(1).uppercase())).fetchSemanticsNodes().isNotEmpty()) wrong += "$at: the letter tile is in the title bar"
            rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Model ", substring = true)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
                .let { if (it == null || it.width < 28 * 2 || it.height < 13 * 2) wrong += "$at: the model line has no room (${it?.width} x ${it?.height} px)" }
            // Where the stale badge has no room, the name says it to TalkBack.
            val said = names.first().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }.orEmpty()
            if (!beside("10m+") && "Screen unchanged for at least 10 minutes" !in said) wrong += "$at: nothing says the screen is stale (\"$said\")"
            val areas = mutableListOf<Pair<String, androidx.compose.ui.geometry.Rect>>()
            for (c in controls) {
                val found = rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(c, substring = true) or hasText(c)).fetchSemanticsNodes()
                val node = found.firstOrNull()
                if (node == null) { wrong += "$at: no $c"; continue }
                val b = node.boundsInRoot
                if (b.width < 27 * 2 || b.height < 27 * 2 || b.right > w * 2 + 1) wrong += "$at: $c is squeezed (${b.width} x ${b.height} px, right ${b.right})"
                areas += c to b
            }
            for ((i, a) in areas.withIndex()) for (b in areas.drop(i + 1))
                if (a.second.overlaps(b.second)) wrong += "$at: ${a.first} and ${b.first} overlap"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Where the things are that must never move: the two buttons, the name, the bar itself. */
    private fun places(): Map<String, String> {
        fun box(matcher: androidx.compose.ui.test.SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        fun named(text: String) = box(androidx.compose.ui.test.hasContentDescription(text, substring = true))
        return mapOf(
            "menu" to "${named("All agents")}", "more" to "${named("More")}",
            "name" to named("Pane ").let { "${it?.left}, ${it?.top}" },
            "bar" to "${box(hasTestTag("pane-title-bar"))}",
        )
    }

    /** The chips that can be tapped. */
    private fun chips() = listOf("Input: main", "2 shells").associateWith { c ->
        "${rule.onAllNodes(androidx.compose.ui.test.hasContentDescription(c, substring = true)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot}"
    }

    @Test fun nothingInTheBarMovesWhenItsStateChanges() {
        open("claude", "claude-tmp12")
        mount()
        // The working line's clock and pulse keep the chat recomposing for as long as the pane works;
        // a frame landing between two reads of the bar's bounds measures the bar while it is already
        // measuring itself. Pause the clock and give each change its frames by hand (StableCard2220UiTest).
        rule.mainClock.autoAdvance = false
        val wrong = mutableListOf<String>()
        val pane = vm.panes.single()
        val quotas = vm.quotas; val work = vm.work; val context = vm.contextUse
        val noQuota = emptyMap<String, QuotaReading>(); val noWork = emptyMap<String, WorkInfo>(); val noContext = emptyMap<String, ContextReading>()
        for (w in listOf(320, 360, 411, 600)) for (s in listOf(1f, 1.3f)) {
            width = w; scale = s
            rule.runOnUiThread { showKeyboard(false) }
            repeat(4) { rule.mainClock.advanceTimeByFrame() }
            val still = places(); val stillChips = chips()
            fun same(what: String, withChips: Boolean, back: () -> Unit, change: () -> Unit) {
                rule.runOnUiThread(change)
                repeat(4) { rule.mainClock.advanceTimeByFrame() }
                val now = places() + chips()
                for ((k, v) in if (withChips) still + stillChips else still) if (now[k] != v) wrong += "${w}dp x$s, $what: $k went from $v to ${now[k]}"
                rule.runOnUiThread(back)
                repeat(4) { rule.mainClock.advanceTimeByFrame() }
            }
            for (st in Status.entries) same("status $st", true, { state("panes", listOf(pane)) }) { state("panes", listOf(pane.copy(status = st))) }
            same("12 warnings", true, { warn(2) }) { warn(12) }
            same("no warning", true, { warn(2) }) { state("warningBatch", null) }
            same("not stale", true, { state("stalePanes", setOf("fixture|p1")) }) { state("stalePanes", emptySet<String>()) }
            same("no quota", true, { state("quotas", quotas) }) { state("quotas", noQuota) }
            same("no context", true, { state("contextUse", context) }) { state("contextUse", noContext) }
            same("nothing running", false, { state("work", work) }) { state("work", noWork) }
            same("no chip at all", false, { state("work", work); state("contextUse", context); state("stalePanes", setOf("fixture|p1")); warn(2) }) {
                state("work", noWork); state("contextUse", noContext); state("stalePanes", emptySet<String>()); state("warningBatch", null)
            }
            same("link down", false, { state("link", Link.CONNECTED) }) { state("link", Link.RECONNECTING) }
            same("loading", false, { state("panes", listOf(pane)) }) { state("panes", emptyList<Pane>()) }
            same("keyboard up", true, { showKeyboard(false) }) { showKeyboard(true) }
        }
        rule.mainClock.autoAdvance = true
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun aTabNameStandsAloneOnlyWhenItSaysTheAgent() {
        fun name(agent: String, tab: String) = paneTitleName(Pane("p", "t", "w", agent, Status.IDLE, "", "/x", tabLabel = tab))
        assertEquals("claude-tmp12", name("claude", "claude-tmp12"))
        assertEquals("codex2", name("codex", "codex2"))
        assertEquals("pi · pipeline", name("pi", "pipeline"))
        assertEquals("Claude", name("claude", "claude"))
    }

    @Test fun aTemporaryClaudePaneShowsItsWholeName() =
        check("claude", "claude-tmp12", "claude-tmp12", listOf("All agents", "2 warnings", "Input: main", "2 shells", "ontext", "More"))

    @Test fun theHermesNameShowsWhole() =
        check("hermes", "hermes", "Hermes · this pane  ▾", listOf("All agents", "2 warnings", "2 shells", "More"))

    @Test fun aLongOpenCodeNameShowsWhole() =
        check("opencode", "opencode-work-12", "opencode-work-12", listOf("All agents", "2 warnings", "2 shells", "More"))
}
