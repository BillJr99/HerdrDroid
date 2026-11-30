package com.billmongan.herdrdroid.ui

import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(AndroidJUnit4::class)
class ContextPieTooltip2213UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun tapPieShowsTooltipWithRealPercentAndKeepsAccessibilityLabel() {
        rule.setContent { ContextPie(74.6, window = 475_000L) }
        rule.onNodeWithTag("context-pie")
            .assertIsDisplayed()
            .assertContentDescriptionContains("75 percent", substring = true)
            .assertContentDescriptionContains("of 475K", substring = true)
        rule.onNodeWithText("context 75%").assertDoesNotExist()
        rule.onNodeWithTag("context-pie").performClick()
        rule.onNodeWithTag("context-pie-tooltip").assertIsDisplayed()
        rule.onNodeWithText("context 75%").assertIsDisplayed()
    }

    @Test fun tappingElsewhereDismissesTooltip() {
        rule.setContent {
            Column(Modifier.fillMaxSize()) {
                ContextPie(31.3)
                Box(Modifier.size(120.dp).testTag("outside-area"))
            }
        }
        rule.onNodeWithTag("context-pie").performClick()
        rule.onNodeWithText("context 31%").assertIsDisplayed()
        rule.runOnUiThread {
            val popupView = Shadow.extract<ShadowWindowManagerImpl>(rule.activity.windowManager)
                .views
                .lastOrNull { it !== rule.activity.window.decorView }
            assertTrue("Expected a popup window view", popupView != null)
            val outside = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0)
            try {
                popupView!!.dispatchTouchEvent(outside)
            } finally {
                outside.recycle()
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText("context 31%").assertDoesNotExist()
    }

    @Test fun tooltipAutoHidesAfterTenSecondsUsingVirtualClock() {
        rule.mainClock.autoAdvance = false
        rule.setContent { ContextPie(56.8, window = 128_000L) }
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithTag("context-pie").performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("context 57%").assertIsDisplayed()

        rule.mainClock.advanceTimeBy(9_500)
        rule.onNodeWithText("context 57%").assertIsDisplayed()

        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("context 57%").assertDoesNotExist()
    }
}
