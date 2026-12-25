package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppScreens
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 2.2.22: the Coordinator screen names the server it acts on, keeps data and actions on that server,
 * shows fallback names on a narrow screen, and leaves the unrelated Status and Needs you sections to
 * the screens that own them.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1100dp")
class CogloadScreen2222UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val one = Server(id = "s1", name = "One", host = "127.0.0.1", port = 22, user = "u", herdrPath = "herdr")
    private val two = Server(id = "s2", name = "Two", host = "two.example.invalid", port = 22, user = "v", herdrPath = "herdr")

    @Test fun cancelStopsASlowServerChange() {
        var calls = 0
        rule.setContent { ServerConnecting("Waiting for server") { calls++ } }
        rule.onNodeWithText("Waiting for server").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(1, calls) }
    }

    @Test fun anExplicitServerPickerSwitchesTheSelectedServer() {
        var selected by mutableStateOf("s1")
        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                candidates = emptyList(),
                servers = listOf(one, two),
                selectedServerId = selected,
                onServer = { selected = it },
                serverLabel = if (selected == "s1") "One" else "Two",
                section = "To coordinator",
                summary = "",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                onSection = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
            )
        }
        rule.onNodeWithText("One").assertExists()
        rule.onNodeWithTag("cogload-server-picker").performClick()
        rule.onNodeWithTag("cogload-server-option-s2").performClick()
        rule.runOnIdle { assertEquals("s2", selected) }
        rule.onNodeWithText("Coordinator").assertIsDisplayed()
        rule.onNodeWithText("Dictate").assertDoesNotExist()
    }

    // Legacy graphics sends taps on the translated drawer to the scrim. Use Android hit testing.
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun menuOpensTheDrawerAndBackKeepsCoordinator() = checkDrawer()

    @Test
    @Config(qualifiers = "w900dp-h600dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun menuWorksOnATabletWithAChangedServerSelection() = checkDrawer()

    private fun checkDrawer() {
        val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
        try {
            vm.current = one
            vm.screen = Screen.Settings(Screen.Home)
            lateinit var back: androidx.activity.OnBackPressedDispatcher
            rule.setContent {
                back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                AppScreens(vm)
            }
            fun openDrawer() {
                rule.onNodeWithContentDescription("Menu").performClick()
                rule.runOnIdle { assertTrue(vm.drawerOpen) }
                rule.onNodeWithTag("session-drawer-list").performScrollToKey("settings")
                rule.onNodeWithText("Settings").assertIsDisplayed()
            }
            rule.runOnIdle { vm.screen = Screen.Cogload }
            openDrawer()
            rule.runOnIdle { back.onBackPressed() }
            rule.runOnIdle {
                assertEquals(false, vm.drawerOpen)
                assertEquals(Screen.Cogload, vm.screen)
                vm.current = two
            }
            openDrawer()
            rule.onNodeWithText("Settings").performClick()
            rule.runOnIdle {
                assertEquals(Screen.Settings(Screen.Cogload), vm.screen)
                assertEquals(two.id, vm.current?.id)
                assertEquals(false, vm.drawerOpen)
            }
            rule.runOnIdle { back.onBackPressed() }
            rule.onNodeWithContentDescription("Menu").assertIsDisplayed()
            rule.runOnIdle { assertEquals(Screen.Cogload, vm.screen) }
            rule.runOnIdle { back.onBackPressed() }
            rule.runOnIdle { assertEquals(Screen.Tabs, vm.screen) }
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun theCoordinatorToolbarHasNoBackArrow() {
        rule.setContent {
            CogloadBody(
                coordinator = "claude",
                section = "To coordinator",
                summary = "",
                lines = emptyList(),
                actions = emptyList(),
                draft = "",
                notice = null,
                pluginNote = null,
                sendEnabled = false,
                onSection = {},
                onCoordinator = {},
                onDraft = {},
                onSend = {},
                onRefresh = {},
                onMark = {},
                onCancel = {},
                onMerge = {},
                onMenu = {},
            )
        }
        rule.onNodeWithContentDescription("Back").assertDoesNotExist()
    }

    @Test fun statusAndNeedsYouAreNotSectionsOnTheCoordinatorScreen() {
        assertEquals(listOf("Health", "Queue", "Decisions", "To coordinator"), cogloadSections)
    }

    @Test @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun allSectionsFitInTwoRowsOnAPhone() = checkSectionRows(2)

    @Test @Config(qualifiers = "w900dp-h600dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun allSectionsFitInOneRowOnATablet() = checkSectionRows(1)

    @Test @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun allSectionsFitAtDoubleTextSize() {
        checkSectionRows(2, 2f)
    }

    private fun checkSectionRows(rows: Int, scale: Float = 1f) {
        var selected by mutableStateOf("To coordinator")
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
                    CoordinatorSections(selected) { selected = it }
                }
            }
        }
        val area = rule.onNodeWithTag("coordinator-sections").getUnclippedBoundsInRoot()
        val buttons = cogloadSections.map { rule.onNodeWithTag("coordinator-section-$it") }
        val bounds = buttons.map { it.assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertEquals(rows, bounds.map { it.top }.distinct().size)
        buttons.forEachIndexed { i, button ->
            assertTrue(bounds[i].left >= area.left && bounds[i].right <= area.right)
            val layouts = mutableListOf<TextLayoutResult>()
            button.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val label = layouts.single()
            val text = rule.onNodeWithText(cogloadSections[i], useUnmergedTree = true).getUnclippedBoundsInRoot()
            val cell = bounds[i]
            assertTrue("label outside button: $text in $cell", text.left >= cell.left && text.right <= cell.right &&
                text.top >= cell.top && text.bottom <= cell.bottom)
            assertFalse(label.didOverflowHeight)
            for (line in 0 until label.lineCount) {
                assertFalse(label.isLineEllipsized(line))
                assertTrue("${cogloadSections[i]} line $line overflows at $scale",
                    label.getLineLeft(line) >= -1f && label.getLineRight(line) <= label.size.width + 1f)
            }
            button.performClick()
            button.assertIsSelected()
            rule.runOnIdle { assertEquals(cogloadSections[i], selected) }
        }
    }

    @Test fun publicWorkOnlyIsASwitchForEachAgent() {
        val told = mutableListOf<Pair<String, Boolean>>()
        rule.setContent { CoordinatorFallbackChain(listOf("claude", "codex"), { _, _ -> }, {}, listOf("codex")) { name, on -> told += name to on } }
        rule.onNodeWithTag("public-only-claude").assertIsOff().performClick()
        rule.onNodeWithTag("public-only-codex").assertIsOn().performClick()
        assertEquals(listOf("claude" to true, "codex" to false), told)
    }

    @Test fun namesHaveTheirOwnLineOnWideScreensToo() {
        rule.setContent { CoordinatorFallbackChain(listOf("claude", "codex"), { _, _ -> }, {}) }
        listOf("claude", "codex").forEachIndexed { i, name ->
            val label = rule.onNodeWithText(name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val up = rule.onAllNodesWithText("Up")[i].fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertTrue(label.bottom <= up.top)
        }
    }

    @Test @Config(qualifiers = "w320dp-h800dp")
    fun fallbackNamesStayVisibleAboveTheButtonsOnANarrowScreen() {
        rule.setContent {
            CoordinatorFallbackChain(
                order = listOf("claude", "codex"),
                onMove = { _, _ -> },
                onRemove = {},
            )
        }
        rule.onNodeWithText("claude").assertIsDisplayed()
        rule.onNodeWithText("codex").assertIsDisplayed()
        val up = rule.onAllNodesWithText("Up")
        up.assertCountEquals(2)
        up[0].assertIsNotEnabled()
        up[1].assertIsEnabled()
        val down = rule.onAllNodesWithText("Down")
        down.assertCountEquals(2)
        down[0].assertIsEnabled()
        down[1].assertIsNotEnabled()
    }
}
