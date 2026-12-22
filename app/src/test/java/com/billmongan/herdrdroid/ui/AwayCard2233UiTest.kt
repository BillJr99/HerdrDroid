package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.away.AwayEvent
import com.billmongan.herdrdroid.away.AwayGap
import com.billmongan.herdrdroid.away.AwayKind
import com.billmongan.herdrdroid.away.AwaySummary
import com.billmongan.herdrdroid.away.AwayWhen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.33: the "While you were away" card. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w320dp-h640dp")
class AwayCard2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val at = System.currentTimeMillis()

    private fun event(i: Int, kind: AwayKind = AwayKind.FINISHED, closed: Boolean = false) =
        AwayEvent(kind, "s", "Fixture", "p$i", "agent $i", at, AwayWhen.EXACT, closed = closed)

    private fun show(s: AwaySummary, scale: Float = 1f, needs: Boolean = true, open: (AwayEvent) -> Unit = {}, dismiss: () -> Unit = {}) = rule.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
            Column(Modifier.verticalScroll(rememberScrollState())) { AwayCard(s, { needs }, open, dismiss) }
        }
    }

    @Test fun eightLinesThenAllAndEachOpensItsPane() {
        var opened = ""
        var dismissed = 0
        show(AwaySummary(at, at, (1..12).map { event(it) }, emptyList()), open = { opened = it.paneId }, dismiss = { dismissed++ })
        rule.onAllNodesWithTag("away-row").fetchSemanticsNodes().also { assertEquals(8, it.size) }
        rule.onNodeWithText("Show all 12").performScrollTo().performClick()
        assertEquals(12, rule.onAllNodesWithTag("away-row").fetchSemanticsNodes().size)
        rule.onNodeWithText("agent 12 finished", substring = true).performScrollTo().performClick()
        assertEquals("p12", opened)
        rule.onNodeWithText("Dismiss").performScrollTo().performClick()
        assertEquals(1, dismissed)
    }

    @Test fun aScreenReaderHearsWhatALineOpens() {
        show(AwaySummary(at, at, listOf(event(1)), emptyList()))
        val node = rule.onNodeWithTag("away-row").fetchSemanticsNode()
        assertEquals("Open agent 1", node.config.getOrNull(SemanticsActions.OnClick)?.label)
    }

    @Test fun aQuestionAnsweredSinceIsNotShownAsOpen() {
        show(AwaySummary(at, at, listOf(event(1, AwayKind.NEEDS_YOU)), emptyList()), needs = false)
        rule.onNodeWithTag("away-card").assertDoesNotExist()
    }

    @Test fun aFailedMessageAndAFinishInOnePaneAreTwoRows() {
        show(AwaySummary(at, at, listOf(event(1, AwayKind.SEND_FAILED), event(1)), emptyList()))
        assertEquals(2, rule.onAllNodesWithTag("away-row").fetchSemanticsNodes().size)
    }

    @Test fun aClosedPaneCanNotBeOpened() {
        show(AwaySummary(at, at, listOf(event(1, closed = true)), emptyList()))
        rule.onNodeWithText("tab closed since", substring = true).assertIsNotEnabled()
    }

    @Test fun everythingIsReachableAtTheLargestFont() {
        show(AwaySummary(at, at, (1..9).map { event(it) }, listOf(AwayGap("t", "Other", at))), scale = 2f)
        assertEquals(7, rule.onAllNodesWithTag("away-row").fetchSemanticsNodes().size)
        rule.onNodeWithText("one server could not be read", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Dismiss").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Show all 9").performScrollTo().assertIsDisplayed()
    }
}
