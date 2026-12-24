package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.Screen
import com.billmongan.herdrdroid.away.AwayEvent
import com.billmongan.herdrdroid.away.AwayKind
import com.billmongan.herdrdroid.away.AwaySummary
import com.billmongan.herdrdroid.away.AwayWhen
import com.billmongan.herdrdroid.away.save
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.store.AppPrefs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.3.0: "Summary" is a drawer entry. 2.3.1: it opens a page. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp")
class AwayEntry230UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun drawer(summary: AwaySummary?, test: () -> Unit) {
        AppPrefs(app).awayCard = summary?.save().orEmpty()
        AppPrefs(app).awaySeen = 0
        AppPrefs(app).summaryDone = ""
        AppPrefs(app).summaryRead = 0
        val vm = AppViewModel(app)
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("servers\$delegate").apply { isAccessible = true }.get(vm) as androidx.compose.runtime.MutableState<Any?>).value =
            listOf(com.billmongan.herdrdroid.store.Server(id = "s", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixa", herdrPath = "herdr"))
        try {
            rule.setContent { (vm.screen as? Screen.Away)?.let { SummaryScreen(vm, it.back) } ?: SessionDrawer(vm) }
            test()
        } finally { vm.clearForTest() }
    }

    private fun mark() = rule.onNodeWithTag("away-new", useUnmergedTree = true)

    @Test fun anUnopenedSummaryIsMarkedUntilItIsOpenedAndStaysReadable() {
        val at = System.currentTimeMillis()
        val event = AwayEvent(AwayKind.FINISHED, "s", "Fixture", "p1", "agent 1", at, AwayWhen.EXACT)
        drawer(AwaySummary(at, at, listOf(event), emptyList())) {
            rule.onNodeWithText("agent 1 finished", substring = true).assertDoesNotExist()
            // The drawer is a lazy list, so it is scrolled until Settings, the last entry, is there.
            rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Settings"))
            val entry = rule.onNodeWithText("Summary").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(entry.top < rule.onNodeWithText("Settings").getUnclippedBoundsInRoot().top)
            mark().assertIsDisplayed()
            repeat(2) {
                rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Summary"))
                rule.onNodeWithText("Summary").performClick()
                rule.onNodeWithText("agent 1 finished", substring = true).assertIsDisplayed()
                rule.onNodeWithContentDescription("Back").performClick()
                mark().assertDoesNotExist()
            }
        }
    }

    @Test fun withNoneItSaysSoAndHasNoMark() = drawer(null) {
        mark().assertDoesNotExist()
        rule.onNodeWithText("Summary").performClick()
        rule.onNodeWithText("Mark as read").assertDoesNotExist()
    }
}
