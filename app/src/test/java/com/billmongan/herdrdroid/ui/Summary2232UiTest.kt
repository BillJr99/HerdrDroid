package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.away.Summary
import com.billmongan.herdrdroid.away.SummaryLine
import com.billmongan.herdrdroid.store.AppPrefs
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.2: the Summary page and its setting. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class Summary2232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun show(s: Summary, scale: Float = 1f, read: () -> Unit = {}, back: () -> Unit = {}) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { SummaryPage(s, read, back) }
    }

    @Test fun anEmptyPageSaysNothingInEachGroup() {
        show(Summary(emptyList(), emptyList(), emptyList(), emptyList(), 0))
        for (title in listOf("Waiting on you", "Stuck", "Finished", "Handoff")) rule.onNodeWithText(title).assertIsDisplayed()
        assertEquals(4, rule.onAllNodesWithText("Nothing").fetchSemanticsNodes().size)
        rule.onNodeWithText("Mark as read").assertDoesNotExist()
    }

    @Test fun rowsOpenAndEverythingIsReachableAtTheLargestFont() {
        var opened = 0
        var read = 0
        var back = 0
        val rows = (1..6).map { SummaryLine("agent $it finished", opens = "Open agent $it") { opened = it } }
        show(Summary(listOf("No news from Beta since 23:10"), emptyList(), emptyList(), rows, 0), scale = 2f, read = { read++ }, back = { back++ })
        assertEquals(6, rule.onAllNodesWithTag("summary-row").fetchSemanticsNodes().size)
        rule.onNodeWithText("No news from Beta since 23:10").assertIsDisplayed()
        val row = rule.onNodeWithText("agent 6 finished")
        assertEquals("Open agent 6", row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        row.performScrollTo().performClick()
        rule.onNodeWithText("Mark as read").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        assertEquals(Triple(6, 1, 1), Triple(opened, read, back))
    }

    @Test fun theSettingIsOffAtFirstAndStaysAfterThePhoneIsTurned() {
        val prefs = AppPrefs(ApplicationProvider.getApplicationContext())
        prefs.morningOn = false
        var changed = 0
        val turned = StateRestorationTester(rule)
        turned.setContent { androidx.compose.foundation.layout.Column { MorningSetting { changed++ } } }
        rule.onNodeWithTag("morning-at").assertDoesNotExist()
        prefs.morningOn = true
        turned.emulateSavedInstanceStateRestore()
        rule.onNodeWithTag("morning-at").assertIsDisplayed()
        rule.onNodeWithTag("morning-on").performClick()
        assertEquals(false, prefs.morningOn)
        assertEquals(1, changed)
    }
}
