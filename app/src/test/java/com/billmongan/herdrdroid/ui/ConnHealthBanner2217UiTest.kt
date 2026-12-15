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
import com.billmongan.herdrdroid.holdReconnectForTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 2.2.18: the connection health banner itself, rendered. Ordinary reconnect attempts have no
 * banner; a failed try shows its error, queued count and Retry now action. The view model is the
 * real one with only its link, error and queued-count state set; no send logic runs here.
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

    private fun banner(link: Link, queued: Int, reconnectError: String? = null) {
        val v = rule.runOnUiThread {
            AppViewModel(app).also {
                it.holdReconnectForTest()
                state(it, "link", link)
                state(it, "queuedCount", queued)
                state(it, "linkProblem", reconnectError)
            }
        }.also { vm = it }
        rule.setContent { ConnHealthBanner(v) }
    }

    @Test fun reconnectingWithoutAFailedTryShowsNoBanner() {
        banner(Link.RECONNECTING, queued = 2)
        rule.onNodeWithText("Reconnecting", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertDoesNotExist()
    }

    @Test fun failedReconnectShowsErrorWithoutQueuedCountAndRetryNow() {
        banner(Link.RECONNECTING, queued = 2, reconnectError = "Connection refused")
        rule.onNodeWithText("Reconnect failed: Connection refused").assertIsDisplayed()
        rule.onNodeWithText("sends queued", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertIsDisplayed()
    }

    @Test fun connectedShowsNoReconnectingBanner() {
        banner(Link.CONNECTED, queued = 2)
        rule.onNodeWithText("Reconnecting", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Retry now").assertDoesNotExist()
    }
}
