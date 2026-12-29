package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.ui.SettingsPart
import com.billmongan.herdrdroid.voice.LocalVoiceUi
import com.billmongan.herdrdroid.voice.VoiceRoute
import com.billmongan.herdrdroid.voice.VoiceUi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.3.10 (hd2310-navigation): a trip into settings or a detail page keeps the screen's scroll,
 * filter and draft, and a switch of server never shows another server's copy. The app's own screen
 * host ([com.billmongan.herdrdroid.AppScreens]) is under test, the way MainActivity draws it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w420dp-h1000dp")
class NavigationContext2310Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val a = Server(id = "srv-a", name = "Alpha", host = "127.0.0.1", port = 1, user = "a", herdrPath = "/fixture/herdr")
    private val b = Server(id = "srv-b", name = "Beta", host = "127.0.0.2", port = 1, user = "b", herdrPath = "/fixture/herdr")

    @After fun close() { vm.clearForTest() }

    private fun pane(id: String, agent: String, status: Status, tag: String) =
        Pane(id, "tab-$id", "w1", agent, status, "$agent · $tag", "/fixture", tabLabel = tag)

    private fun on(server: Server, panes: List<Pane>) {
        state("current", server)
        state("panes", panes)
    }

    private fun show(screen: Screen) {
        rule.runOnUiThread { vm.screen = screen }
        rule.waitForIdle()
    }

    private fun field(name: String) = AppViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (field("$name\$delegate").get(vm) as MutableState<Any?>).value = value
    }

    @Test fun tabsFilterSurvivesSettingsAndBack() {
        on(a, listOf(pane("w1:p1", "claude", Status.WORKING, "one"), pane("w1:p2", "codex", Status.IDLE, "two")))
        rule.setContent {
            CompositionLocalProvider(LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {})) {
                AppScreens(vm)
            }
        }
        show(Screen.Tabs)
        rule.onNodeWithText("Working 1").performClick()
        rule.onNodeWithText("Claude · one").assertIsDisplayed()
        rule.onNodeWithText("Codex · two").assertDoesNotExist()

        // Settings, then Back to the same tabs: the filter is still the one that was left.
        show(Screen.Settings(Screen.Tabs))
        show(Screen.Tabs)
        rule.onNodeWithText("Working 1").assertIsDisplayed()
        rule.onNodeWithText("Codex · two").assertDoesNotExist()
    }

    @Test fun tabsScrollSurvivesSettingsAndBack() {
        on(a, (1..40).map { pane("w1:p$it", "codex", Status.IDLE, "row$it") })
        rule.setContent {
            CompositionLocalProvider(LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {})) {
                AppScreens(vm)
            }
        }
        show(Screen.Tabs)
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Codex · row40"))
        rule.onNodeWithText("Codex · row40").assertIsDisplayed()

        show(Screen.Settings(Screen.Tabs))
        show(Screen.Tabs)
        rule.onNodeWithText("Codex · row40").assertIsDisplayed()
    }

    @Test fun theSamePaneIdOnAnotherServerStartsFreshAndComesBack() {
        val panes = listOf(pane("w1:p1", "claude", Status.WORKING, "one"), pane("w1:p2", "codex", Status.IDLE, "two"))
        on(a, panes)
        rule.setContent {
            CompositionLocalProvider(LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {})) {
                AppScreens(vm)
            }
        }
        show(Screen.Tabs)
        rule.onNodeWithText("Working 1").performClick()
        rule.onNodeWithText("Codex · two").assertDoesNotExist()

        // The same pane ids on Beta: its own tabs start at All, not Alpha's filter.
        on(b, panes)
        rule.onNodeWithText("All 2").assertIsDisplayed()
        rule.onNodeWithText("Codex · two").assertIsDisplayed()

        // And Alpha's filter is still the one that was left there.
        on(a, panes)
        rule.onNodeWithText("Working 1").assertIsDisplayed()
        rule.onNodeWithText("Codex · two").assertDoesNotExist()
    }

    @Test fun aTypedDraftSurvivesSettingsAndBack() {
        on(a, listOf(pane("w1:p1", "claude", Status.IDLE, "one")))
        rule.setContent {
            CompositionLocalProvider(LocalVoiceUi provides VoiceUi(false, {}, {}, {}, {}, VoiceRoute.PHONE, {})) {
                AppScreens(vm)
            }
        }
        show(Screen.Agent("w1:p1"))
        rule.onNode(hasSetTextAction() and hasText("Send when Claude is ready")).performTextInput("half a thought")
        rule.runOnIdle { assertEquals("half a thought", vm.composerDraft("w1:p1")) }

        show(Screen.Settings(Screen.Agent("w1:p1")))
        show(Screen.Agent("w1:p1"))
        rule.onNodeWithText("half a thought").assertExists()
        rule.runOnIdle { assertEquals("half a thought", vm.composerDraft("w1:p1")) }
    }

    @Test fun saveableStateHolderRestoresAValueAcrossKeys() {
        var key by mutableStateOf("one")
        rule.setContent {
            val places = rememberSaveableStateHolder()
            places.SaveableStateProvider(key) {
                var n by rememberSaveable { mutableStateOf(0) }
                Text("value=$n")
                Button(onClick = { n++ }) { Text("inc") }
            }
        }
        rule.onNodeWithText("inc").performClick()
        rule.onNodeWithText("value=1").assertExists()
        rule.runOnUiThread { key = "two" }
        rule.waitForIdle()
        rule.onNodeWithText("value=0").assertExists()
        rule.runOnUiThread { key = "one" }
        rule.waitForIdle()
        rule.onNodeWithText("value=1").assertExists()
    }

    @Test fun aHostLikeAppScreensRestoresAcrossDetail() {
        var screen by mutableStateOf<Screen>(Screen.Tabs)
        rule.setContent {
            val places = rememberSaveableStateHolder()
            places.SaveableStateProvider(screen.navigationKey("srv")) { HostBody(screen) }
        }
        rule.onNodeWithText("go working").performClick()
        rule.onNodeWithText("filter=working").assertExists()
        rule.runOnUiThread { screen = Screen.Settings(Screen.Tabs) }
        rule.waitForIdle()
        rule.runOnUiThread { screen = Screen.Tabs }
        rule.waitForIdle()
        rule.onNodeWithText("filter=working").assertExists()
    }

    @Test fun navigationKeysNameTheScreenServerAndPane() {
        val agent = Screen.Agent("w1:p1")
        assertEquals(agent.navigationKey("srv-a"), Screen.Agent("w1:p1").navigationKey("srv-a"))
        assertNotEquals(agent.navigationKey("srv-a"), agent.navigationKey("srv-b"))
        assertNotEquals(agent.navigationKey("srv-a"), Screen.Agent("w1:p2").navigationKey("srv-a"))

        val settings = Screen.Settings(agent)
        assertEquals(settings.navigationKey("srv-a"), Screen.Settings(Screen.Agent("w1:p1")).navigationKey("srv-a"))
        assertNotEquals(settings.navigationKey("srv-a"), settings.navigationKey("srv-b"))
        assertNotEquals(settings.navigationKey("srv-a"), Screen.Part(SettingsPart.UPDATES, agent).navigationKey("srv-a"))
        assertNotEquals(settings.navigationKey("srv-a"), Screen.ParserSelfCheck(settings).navigationKey("srv-a"))

        // The same server and pane are two screens apart, so their saved places never mix.
        assertNotEquals(Screen.Work("w1:p1").navigationKey("srv-a"), Screen.History("w1:p1").navigationKey("srv-a"))
        assertNotEquals(
            Screen.Files("/work/a", agent).navigationKey("srv-a"),
            Screen.Files("/work/b", agent).navigationKey("srv-a"),
        )
    }
}

@androidx.compose.runtime.Composable
private fun HostBody(screen: Screen) {
    when (screen) {
        Screen.Tabs -> HostTabs()
        else -> Text("settings")
    }
}

@androidx.compose.runtime.Composable
private fun HostTabs() {
    var filter by rememberSaveable { mutableStateOf("all") }
    Text("filter=$filter")
    Button(onClick = { filter = "working" }) { Text("go working") }
}
