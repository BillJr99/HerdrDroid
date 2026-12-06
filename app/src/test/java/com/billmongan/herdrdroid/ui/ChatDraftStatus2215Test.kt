package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * 2.2.15 (Bill, 2026-12-05: "Herdrdroid should have a status color in the server list for when a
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
    private fun state(vm: AppViewModel, name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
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
}
