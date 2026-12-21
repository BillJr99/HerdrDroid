package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.fleet.Fleet
import com.billmongan.herdrdroid.fleet.FleetState
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.ExecResult
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import kotlin.math.abs

/**
 * 2.2.15 (the user, 2026-12-05: "Herdrdroid should have a status color in the server list for when a
 * message draft is in the chat pane maybe a neon pink"): unit tests for status precedence,
 * neon pink hue and WCAG AA contrast across light and dark palettes, and AppViewModel draft queries.
 */
@RunWith(AndroidJUnit4::class)
class ChatDraftStatus2215Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    @After fun resetPalette() {
        Palette.dark = false
        Palette.variant = DarkPalette.STANDARD
        Palette.lightVariant = LightPalette.STANDARD
    }

    private fun server(id: String, name: String) =
        Server(id = id, name = name, host = "127.0.0.1", port = 22, user = "fixture", herdrPath = "herdr")

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        val f = owner.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(owner) as MutableState<Any?>).value = value
    }

    private fun hue(c: Color): Float {
        val r = c.red; val g = c.green; val b = c.blue
        val max = maxOf(r, g, b); val d = max - minOf(r, g, b)
        if (d == 0f) return 0f
        val h = when (max) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return if (h < 0f) h + 360f else h
    }

    private fun hueGap(a: Color, b: Color): Float {
        val d = abs(hue(a) - hue(b))
        return minOf(d, 360f - d)
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun everyPalette(check: (String) -> Unit) {
        Palette.dark = false
        for (lp in LightPalette.entries) {
            Palette.lightVariant = lp
            check("light:${lp.name}")
        }
        Palette.dark = true
        for (dp in DarkPalette.entries) {
            Palette.variant = dp
            check("dark:${dp.name}")
        }
    }

    @Test fun serverPrecedenceOrdersNeedsYouAndDownAboveChatDraftAndChatDraftAboveUp() {
        assertEquals(ServerStatusKind.NEEDS_YOU, serverStatusKind(AppViewModel.Health.NEEDS_YOU, hasChatDraft = true))
        assertEquals(ServerStatusKind.NEEDS_YOU, serverStatusKind(AppViewModel.Health.NEEDS_YOU, hasChatDraft = false))
        assertEquals(ServerStatusKind.DOWN, serverStatusKind(AppViewModel.Health.DOWN, hasChatDraft = true))
        assertEquals(ServerStatusKind.DOWN, serverStatusKind(AppViewModel.Health.DOWN, hasChatDraft = false))
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(AppViewModel.Health.UP, hasChatDraft = true))
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(AppViewModel.Health.CHECKING, hasChatDraft = true))
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(AppViewModel.Health.LOCKED, hasChatDraft = true))
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(null, hasChatDraft = true))
        assertEquals(ServerStatusKind.UP, serverStatusKind(AppViewModel.Health.UP, hasChatDraft = false))
        assertEquals(ServerStatusKind.UNCHECKED, serverStatusKind(null, hasChatDraft = false))
    }

    @Test fun drawerServerPrecedenceMatchesServerListAndReachability() {
        assertEquals(ServerStatusKind.NEEDS_YOU, drawerServerStatusKind(AppViewModel.Health.NEEDS_YOU, reachable = true, hasChatDraft = true))
        assertEquals(ServerStatusKind.DOWN, drawerServerStatusKind(null, reachable = false, hasChatDraft = true))
        assertEquals(ServerStatusKind.DOWN, drawerServerStatusKind(AppViewModel.Health.DOWN, reachable = null, hasChatDraft = true))
        assertEquals(ServerStatusKind.CHAT_DRAFT, drawerServerStatusKind(AppViewModel.Health.UP, reachable = true, hasChatDraft = true))
        assertEquals(ServerStatusKind.CHAT_DRAFT, drawerServerStatusKind(null, reachable = null, hasChatDraft = true))
        assertEquals(ServerStatusKind.UP, drawerServerStatusKind(null, reachable = true, hasChatDraft = false))
        assertEquals(ServerStatusKind.UNCHECKED, drawerServerStatusKind(null, reachable = null, hasChatDraft = false))
    }

    @Test fun knownWorkingServerIsBlueOnlyWhenReachableAndBelowHigherAttention() {
        val up = AppViewModel.Health.UP
        val needsYou = AppViewModel.Health.NEEDS_YOU
        assertEquals(ServerStatusKind.WORKING, serverStatusKind(up, false, hasWorkingPane = true))
        assertEquals(ServerStatusKind.UP, serverStatusKind(up, false, hasWorkingPane = false))
        assertEquals(ServerStatusKind.CHAT_DRAFT, serverStatusKind(up, true, hasWorkingPane = true))
        assertEquals(ServerStatusKind.NEEDS_YOU, serverStatusKind(needsYou, true, hasWorkingPane = true))
        assertEquals(ServerStatusKind.DOWN, serverStatusKind(AppViewModel.Health.DOWN, true, hasWorkingPane = true))
        assertEquals(ServerStatusKind.UNCHECKED, serverStatusKind(null, false, hasWorkingPane = true))
        assertEquals(ServerStatusKind.WORKING, drawerServerStatusKind(null, true, false, hasWorkingPane = true))
        assertEquals(ServerStatusKind.DOWN, drawerServerStatusKind(needsYou, false, true, hasWorkingPane = true))
        assertEquals("Alpha: working", serverStatusDescription("Alpha", ServerStatusKind.WORKING, 0))
    }

    @Test fun panePrecedenceKeepsNeedsYouOrangeAndOverridesWorkingDoneIdleAndTerminalDraft() {
        assertFalse(showsChatDraft(Status.NEEDS_YOU, chatDraft = true))
        assertEquals("Needs you", look(Status.NEEDS_YOU, draft = false, chatDraft = true).label)
        assertEquals(Palette.OrangeInk, look(Status.NEEDS_YOU, draft = false, chatDraft = true).ink)

        for (s in listOf(Status.WORKING, Status.DONE, Status.IDLE, Status.UNKNOWN)) {
            assertTrue("$s with chatDraft", showsChatDraft(s, chatDraft = true))
            val l = look(s, draft = true, chatDraft = true)
            assertEquals("Draft", l.label)
            assertEquals(Palette.DraftPinkInk, l.ink)
            assertEquals(Palette.DraftPinkSoft, l.bg)
        }
        assertEquals(Palette.Purple, look(Status.IDLE, draft = true, chatDraft = false).ink)
    }

    @Test fun onlyWaitingCommandsOverrideLiveWorkAndPaneDraftsLeadQuestions() {
        val busy = Pane("busy", "t1", "w1", "pi", Status.WORKING, "", "/fixture")
        val done = busy.copy(id = "done", status = Status.DONE)
        val commands = commandPaneIds(listOf(busy, done)) { it.id == "done" }
        assertEquals(setOf("done"), commands)
        val order = listOf(
            paneAttention(Status.DONE, blocked = true, draft = true),
            paneAttention(Status.NEEDS_YOU, pending = true, command = true, draft = true),
            paneAttention(done.status, command = done.id in commands),
            paneAttention(busy.status, command = busy.id in commands),
            paneAttention(done.status),
        )
        assertEquals(listOf(PaneAttention.BLOCKED, PaneAttention.DRAFT, PaneAttention.QUESTION,
            PaneAttention.WORKING, PaneAttention.DONE), order)
        assertEquals(order, order.sorted())
        assertEquals("Unavailable", look(Status.DONE, draft = true, blocked = true).label)
        assertEquals("Draft", look(Status.NEEDS_YOU, draft = true, command = true).label)
        assertEquals("Draft", look(Status.WORKING, draft = true).label)
    }

    @Test fun attentionOrdersEveryHigherAndLowerPairAndPicksTheMatchingColor() {
        val cases = listOf(
            Triple(Status.NEEDS_YOU, true, true) to Palette.Red,
            Triple(Status.NEEDS_YOU, true, false) to Palette.OrangeInk,
            Triple(Status.WORKING, true, false) to Palette.DraftPinkInk,
            Triple(Status.WORKING, false, false) to Palette.Blue,
            Triple(Status.DONE, false, false) to Palette.Green,
            Triple(Status.IDLE, false, false) to Palette.Muted,
            Triple(Status.UNKNOWN, false, false) to Palette.Muted,
        )
        for ((i, case) in cases.withIndex()) {
            val (flags, color) = case
            val (status, pending, blocked) = flags
            val priority = paneAttention(status, pending, blocked)
            assertEquals(color, look(status, chatDraft = pending, blocked = blocked).ink)
            for ((lower, _) in cases.drop(i + 1)) {
                assertTrue("$flags should precede $lower", priority < paneAttention(lower.first, lower.second, lower.third))
            }
        }
        assertEquals(ServerStatusKind.DOWN, drawerServerStatusKind(AppViewModel.Health.NEEDS_YOU, false, true))
    }

    @Test fun paneBadgesAndSessionsTreatOnlyPeerFleetErrorsAsBlocked() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val home = server("srv-1", "One")
        val peer = server("srv-2", "Two")
        val pane = Pane("p1", "t1", "w1", "claude", Status.WORKING, "", "/fixture")
        val fleet = Fleet(vm.viewModelScope, { Credentials(null, null) }, { null }, {})
        try {
            state(vm, "servers", listOf(home, peer))
            state(vm, "current", home)
            state(vm, "panes", listOf(pane))
            vm.javaClass.getDeclaredField("fleet").apply { isAccessible = true }.set(vm, fleet)
            state(fleet, "states", listOf(home, peer).associate {
                it.id to FleetState(it, listOf(pane), "Fixture watcher error", 0)
            })

            val sessions = vm.sessions().associateBy { it.server.id }
            assertFalse(sessions.getValue(home.id).blocked)
            assertTrue(sessions.getValue(peer.id).blocked)
            assertFalse(vm.paneBadgesBlocked(home.id))
            assertTrue("A peer watcher error should block its pane badges", vm.paneBadgesBlocked(peer.id))

            state(fleet, "states", fleet.states + (peer.id to fleet.states.getValue(peer.id).copy(error = null)))
            assertFalse(vm.paneBadgesBlocked(peer.id))
            state(vm, "serverHealth", mapOf(home.id to AppViewModel.ServerHealth(AppViewModel.Health.DOWN, "", 0)))
            assertTrue(vm.paneBadgesBlocked(home.id))
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun queuedMessagesMakeOnlyTheirOwnLivePanePinkInTheSessionOrder() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val home = server("srv-1", "One")
        val other = server("srv-2", "Two")
        val working = Pane("z", "z", "w1", "claude", Status.WORKING, "", "/fixture")
        val pink = working.copy(id = "y", tabId = "y")
        val question = working.copy(id = "x", tabId = "x", status = Status.NEEDS_YOU)
        try {
            state(vm, "servers", listOf(home, other))
            state(vm, "current", home)
            state(vm, "panes", listOf(working, pink, question))
            state(vm, "serverPanes", mapOf(other.id to listOf(working)))
            state(vm, "queued", listOf(
                AppViewModel.QueuedPrompt(1, home.id, pink.id, "waiting"),
                AppViewModel.QueuedPrompt(2, home.id, question.id, "waiting on a question"),
                AppViewModel.QueuedPrompt(3, other.id, working.id, "waiting on another server"),
                AppViewModel.QueuedPrompt(4, home.id, "closed", "not visible"),
            ))
            assertEquals(setOf(pink.id, question.id), vm.pendingMessagePaneIds(home.id))
            assertEquals(setOf(working.id), vm.pendingMessagePaneIds(other.id))
            assertEquals(listOf(question.id, pink.id, working.id),
                vm.sessions().filter { it.server.id == home.id }.map { it.pane.id })
        } finally {
            state(vm, "queued", emptyList<AppViewModel.QueuedPrompt>())
            vm.clearForTest()
        }
    }

    @Test fun statusDescriptionsAndBadgeLabelsKeepDraftSignalAccessible() {
        assertEquals("Draft", serverDraftBadgeLabel(1))
        assertEquals("2 drafts", serverDraftBadgeLabel(2))
        assertEquals("Alpha: unsent chat draft", serverStatusDescription("Alpha", ServerStatusKind.CHAT_DRAFT, 1))
        assertEquals("Alpha: 2 unsent chat drafts", serverStatusDescription("Alpha", ServerStatusKind.CHAT_DRAFT, 2))
        assertEquals("Alpha: needs you, unsent chat draft", serverStatusDescription("Alpha", ServerStatusKind.NEEDS_YOU, 1))
        assertEquals("Alpha: unreachable, 2 unsent chat drafts", serverStatusDescription("Alpha", ServerStatusKind.DOWN, 2))
        assertEquals("Alpha: up", serverStatusDescription("Alpha", ServerStatusKind.UP, 0))
        assertEquals("Claude: unsent chat draft", paneChatDraftDescription("Claude"))
    }

    @Test fun neonPinkHueAndContrastMeetWcagAcrossAllLightAndDarkPalettes() {
        everyPalette { where ->
            val dotHue = hue(Palette.DraftPink)
            assertTrue("$where dot hue $dotHue not neon pink", dotHue in 300f..325f)
            for ((name, other) in listOf(
                "Orange" to Palette.Orange,
                "Green" to Palette.Green,
                "Blue" to Palette.Blue,
            )) {
                val gap = hueGap(Palette.DraftPink, other)
                assertTrue("$where dot vs $name hue gap $gap < 35", gap >= 35f)
            }
            val dotCardContrast = contrast(Palette.DraftPink, Palette.Card)
            assertTrue("$where dot on card contrast $dotCardContrast < 3.0", dotCardContrast >= 3.0)
            val inkSoftContrast = contrast(Palette.DraftPinkInk, Palette.DraftPinkSoft)
            assertTrue("$where ink on soft contrast $inkSoftContrast < 4.5", inkSoftContrast >= 4.5)
            val inkTileContrast = contrast(Palette.DraftPinkInk, Palette.DraftPinkTile)
            assertTrue("$where ink on tile contrast $inkTileContrast < 4.5", inkTileContrast >= 4.5)
            val inkCardContrast = contrast(Palette.DraftPinkInk, Palette.Card)
            assertTrue("$where ink on card contrast $inkCardContrast < 4.5", inkCardContrast >= 4.5)
        }
        // Standard light and dark also keep neon pink distinct from purple remote-terminal draft
        // (some third-party themes intentionally remap Purple to pink/mauve).
        Palette.dark = false; Palette.lightVariant = LightPalette.STANDARD
        assertTrue("light standard purple gap", hueGap(Palette.DraftPink, Palette.Purple) >= 35f)
        Palette.dark = true; Palette.variant = DarkPalette.STANDARD
        assertTrue("dark standard purple gap", hueGap(Palette.DraftPink, Palette.Purple) >= 35f)
    }

    @Test fun viewModelTracksComposerAndAnswerDraftsAcrossPanesAndServersAndClearsCleanly() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val s1 = server("srv-1", "One")
        val s2 = server("srv-2", "Two")
        try {
            state(vm, "servers", listOf(s1, s2))
            state(vm, "current", s1)
            assertFalse(vm.hasChatDraft(s1.id))
            assertFalse(vm.hasChatDraft(s2.id))

            // Blank whitespace does not count as an unsent draft.
            vm.setComposerDraft("p1", "   ")
            assertFalse(vm.hasChatDraft(s1.id))

            // Composer draft on server 1, pane p1 only marks server 1 and pane p1.
            vm.setComposerDraft("p1", "check logs")
            assertTrue(vm.hasChatDraft(s1.id))
            assertTrue(vm.hasChatDraft(s1.id, "p1"))
            assertFalse(vm.hasChatDraft(s1.id, "p2"))
            assertFalse(vm.hasChatDraft(s2.id))
            assertEquals(setOf("p1"), vm.chatDraftPaneIds(s1.id))

            // Chat answer draft on server 2 marks server 2 independently.
            val prompt = Prompt("Proceed?", emptyList())
            val answerDraft = AppViewModel.ChatAnswerDraft(null, prompt, null, "Yes, run tests")
            vm.setChatAnswerDraft(s2.id, "p3", answerDraft)
            assertTrue(vm.hasChatDraft(s2.id))
            assertTrue(vm.hasChatDraft(s2.id, "p3"))
            assertEquals(setOf("p3"), vm.chatDraftPaneIds(s2.id))

            // Clearing composer draft clears server 1 while keeping server 2.
            vm.clearComposerDraft("p1")
            assertFalse(vm.hasChatDraft(s1.id))
            assertFalse(vm.hasChatDraft(s1.id, "p1"))
            assertTrue(vm.hasChatDraft(s2.id))

            // Clearing chat answer draft clears server 2.
            vm.setChatAnswerDraft(s2.id, "p3", null)
            assertFalse(vm.hasChatDraft(s2.id))
            assertEquals(emptySet<String>(), vm.chatDraftPaneIds(s2.id))
        } finally {
            state(vm, "current", s1)
            vm.clearComposerDraft("p1")
            vm.setChatAnswerDraft(s2.id, "p3", null)
            vm.clearForTest()
        }
    }

    @Test fun closedOrMissingPanesDropFromDraftStatusAndClearOnCloseSession() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val s1 = server("srv-1", "One")
        val s2 = server("srv-2", "Two")
        val p1 = Pane("p1", "t1", "w1", "claude", Status.IDLE, "claude", "/fixture/claude", sessionId = "s1", terminalId = "term1")
        val p2 = Pane("p2", "t2", "w1", "codex", Status.DONE, "codex", "/fixture/codex", sessionId = "s2", terminalId = "term2")
        try {
            state(vm, "servers", listOf(s1, s2))
            state(vm, "current", s1)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(p1, p2))
            state(vm, "serverPanes", mapOf(s2.id to listOf(Pane("p3", "t3", "w1", "hermes", Status.IDLE, "", "/fixture/h"))))

            vm.setComposerDraft("p1", "draft on p1")
            vm.setComposerDraft("p2", "draft on p2")
            vm.setChatAnswerDraft(s1.id, "p1", AppViewModel.ChatAnswerDraft(null, Prompt("Proceed?", emptyList()), null, "Yes"))
            vm.setChatAnswerDraft(s2.id, "p3", AppViewModel.ChatAnswerDraft(null, Prompt("Continue?", emptyList()), null, "Go"))
            assertEquals(setOf("p1", "p2"), vm.chatDraftPaneIds(s1.id))
            assertEquals(setOf("p3"), vm.chatDraftPaneIds(s2.id))

            // If p1 closes on the computer and disappears from panes / serverPanes, its draft no longer lights the server.
            state(vm, "panes", listOf(p2))
            state(vm, "serverPanes", mapOf(s2.id to emptyList<Pane>()))
            assertEquals(setOf("p2"), vm.chatDraftPaneIds(s1.id))
            assertFalse(vm.hasChatDraft(s1.id, "p1"))
            assertFalse(vm.hasChatDraft(s2.id))

            // Restore p1 and run closeSession end-to-end: stored composer + answer drafts for p1 are removed.
            state(vm, "panes", listOf(p1, p2))
            vm.setComposerDraft("p1", "draft on p1")
            val paneJson = """{"result":{"panes":[{"pane_id":"p1","tab_id":"t1","workspace_id":"w1","agent":"claude","agent_status":"idle","cwd":"/fixture/claude","agent_session":{"kind":"id","agent":"claude","value":"s1"},"terminal_id":"term1"}]}}"""
            val afterJson = """{"result":{"panes":[{"pane_id":"p2","tab_id":"t2","workspace_id":"w1","agent":"codex","agent_status":"done","cwd":"/fixture/codex","agent_session":{"kind":"id","agent":"codex","value":"s2"},"terminal_id":"term2"}]}}"""
            var closedOnHost = false
            val cmds = object : Herdr.Commands {
                override val connection: Any = Any()
                override suspend fun bulk(command: String) = ExecResult(0, "", "")
                override suspend fun immediate(command: String, timeoutSeconds: Long, expectedConnection: Any?): ExecResult {
                    if ("'tab' 'close'" in command) closedOnHost = true
                    val out = when {
                        "'pane' 'list'" in command -> if (closedOnHost) afterJson else paneJson
                        else -> """{"ok":true}"""
                    }
                    return ExecResult(0, out, "")
                }
            }
            val ssh = HerdrSsh(s1.host, s1.port, s1.user, Credentials(null, null), null, { null })
            vm.herdr = Herdr(ssh, s1.herdrPath, Backend.TUI, null, cmds)

            vm.closeSession(s1.id, p1)
            for (i in 0 until 40) {
                if (closedOnHost && !vm.hasChatDraft(s1.id, "p1")) break
                shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            }
            assertTrue("tab closed on host", closedOnHost)
            assertEquals("", vm.composerDraft("p1"))
            assertEquals(null, vm.chatAnswerDraft(s1.id, "p1"))
            assertFalse(vm.hasChatDraft(s1.id, "p1"))
            assertEquals(setOf("p2"), vm.chatDraftPaneIds(s1.id))
        } finally {
            state(vm, "current", s1)
            vm.clearComposerDraft("p1")
            vm.clearComposerDraft("p2")
            vm.setChatAnswerDraft(s1.id, "p1", null)
            vm.setChatAnswerDraft(s2.id, "p3", null)
            vm.clearForTest()
        }
    }
}
