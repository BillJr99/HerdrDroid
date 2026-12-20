package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.PaneQuotaReading
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import java.time.Instant
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.2.17 (Bill, 2026-12-10): a pane at or over its quota hold shows a "Held until <reset>" badge in
 * the session drawer and beside its agent in the server list. Both read the same usage reading the
 * app already parses, so a pane below the hold shows no badge. The exact text is pinned in
 * QuotaHeld2217Test with an injected clock. Verified 2/7 failing on pre-fix commit 64394fc47 before ab24bd48a.
 */
@RunWith(AndroidJUnit4::class)
class QuotaHeldBadge2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @After fun tearDown() {
        vm.clearForTest()
    }

    private val vm = AppViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val server = Server(id = "hd2217-held", name = "Usage", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val claude = Pane("w1:p1", "w1:t1", "w1", "claude", Status.IDLE, "Claude", "/fixture", scrollOffset = 0, terminalId = "t1")

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        val f = vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (f.get(vm) as MutableState<Any?>).value = value
    }

    private val nextReset = Instant.now().plusSeconds(3 * 86_400).toString()

    private fun quotas(percent: Double, reset: String?) =
        mapOf("claude" to QuotaReading(at = System.currentTimeMillis(), items = listOf(QuotaItem("Current week", percent, reset))))

    @Test fun drawerShowsTheHeldBadgeWithItsReset() {
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun drawerShowsNoBadgeBelowTheHold() {
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(42.0, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun serverListShowsTheHeldBadgeBesideTheAgent() {
        state("servers", listOf(server))
        state("serverPanes", mapOf(server.id to listOf(claude)))
        state("serverQuotas", mapOf(server.id to quotas(97.3, nextReset)))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun serverListShowsNoBadgeBelowTheHold() {
        state("servers", listOf(server))
        state("serverPanes", mapOf(server.id to listOf(claude)))
        state("serverQuotas", mapOf(server.id to quotas(42.0, null)))
        rule.setContent { ServersScreen(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun usageScreenShowsTheHeldBadgeForAHeldAgent() {
        state("current", server)
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun usageScreenShowsNoBadgeBelowTheHold() {
        state("current", server)
        state("quotas", quotas(42.0, null))
        rule.setContent { UsageScreen(vm) }
        rule.onNodeWithText("Held", substring = true).assertDoesNotExist()
    }

    @Test fun drawerBadgeAndQuotaTextReadTheSameReading() {
        state("current", server)
        state("panes", listOf(claude.copy(quotaReading = PaneQuotaReading(12.0, Instant.now()))))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Quota week 97", substring = true).assertIsDisplayed()
        rule.onNodeWithText("12%", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Held until", substring = true).assertIsDisplayed()
    }

    @Test fun theDrawerKeepsTheReadingsOwnDecimal() {
        // The drawer reads the same reading as the server list, so it must not round a 97.3 window
        // down to 97: the pane's own reading is shown to one decimal and the two surfaces must agree.
        state("current", server)
        state("panes", listOf(claude))
        state("quotas", quotas(97.3, nextReset))
        rule.setContent { SessionDrawer(vm) }
        rule.onNodeWithText("Quota week 97.3", substring = true).assertIsDisplayed()
    }
}
