package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.footerModel
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.32 ("make sure the full model name shows on the agent list not just the nickname and make sure it fits
 * well"): each row and card shows the versioned model the agent's screen or log names, whole, at every phone width
 * and font size. The pictures land in build/reports/tests/model-name.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w620dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FullModelName2232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "fixture-m", name = "Lab", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val longest = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free · medium · via llmproxy/flagship__free"

    /** A computer whose home is [home]: the list of panes is canned, and scripts really run. */
    private class Computer(val home: File, val panes: () -> String) : Herdr.Commands {
        override val connection: Any? = Any()
        var scripts = 0
        override suspend fun bulk(command: String) =
            ExecResult(0, "{\"result\":{\"panes\":[${panes()}]}}\n@@herdrdroid-tabs@@\n{\"result\":{\"tabs\":[]}}", "")
        override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?) = ExecResult(0, "", "")
        override suspend fun input(command: String, input: ByteArray, expectedConnection: Any): ExecResult {
            scripts++
            val p = ProcessBuilder("sh", "-c", command).apply { environment()["HOME"] = home.path }.start()
            p.outputStream.use { it.write(input) }
            val out = p.inputStream.readBytes().decodeToString()
            assertTrue(p.waitFor(20, TimeUnit.SECONDS))
            return ExecResult(p.exitValue(), out, "")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    private fun client(serverId: String, computer: Computer) =
        Herdr(HerdrSsh("127.0.0.1", 1, "fix", Credentials(null, null), null, { null }, diagServerId = serverId), "/fixture/herdr", Backend.TUI, null, computer)

    private fun withComputer(panes: (File) -> String, body: (AppViewModel, Herdr, File) -> Unit) {
        assumeTrue("python3 needed", runCatching { ProcessBuilder("python3", "--version").start().waitFor() }.getOrNull() == 0)
        val home = Files.createTempDirectory("model-name-2232").toFile()
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val client = client(server.id, Computer(home) { panes(home) })
            state(vm, "servers", listOf(server))
            body(vm, client, home)
        } finally {
            vm.clearForTest()
            home.deleteRecursively()
        }
    }

    private fun reply(asked: String, answered: String?) =
        """{"type":"message","message":{"role":"assistant","content":[],"provider":"proxy","model":"$asked"${answered?.let { ",\"responseModel\":\"$it\"" }.orEmpty()}}}""" + "\n"

    @Test fun grokAndCopilotFootersGiveTheModelAlone() {
        assertEquals("Grok 4.7 (high)", footerModel("grok",
            "  ╰──────────────────────────────── Weekly limit left: 5% · Grok 4.7 (high) · auto-review ─╯  \n  Shift+Tab:mode  │  Ctrl+.:shortcuts"))
        // A narrower pane cuts Copilot's hints short, not its model.
        assertEquals("Claude Sonnet 5.5", footerModel("copilot",
            " Update:       · ← open sidebar · Interactive · Manual Approval · / comman… Claude Sonnet 5.5"))
        assertEquals(null, footerModel("copilot", "● I read the file · then I stopped… Claude Sonnet 5.5"))
    }

    @Test fun aPiPaneOnARouteShowsTheModelThatAnsweredItsLastReply() = withComputer({ home ->
        """{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"term-1",
            "agent_session":{"agent":"pi","kind":"path","value":"${home.path}/a.jsonl"}}"""
    }) { vm, client, home ->
        val log = File(home, "a.jsonl")
        // An aborted reply names no model, so the one before it counts.
        log.writeText(reply("llmproxy/longcat", "LongCat-2.6") + reply("llmproxy/longcat", "LongCat-2.5") + reply("llmproxy/longcat", null))
        fun read(now: Long = System.currentTimeMillis()) = runBlocking { client.panes().also { client.logModels(it, now = now) } }
        fun shown(footer: String): String? {
            state(vm, "models", mapOf("p1" to footer))
            return vm.modelFor(server.id, "p1")
        }
        state(vm, "current", server)
        state(vm, "panes", read())
        assertEquals("LongCat-2.5 · medium · via llmproxy/longcat", shown("llmproxy/longcat · medium"))
        assertEquals("LongCat-2.5 · via llmproxy/longcat", shown("llmproxy/longcat"))
        // The route was changed since: nothing says which model answers on the new one.
        assertEquals("llmproxy/flagship__free · medium", shown("llmproxy/flagship__free · medium"))
        // The same reading on a server that is not the open one.
        state(vm, "serverPanes", mapOf(server.id to vm.panes))
        AppViewModel::class.java.getDeclaredField("modelCache").apply { isAccessible = true }.get(vm)
            .let { @Suppress("UNCHECKED_CAST") (it as MutableMap<String, Map<String, String>>)[server.id] = mapOf("p1" to "llmproxy/longcat · medium") }
        state(vm, "current", null)
        assertEquals("LongCat-2.5 · medium · via llmproxy/longcat", vm.modelFor(server.id, "p1"))
        // A footer that already names its versioned model stays as it is.
        state(vm, "current", server)
        log.appendText(reply("longcat__LongCat-2.5", "LongCat-2.5"))
        read(System.currentTimeMillis() + 60_000)
        assertEquals("LongCat-2.5 · medium", shown("LongCat-2.5 · medium"))
        assertEquals("llmproxy/longcat · medium", shown("llmproxy/longcat · medium"))
    }

    private fun piPane(home: File, log: String = "a.jsonl") = """{"pane_id":"p1","workspace_id":"w1","tab_id":"t1","agent":"pi","agent_status":"idle","cwd":"/fixture","terminal_id":"term-1",
            "agent_session":{"agent":"pi","kind":"path","value":"${home.path}/$log"}}"""

    @Test fun aSessionLogIsReadAboutOnceAMinute() = withComputer({ "" }) { _, _, home ->
        var log = "a.jsonl"
        File(home, "a.jsonl").writeText(reply("route/x", "Model-1"))
        File(home, "b.jsonl").writeText(reply("route/x", "Model-2"))
        val computer = Computer(home) { piPane(home, log) }
        fun read(client: Herdr) = runBlocking { client.logModels(client.panes()) }
        val open = client("minute-1", computer)
        repeat(3) { read(open) }
        read(client("minute-1", computer))
        assertEquals("one read for the list, the watcher and a new connection", 1, computer.scripts)
        log = "b.jsonl"
        read(open)
        assertEquals("a new session is read at once", 2, computer.scripts)
    }

    @Test fun theSameLogPathOnTwoServersKeepsTwoModels() = withComputer(::piPane) { vm, client, home ->
        val other = server.copy(id = "fixture-n", name = "Other")
        fun read(c: Herdr, answered: String): List<Pane> {
            File(home, "a.jsonl").writeText(reply("route/x", answered))
            return runBlocking { c.panes().also { c.logModels(it) } }
        }
        state(vm, "servers", listOf(server, other)); state(vm, "current", server)
        state(vm, "panes", read(client, "Model-1")); state(vm, "models", mapOf("p1" to "route/x"))
        read(client(other.id, Computer(home) { piPane(home) }), "Model-2")
        assertEquals("Model-1 · via route/x", vm.modelFor(server.id, "p1"))
    }

    @Test fun twoClaudePanesInOneFolderEachShowTheirOwnSessionsModel() = withComputer({
        listOf("p1" to "s-one", "p2" to "s-two").joinToString(",") { (id, session) ->
            """{"pane_id":"$id","workspace_id":"w1","tab_id":"$id","agent":"claude","agent_status":"idle","cwd":"/fixture","terminal_id":"$id",
                "agent_session":{"agent":"claude","kind":"id","value":"$session"}}"""
        }
    }) { _, client, home ->
        val dir = File(home, ".claude/projects/-fixture").apply { mkdirs() }
        File(dir, "s-one.jsonl").apply { writeText("{\"message\":{\"model\":\"claude-opus-5-6\"}}\n"); setLastModified(1_000_000_000_000) }
        File(dir, "s-two.jsonl").writeText("{\"message\":{\"model\":\"claude-haiku-5-5\"}}\n")
        assertEquals(mapOf("p1" to "Opus 5.6", "p2" to "Haiku 5.5"), runBlocking { client.logModels(client.panes()) })
    }

    // ---- Fit --------------------------------------------------------------------------------------

    private var phone by mutableStateOf(360)
    private var scale by mutableStateOf(1f)
    private var dark by mutableStateOf(false)
    private val wrong = mutableListOf<String>()

    private fun pane(id: String, agent: String, status: Status, tab: String = agent, stale: Boolean = false) =
        Pane(id, "t$id", "w1", agent, status, "", "/fixture/sample", tabLabel = tab, sessionId = "s$id", terminalId = "t$id", stale = stale)

    private fun nodes(m: SemanticsMatcher) = rule.onAllNodes(m, useUnmergedTree = true)

    /** The one text [text] is drawn whole, inside the phone. */
    private fun whole(text: String, at: String, within: SemanticsMatcher? = null) {
        val found = nodes(if (within == null) hasText(text) else hasText(text) and hasAnyAncestor(within))
        val n = found.fetchSemanticsNodes()
        if (n.size != 1) { wrong += "$at: \"$text\" is there ${n.size} times"; return }
        val out = mutableListOf<TextLayoutResult>()
        n[0].config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        val l = out.first()
        if (l.didOverflowHeight || (0 until l.lineCount).any { l.isLineEllipsized(it) || l.getLineRight(it) > l.size.width + 1 }) wrong += "$at: \"$text\" is cut"
        // Twelve letters a line at the least: a narrower column is a stack of scraps.
        if (l.lineCount > 1 + text.length / 12) wrong += "$at: \"$text\" takes ${l.lineCount} lines"
        if (n[0].boundsInRoot.right > phone * 2 + 1) wrong += "$at: \"$text\" runs off the phone"
    }

    /** What stands beside the text keeps its size and its place on the phone, over no text. */
    private fun beside(m: SemanticsMatcher, what: String, model: String, at: String) {
        val b = nodes(m).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        if (b == null) { wrong += "$at: no $what"; return }
        if (b.width < 20 || b.height < 20 || b.right > phone * 2 + 1) wrong += "$at: $what is squeezed ($b)"
        nodes(hasText(model)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.let { if (it.overlaps(b)) wrong += "$at: $what is over the model" }
    }

    private fun everySize(name: String, content: @androidx.compose.runtime.Composable () -> Unit, check: (String) -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                HerdrTheme(dark = dark) { Box(Modifier.width(phone.dp).height(1300.dp).background(Palette.Ground).testTag("phone")) { content() } }
            }
        }
        for (d in listOf(false, true)) for (w in listOf(320, 360, 411)) for (s in listOf(1f, 1.3f, 2f)) {
            dark = d; phone = w; scale = s
            rule.waitForIdle()
            check("$name at ${w}dp x$s${if (d) " dark" else ""}")
            rule.onNodeWithTag("phone").captureRoboImage("build/reports/tests/model-name/$name-$w-$s${if (d) "-dark" else ""}.png",
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test(timeout = 120_000) fun drawerRowsShowTheWholeModelAtEverySize() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val models = mapOf("p1" to longest, "p2" to "Opus 5.6 (1M)", "p3" to "GLM 5.3 Flash (Mistral Hosted) · high")
        try {
            state(vm, "servers", listOf(server)); state(vm, "current", server); state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane("p1", "pi", Status.IDLE, "pi-tmp3"), pane("p2", "claude", Status.WORKING), pane("p3", "vibe", Status.IDLE)))
            state(vm, "stalePanes", setOf("${server.id}|p2"))
            state(vm, "models", models)
            vm.toggleTemporary(server.id) // p1 is a temporary pane (2.3.1)
            vm.screen = Screen.Agent("p1")
            vm.setChatAnswerDraft(server.id, "p1", AppViewModel.ChatAnswerDraft(null, Prompt("Continue?", emptyList()), null, "Yes"))
            everySize("drawer", { SessionDrawer(vm) }) { at ->
                // Text search can keep paging at 320 dp and 2x font. Jump to the row, then check its text.
                val drawer = nodes(hasTestTag("session-drawer-list"))[0]
                for ((id, model) in models) {
                    drawer.performScrollToKey("${server.id}|$id")
                    whole(model, at)
                    if (id == "p1") {
                        beside(hasTestTag("drawer-pane-draft-${server.id}-p1"), "Draft", model, at)
                        whole("open", at)
                        // The server's row has a Draft badge of its own.
                        whole("Draft", at, hasTestTag("drawer-pane-draft-${server.id}-p1"))
                        beside(hasText("open"), "open", model, at)
                    }
                }
                drawer.performScrollToKey("${server.id}|p1")
                if (!dark && phone == 320 && scale == 2f) {
                    // At the size where text search stalled, the row must settle after the jump.
                    fun modelBounds() = nodes(hasText(longest))[0].fetchSemanticsNode().boundsInRoot
                    val settled = modelBounds()
                    repeat(100) { rule.mainClock.advanceTimeByFrame() }
                    assertEquals(at, settled, modelBounds())
                }
            }
        } finally {
            rule.runOnUiThread { vm.setChatAnswerDraft(server.id, "p1", null); vm.clearForTest() }
        }
    }

    @Test fun agentCardsShowTheWholeModelAtEverySize() {
        val cards = listOf(pane("p1", "pi", Status.WORKING, "sample", stale = true) to longest, pane("p2", "claude", Status.NEEDS_YOU, "sample") to "Opus 5.6 (1M)",
            pane("p3", "vibe", Status.IDLE, "sample") to "GLM 5.3 Flash (Mistral Hosted) · high")
        everySize("cards", {
            // TabsScreen measures each card in a scrolling list, even at the largest font.
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((p, model) in cards) PaneCard(p, "", model, null, checking = false, warningCount = 2.takeIf { p.id == "p1" }) {}
            }
        }) { at ->
            for ((_, model) in cards) whole(model, at)
            for (name in listOf("pi", "Claude", "Vibe")) whole("$name · sample", at)
            for (badge in listOf("⚠ 2", "Working", "stale", "Needs you", "Idle")) whole(badge, at)
            beside(hasTestTag("pane-stale-p1"), "stale", longest, at)
            beside(hasText("Working"), "Working", longest, at)
            beside(hasText("Needs you"), "Needs you", "Opus 5.6 (1M)", at)
        }
    }

    @Test fun anAgentWaitingOnAnotherServerShowsItsModel() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val other = server.copy(id = "fixture-o", name = "Other")
        try {
            val p = pane("p9", "codex", Status.NEEDS_YOU)
            state(vm, "servers", listOf(server, other)); state(vm, "current", server); state(vm, "link", Link.CONNECTED)
            val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
            @Suppress("UNCHECKED_CAST")
            (Fleet::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }.get(fleet) as MutableState<Any?>).value =
                mapOf(other.id to FleetState(other, listOf(p), null, 1L))
            AppViewModel::class.java.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
            AppViewModel::class.java.getDeclaredField("modelCache").apply { isAccessible = true }.get(vm)
                .let { @Suppress("UNCHECKED_CAST") (it as MutableMap<String, Map<String, String>>)[other.id] = mapOf("p9" to "GPT-6.3-Astra · medium") }
            rule.mainClock.autoAdvance = false // the list polls for as long as it is shown
            rule.setContent { TabsScreen(vm) }
            rule.mainClock.advanceTimeBy(500)
            assertEquals(1, nodes(hasText("GPT-6.3-Astra · medium")).fetchSemanticsNodes().size)
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }
}
