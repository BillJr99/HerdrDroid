package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.15 (the user, 2026-12-04: "in the provider menu on the left ... it doesn't say what model oh my pi is
 * using like it does for the others"; the Vibe row kept another model): each drawer row shows the model
 * its own pane's footer names, read from live captures, and a label goes when another occupant is in the pane.
 */
@RunWith(AndroidJUnit4::class)
class DrawerModelLabel2215UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun res(path: String) = checkNotNull(javaClass.getResource(path)) { path }.readText()
    private val server = Server(id = "fixture-d", name = "Lab", host = "127.0.0.1", port = 1, user = "fixd", herdrPath = "/fixture/herdr")
    private fun pane(id: String, agent: String, session: String) =
        Pane(id, "w1:t$id", "w1", agent, Status.IDLE, "", "/fixture/$agent", tabLabel = agent, sessionId = session, terminalId = "t$id")

    // Quota and hold labels can put later rows below the fold on a short screen.
    private fun checkRow(label: String) {
        rule.onNodeWithTag("session-drawer-list").performScrollToNode(hasText(label))
        rule.onNodeWithText(label).assertIsDisplayed()
    }

    @Test fun temporaryPiLabelUsesItsOwnCompactFooter() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val pi = pane("3", "pi", "s3").copy(tabLabel = "pi-tmp3")
            state(vm, "servers", listOf(server))
            state(vm, "current", server)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pi))
            vm.toggleTemporary(server.id) // a temporary pane is under a closed line (2.3.1)
            record(vm, pi, "\u001b[2m↑330k ↓202k R48M CH99.9% 46.8%/1.0M (auto) longcat__LongCat-2.6-Flash-Preview • medium\u001b[0m", 1)
            assertEquals("LongCat-2.6-Flash-Preview · medium", vm.modelLine(pi.id))
            rule.setContent { SessionDrawer(vm) }
            checkRow("LongCat-2.6-Flash-Preview · medium")
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun everyRowShowsItsOwnPanesModelAndAReplacedOccupantLosesIt() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            val omp = pane("1", "omp", "s1")
            val vibe = pane("2", "vibe", "s2")
            val pi = pane("3", "pi", "s3")
            state(vm, "servers", listOf(server))
            state(vm, "current", server)
            state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(omp, vibe, pi))
            record(vm, omp, res("/screens/omp/live-2026-12-04-2215/omp-idle.ansi"), 1)
            record(vm, vibe, res("/screens/vibe/live-2026-11-20-composer/empty.ansi"), 2)
            record(vm, pi, res("/screens/pi/live-2026-12-04-2215/pi-idle.ansi"), 3)
            assertEquals("llmproxy/flagship__free", vm.modelFor(server.id, "1"))
            assertEquals("Mistral Medium 3.5 · high", vm.modelFor(server.id, "2"))
            assertEquals("llmproxy/flagship__free · medium", vm.modelFor(server.id, "3"))
            rule.setContent { SessionDrawer(vm) }
            checkRow("llmproxy/flagship__free")
            checkRow("Mistral Medium 3.5 · high")
            checkRow("llmproxy/flagship__free · medium")
            // No row carries another pane's model.
            assertEquals(1, rule.onAllNodesWithText("Mistral Medium", substring = true).fetchSemanticsNodes().size)

            // Vibe restarted on another session: its old label goes before anything else is read ...
            val restarted = vibe.copy(sessionId = "s2b")
            rule.runOnIdle {
                state(vm, "panes", listOf(omp, restarted, pi))
                vm.forgetReplacedModels(server.id, listOf(omp, restarted, pi))
            }
            rule.runOnIdle { assertNull(vm.modelFor(server.id, "2")) }
            checkRow("Lab · vibe")
            assertEquals("llmproxy/flagship__free", vm.modelFor(server.id, "1"))
            // ... and the new session's own footer names its model on the next read.
            rule.runOnIdle { record(vm, restarted, res("/screens/vibe/live-2026-12-04-2215/vibe-idle-empty.ansi"), 4) }
            checkRow("GLM 5.3 Flash (Mistral Hosted) · high")
        } finally {
            vm.clearForTest()
        }
    }

    private fun record(vm: AppViewModel, p: Pane, screen: String, sequence: Long) {
        val m = AppViewModel::class.java.getDeclaredMethod("recordModelFooter", String::class.java, Pane::class.java,
            String::class.java, Long::class.javaPrimitiveType).apply { isAccessible = true }
        m.invoke(vm, server.id, p, screen, sequence)
    }

    private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (field(owner, "$name\$delegate").get(owner) as MutableState<Any?>).value = value
    }
}
