package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppScreens
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.2: a toast is a note under the page's own title row, never over it or its buttons. Each page draws the same
 * host ([ScreenToast]); this checks the message's bounds against the title on every page that shows one, in portrait,
 * landscape and at 1.5x text.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1400dp")
class ToastHostTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val rig = AskRig()
    private val vm get() = rig.vm

    @After fun close() = rig.close()

    private val text = "A note long enough to wrap on a narrow phone, so the bounds check covers more than one line."

    private fun page(font: Float = 1f, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(
                LocalToast provides text,
                LocalDensity provides Density(LocalDensity.current.density, font),
            ) { content() }
        }
        rule.waitForIdle()
    }

    /** The toast's top must be at or below the title text's bottom: it never crosses the title bar. */
    private fun assertBelow(title: String) {
        val toast = rule.onNodeWithTag("toast").fetchSemanticsNode().boundsInRoot
        val bar = rule.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
        assertTrue("toast $toast crosses the title \"$title\" ending at ${bar.bottom}", toast.top >= bar.bottom - 1f)
    }

    private fun assertBelowTag(tag: String) {
        val toast = rule.onNodeWithTag("toast").fetchSemanticsNode().boundsInRoot
        val bar = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("toast $toast crosses the title bar $tag ending at ${bar.bottom}", toast.top >= bar.bottom - 1f)
    }

    @Test fun waitingOnYou() = page { QuestionsScreen(vm) }.also { assertBelow("Waiting on you") }

    @Test fun agentList() = page { TabsScreen(vm) }.also { assertBelow("fixture-a") }

    @Test fun chat() = page { AgentScreen(vm, "p1") }.also { assertBelowTag("pane-title-bar") }

    @Test fun usage() = page { UsageScreen(vm) }.also { assertBelow("Usage") }

    @Test fun plugins() = page { PluginsScreen(vm, Screen.Home) }.also { assertBelow("Plugins") }

    @Test fun settings() = page { SettingsScreen(vm, Screen.Home) }.also { assertBelow("Settings") }

    @Test fun home() = page { HomeScreen(vm) }.also { assertBelow("HerdrDroid") }

    @Test fun searchAll() = page { SearchAllScreen(vm) }.also { assertBelow("Search chats") }

    @Test fun search() = page { SearchScreen(vm) }.also { assertBelow("Past conversations") }

    @Test fun whatsNew() = page { WhatsNewScreen(vm) }.also { assertBelow("What's new") }

    @Test fun summary() = page { SummaryPage(com.billmongan.herdrdroid.away.Summary(emptyList(), emptyList(), emptyList(), emptyList(), 0), {}, {}) }.also { assertBelow("Summary") }

    @Test
    @Config(qualifiers = "w1400dp-h420dp")
    fun waitingOnYouInLandscape() = page { QuestionsScreen(vm) }.also { assertBelow("Waiting on you") }

    @Test
    @Config(qualifiers = "w320dp-h1400dp")
    fun waitingOnYouAtLargeFont() = page(font = 1.5f) { QuestionsScreen(vm) }.also { assertBelow("Waiting on you") }

    /** The same check through the app's own root, where the old overlay covered the title bar on Waiting on you. */
    @Test fun waitingOnYouThroughAppScreens() {
        rule.runOnUiThread { vm.screen = Screen.Questions; vm.toast = text }
        rule.setContent { AppScreens(vm) }
        rule.waitForIdle()
        // The closed left menu has an entry of the same name, off the screen to the left.
        val toast = rule.onNodeWithTag("toast").fetchSemanticsNode().boundsInRoot
        val titles = rule.onAllNodesWithText("Waiting on you", useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot to it.size }.filter { it.first.x >= 0f }
        org.junit.Assert.assertEquals("titles on the screen", 1, titles.size)
        assertTrue("toast $toast crosses the title $titles", toast.top >= titles.single().let { it.first.y + it.second.height } - 1f)
    }

    /** A button must not move under a finger when a note comes or goes. */
    @Test fun theNoteMovesNothing() {
        var note by androidx.compose.runtime.mutableStateOf<String?>(null)
        rule.setContent { CompositionLocalProvider(LocalToast provides note) { WhatsNewScreen(vm) } }
        fun places() = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode().let { root ->
            fun all(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.geometry.Rect> =
                (if (n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { null } == "toast") emptyList() else listOf(n.boundsInRoot)) + n.children.flatMap(::all)
            all(root)
        }
        val before = places()
        rule.runOnIdle { note = text }
        rule.onNodeWithTag("toast").assertExists()
        org.junit.Assert.assertEquals(before, places())
    }
}
