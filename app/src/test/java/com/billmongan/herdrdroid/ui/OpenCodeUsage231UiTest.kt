package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.DAY_WINDOW
import com.billmongan.herdrdroid.herdr.LimitPeriod
import com.billmongan.herdrdroid.herdr.LimitTarget
import com.billmongan.herdrdroid.herdr.LimitUnit
import com.billmongan.herdrdroid.herdr.ManualLimit
import com.billmongan.herdrdroid.herdr.ModelPrice
import com.billmongan.herdrdroid.herdr.ModelRef
import com.billmongan.herdrdroid.herdr.OpenCodeUse
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Peek
import com.billmongan.herdrdroid.herdr.ProviderSaid
import com.billmongan.herdrdroid.herdr.QuotaItem
import com.billmongan.herdrdroid.herdr.QuotaReading
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.UseRow
import com.billmongan.herdrdroid.herdr.UseSettings
import com.billmongan.herdrdroid.herdr.UseStep
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 2.3.1: OpenCode, limits set by the user, and agents without a figure on the Usage screen. Use and texts are made up. */
@RunWith(AndroidJUnit4::class)
class OpenCodeUsage231UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val vm = AppViewModel(app)
    private val server = Server(id = "hd231-use", name = "Use Box", host = "127.0.0.1", port = 1, user = "fix", herdrPath = "/fixture/herdr")
    private val now = System.currentTimeMillis()
    private val hour = 3_600_000L
    private val row = UseRow("", "acme", "m-1", 0, 3, 2_000_000, 0, 0, 0, 0, 0.0, 3)
    private val pane = pane("opencode", 1)
    private val limit = ManualLimit("l1", LimitTarget("", "acme"), 10.0, LimitUnit.DOLLARS, 24, LimitPeriod.HOURS)
    private val price = ModelPrice("", "acme", "m-1", 4.5, 0.0, 0.0, 0.0)

    private fun pane(agent: String, i: Int) = Pane("p$i", "t$i", "w1", agent, Status.IDLE, "", "/work/$agent", tabLabel = "$agent-$i")

    @After fun tearDown() { AppPrefs(app).saveUseSettings(server.id, null); vm.clearForTest() }

    @Suppress("UNCHECKED_CAST")
    private fun state(name: String, value: Any?) {
        (vm.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(vm) as MutableState<Any?>).value = value
    }

    private fun use(hitAt: Long = 0) = OpenCodeUse(now, mapOf(DAY_WINDOW to listOf(row), "l1" to listOf(row)),
        listOf(UseStep(now - 30 * hour, null, row), UseStep(now - 2 * hour, null, row)), hour, mapOf("p1" to ModelRef("", "acme", "m-1")),
        listOf(ProviderSaid("", "acme", now - 2 * hour, hitAt)))

    private fun show(read: OpenCodeUse?, settings: UseSettings = UseSettings(), panes: List<Pane> = listOf(pane), quotas: Map<String, QuotaReading> = emptyMap()) {
        vm.openCodeUsage.save(server.id, settings)
        if (read != null) vm.openCodeUsage.took(server.id, read)
        state("current", server); state("servers", listOf(server)); state("link", Link.CONNECTED); state("panes", panes); state("quotas", quotas)
        rule.setContent { UsageScreen(vm) }
    }

    private fun gone(text: String) = rule.onAllNodesWithText(text, substring = true).assertCountEquals(0)
    private fun seen(text: String) = rule.onNodeWithText(text, substring = true).assertExists()

    @Test fun useWithoutALimitIsPlottedAndTheLimitIsUnknown() {
        show(use())
        seen("Last 24 hours: 2M tokens, 3 requests")
        seen("Limit unknown")
        gone("%")
        rule.onNodeWithContentDescription("Chart of use over the last week").assertExists()
    }

    @Test fun aLimitSetByYouSaysSoAndItsFigureIsEstimated() {
        show(use(), UseSettings(listOf(limit), listOf(price)))
        seen("$10 per 24 hours for acme")
        seen("Limit set by you")
        seen("90% used: $9 (estimated)")
        gone("Limit unknown")
        rule.onNodeWithContentDescription("Chart of use over the last week, partly estimated").assertExists()
    }

    @Test fun withoutAPriceThereIsNoPercent() {
        show(use(), UseSettings(listOf(limit)))
        seen("Use in dollars unknown")
        seen("No price for m-1")
        gone("% used")
    }

    @Test fun theProvidersLimitTextShows() {
        show(use(hitAt = now - hour), UseSettings(listOf(limit), listOf(price)))
        seen("At limit: the provider said so")
        assertTrue(liveHeld()!!.startsWith("Held until"))
    }

    private fun liveHeld() = com.billmongan.herdrdroid.herdr.quotaHeldLabel(vm.quotaFor(pane), java.time.ZonedDateTime.now())

    @Test fun aRealReadingWinsAndOffersToRemoveYours() {
        show(use(), UseSettings(listOf(limit), listOf(price)), quotas = mapOf("opencode" to QuotaReading(now, listOf(QuotaItem("Weekly", 12.0, null)))))
        assertEquals(12.0, vm.quotaFor(pane)!!.plan!!.usedPercent, 0.0)
        rule.onNodeWithTagScrolled("opencode-usage-${server.id}")
        rule.onNodeWithText("Remove my limit").performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(vm.openCodeUsage.settings(server.id).limits.isEmpty())
        assertTrue(AppPrefs(app).useSettings(server.id).limits.isEmpty())
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithTagScrolled(tag: String) {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasTestTag(tag))
    }

    @Test fun anAgentWithoutAFigureSaysSoAndShowsNoZero() {
        show(null, panes = listOf(pane("pi", 2), pane("claude", 3)))
        rule.onAllNodesWithText("Limit unknown").assertCountEquals(2)
        seen("A free route: no usage limit, and its token totals are not read here.")
        seen("The server has no saved quota report for this agent.")
        gone("%")
        rule.onAllNodesWithContentDescription("Chart", substring = true).assertCountEquals(0)
    }

    @Test fun aLogThatIsNotThereIsSaidPlainly() {
        show(use().copy(stores = 0, windows = emptyMap(), series = emptyList(), providers = emptyList()))
        seen("No use to read: this server has no OpenCode log")
        gone("Set a limit")
    }

    @Test fun aLimitIsSetInTheForm() {
        show(use())
        rule.onNodeWithTagScrolled("opencode-usage-${server.id}")
        rule.onNodeWithTag("add-limit").performScrollTo().performClick()
        rule.onNodeWithTag("limit-save").performClick()
        seen("Choose what the limit is for.")
        rule.onNodeWithTag("limit-target").performScrollTo().performClick()
        rule.onNodeWithText("Account: acme").performClick()
        rule.onNodeWithTag("limit-amount").performScrollTo().performTextReplacement("10")
        rule.onNodeWithTag("limit-hold").performScrollTo().performClick()
        rule.onNodeWithTag("limit-save").performClick()
        rule.waitForIdle()
        val saved = AppPrefs(app).useSettings(server.id).limits.single()
        assertEquals(limit.copy(id = saved.id, hold = true, zone = saved.zone), saved)
    }

    @Test fun aLimitTextOnTheScreenCountsOnceAndGoesWithIt() {
        show(use())
        val shown = mapOf("p1" to Peek("", "reply\nError: spend limit reached\n"))
        assertNull(vm.quotaFor(pane))
        vm.openCodeUsage.screens(server.id, listOf(pane), shown, now - hour)
        assertEquals("Held", liveHeld())
        vm.openCodeUsage.took(server.id, use().copy(providers = listOf(ProviderSaid("", "acme", now, 0))))
        vm.openCodeUsage.screens(server.id, listOf(pane), shown, now + 1)
        assertNull("the same text after a later reply", liveHeld())
        vm.openCodeUsage.screens(server.id, listOf(pane), mapOf("p1" to Peek("", "all fine")), now + 2)
        assertTrue(vm.openCodeUsage.of(server.id)!!.screenHits.isEmpty())
    }
}
