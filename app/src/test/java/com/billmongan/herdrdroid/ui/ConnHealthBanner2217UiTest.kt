package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.Link
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.holdReconnectForTest
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import com.billmongan.herdrdroid.store.Server
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18: the connection health banner itself, rendered. Ordinary reconnect attempts have no
 * banner; a failed try shows its error and Retry now action, with no queued count. The view model is the
 * real one with only its link and error state set; no send logic runs here.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class ConnHealthBanner2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() {
        vm?.let { v -> rule.runOnUiThread { v.clearForTest() } }
    }

    @Suppress("UNCHECKED_CAST")
    private fun state(v: AppViewModel, name: String, value: Any?) {
        val field = AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        (field.get(v) as MutableState<Any?>).value = value
    }

    private fun banner(link: Link, reconnectError: String? = null) {
        val v = rule.runOnUiThread {
            AppViewModel(app).also {
                it.holdReconnectForTest()
                state(it, "link", link)
                state(it, "linkProblem", reconnectError)
            }
        }.also { vm = it }
        rule.setContent { ConnHealthBanner(v) }
    }

    @Test fun reconnectingWithoutAFailedTryShowsNoBanner() {
        banner(Link.RECONNECTING)
        rule.onNodeWithText("Reconnecting", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertDoesNotExist()
    }

    @Test fun failedReconnectShowsErrorWithoutQueuedCountAndRetryNow() {
        banner(Link.RECONNECTING, reconnectError = "Connection refused")
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("Reconnect failed: Connection refused").assertDoesNotExist()
        rule.mainClock.advanceTimeBy(2_100)
        rule.onNodeWithText("Reconnect failed: Connection refused").assertIsDisplayed()
        rule.onNodeWithText("sends queued", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertIsDisplayed()
    }

    @Test fun connectedShowsNoReconnectingBanner() {
        banner(Link.CONNECTED)
        rule.onNodeWithText("Reconnecting", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertDoesNotExist()
    }

    // Quiet reconnect keeps healthFor's line blank (pinned by SmallPacketSession227Test; ServersScreen omits empty Text).
    @Test fun serverHealthStaysBlankDuringQuietReconnectUntilFailure() {
        val server = Server(id = "fixture", name = "Fixture", host = "127.0.0.1", port = 1, user = "fixture", herdrPath = "/fixture/herdr")
        val ssh = HerdrSsh(server.host, server.port, server.user, Credentials(null, null), null, { null })
        val v = rule.runOnUiThread {
            AppViewModel(app).also {
                it.holdReconnectForTest()
                AppViewModel::class.java.getDeclaredField("herdr").apply { isAccessible = true }
                    .set(it, Herdr(ssh, server.herdrPath, Backend.TUI, null))
                state(it, "current", server)
                state(it, "link", Link.RECONNECTING)
                state(it, "linkProblem", null)
            }
        }.also { vm = it }
        val quiet = rule.runOnUiThread { checkNotNull(v.healthFor(server.id)) }
        assertEquals(AppViewModel.Health.CHECKING, quiet.health)
        assertEquals("", quiet.line)
        rule.runOnUiThread { state(v, "linkProblem", "Connection refused") }
        val failed = rule.runOnUiThread { checkNotNull(v.healthFor(server.id)) }
        assertEquals(AppViewModel.Health.CHECKING, failed.health)
        assertEquals("Connection refused", failed.line)
    }
}
