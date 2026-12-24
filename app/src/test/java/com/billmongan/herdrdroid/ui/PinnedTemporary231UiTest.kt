package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1: the drawer and the agent list fold temporary panes and put pinned ones first. */
@RunWith(AndroidJUnit4::class)
class PinnedTemporary231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "fixture-s", name = "Sample", host = "example.invalid", port = 22, user = "editor", herdrPath = "herdr")

    private fun pane(id: String, label: String, status: Status = Status.IDLE) =
        Pane(id, "w1:t$id", "w1", "pi", status, "", "/fixture/$label", tabLabel = label, terminalId = "t$id")

    @Suppress("UNCHECKED_CAST")
    private fun state(owner: Any, name: String, value: Any?) {
        (owner.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(owner) as MutableState<Any?>).value = value
    }

    private fun withPanes(body: (AppViewModel) -> Unit) {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            state(vm, "servers", listOf(server)); state(vm, "current", server); state(vm, "link", Link.CONNECTED)
            state(vm, "panes", listOf(pane("1", "main"), pane("2", "pi-tmp1"), pane("3", "pi-tmp2", Status.NEEDS_YOU)))
            body(vm)
        } finally {
            rule.runOnUiThread { vm.clearForTest() }
        }
    }

    @Test fun drawerFoldsTemporaryPanesButNotOneThatWaits() = withPanes { vm ->
        rule.setContent { SessionDrawer(vm) }
        val list = rule.onNodeWithTag("session-drawer-list")
        list.performScrollToNode(hasText("! pi · pi-tmp2"))
        list.performScrollToNode(hasText("Temporary panes (-tmpX) · 1", substring = true))
        rule.onNodeWithContentDescription("1 temporary panes, names ending in tmp and a number").assertExists()
        rule.onNodeWithText("pi · pi-tmp1").assertDoesNotExist()
        rule.onNodeWithTag("temporary-${server.id}").performClick()
        list.performScrollToNode(hasText("pi · pi-tmp1"))
        rule.onNodeWithText("pi · pi-tmp1").assertIsDisplayed()
    }

    @Test fun longPressOnACardPinsIt() = withPanes { vm ->
        rule.mainClock.autoAdvance = false // the list polls for as long as it is shown
        rule.setContent { TabsScreen(vm) }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("pi · main").performTouchInput { longClick() }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Pin to the top").performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("pi · main  ★").assertIsDisplayed()
    }
}
