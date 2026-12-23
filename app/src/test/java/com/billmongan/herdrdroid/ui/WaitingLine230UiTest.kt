package com.billmongan.herdrdroid.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AskRig
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.TranscriptMode
import com.billmongan.herdrdroid.transcript.UserItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 2.3.0: the requests of other chats are a line under a chat's title bar. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w360dp-h2400dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaitingLine230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private var scale by mutableStateOf(1f)
    private var back: OnBackPressedDispatcher? = null

    private fun chat(test: AskRig.() -> Unit) {
        val rig = AskRig()
        try {
            rig.vm.screen = Screen.Agent("p1")
            rig.state("transcriptState", TranscriptMode.ON)
            rig.field("transcriptPane").set(rig.vm, "p1")
            rig.state("transcriptItems", listOf(UserItem("u", "first message")))
            rig.test()
        } finally { rule.runOnUiThread { rig.close() } }
    }

    private fun AskRig.show(pane: String = "p1") {
        rule.runOnUiThread { read(); idle() }
        rule.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            HerdrTheme(dark = false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { AgentScreen(vm, pane, readScreen = {}) }
            }
        }
        rest()
    }

    private fun rest() { rule.mainClock.advanceTimeBy(600); rule.waitForIdle() }
    private fun tap(tag: String) {
        try { rule.onNodeWithTag(tag).performScrollTo() } catch (_: AssertionError) { }
        rest(); rule.onNodeWithTag(tag).performClick(); rest()
    }
    private fun bounds(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
    private fun gone(tag: String) = rule.onAllNodesWithTag(tag).assertCountEquals(0)

    @Test fun theLineIsUnderTheTitleBarAboveTheFirstMessageAndTakesNoRoomWithoutOthers() = chat {
        show()
        for (s in listOf(1f, 2f)) {
            rule.runOnIdle { a.items.clear(); scale = s; read(); idle() }; rest()
            gone("queue-others")
            val without = rule.onNodeWithText("first message").getUnclippedBoundsInRoot().top
            for ((n, words) in listOf(1 to "1 more request waits in another chat", 2 to "2 more requests wait in other chats")) {
                rule.runOnIdle { a.ask("Q-$n", tab = "elsewhere"); read(); idle() }; rest()
                rule.onNodeWithTag("queue-others").assertIsDisplayed().assertTextEquals(words)
                val line = bounds("queue-others")
                val first = rule.onNodeWithText("first message").getUnclippedBoundsInRoot().top
                assertTrue("$s $n $line", line.top >= bounds("pane-title-bar").bottom && line.bottom <= first && first > without)
            }
        }
    }

    @Test fun aTapOpensTheList() = chat {
        a.ask("Q-1", tab = "elsewhere"); show()
        tap("queue-others")
        assertEquals(Screen.Questions, vm.screen)
    }

    @Test fun theLineStaysOffForThisChatsOwnRequest() = chat {
        a.ask("Q-1"); show()
        gone("queue-others")
        rule.onNodeWithTag("ask-summary").assertExists()
    }
}
