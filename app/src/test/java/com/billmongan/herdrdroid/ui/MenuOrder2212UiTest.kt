package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.12 (the user): in the drawer and in the card list's menu, Board and Questions sit above Settings, which is last. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h2000dp")
class MenuOrder2212UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun withBoard(test: (AppViewModel) -> Unit) {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        val server = Server(name = "Sample", host = "example.invalid", port = 22, user = "editor", herdrPath = "herdr")
        try {
            vm.saveServer(server)
            vm.boardStore.connected(server.id, "sample-board")
            test(vm)
        } finally {
            vm.deleteServer(server)
            vm.clearForTest()
        }
    }

    private fun assertAbove(upper: String, upperTop: Dp, lower: String, lowerTop: Dp) =
        assertTrue("$upper ($upperTop) must be above $lower ($lowerTop)", upperTop < lowerTop)

    @Test fun drawerListsBoardAndQuestionsAboveSettingsLast() = withBoard { vm ->
        rule.setContent { SessionDrawer(vm) }
        val board = rule.onNodeWithTag("drawer-board").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val questions = rule.onNodeWithTag("drawer-questions").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val settings = rule.onNodeWithText("Settings").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val servers = rule.onNodeWithText("Servers").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertAbove("Board", board, "Settings", settings)
        assertAbove("Questions", questions, "Settings", settings)
        assertAbove("Servers", servers, "Settings", settings)
        rule.onNodeWithText("Servers…").assertDoesNotExist()
        // 2.3.5: what you work with, then the app itself.
        val order = listOf("Waiting on you", "Board", "Coordinator", "Usage", "Servers", "Plugins", "Voice Control", "Notifications", "Diagnostics", "Settings")
        val tops = order.map { rule.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot().top }
        assertTrue("$order $tops", tops == tops.sorted() && tops.toSet().size == tops.size)
        for (gone in listOf("What's new", "Ask two agents", "Summary", "Search chats")) rule.onNodeWithText(gone).assertDoesNotExist()
    }

    @Test fun cardListMenuListsBoardAndQuestionsAboveSettingsLast() = withBoard { vm ->
        rule.mainClock.autoAdvance = false
        rule.setContent { TabsScreen(vm) }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithContentDescription("More").performClick()
        rule.mainClock.advanceTimeBy(500)
        val board = rule.onNodeWithText("Board").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val questions = rule.onNodeWithText("Waiting on you").assertIsDisplayed().getUnclippedBoundsInRoot().top
        val stop = rule.onNodeWithText("Stop everything", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot().top
        val settings = rule.onNodeWithText("Settings").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertAbove("Board", board, "Settings", settings)
        assertAbove("Questions", questions, "Settings", settings)
        assertAbove("Stop everything", stop, "Settings", settings)
        val plugins = rule.onNodeWithText("Plugins").assertIsDisplayed().getUnclippedBoundsInRoot().top
        assertAbove("Waiting on you", questions, "Plugins", plugins); assertAbove("Plugins", plugins, "Settings", settings)
    }
}
