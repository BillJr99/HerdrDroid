package com.billmongan.herdrdroid

import android.app.Application
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.store.AppPrefs
import com.billmongan.herdrdroid.ui.SettingsScreen
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 2.2.32: the switch in Settings, its one sentence on battery and its state line. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class KeepConnected2232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() { vm?.let { v -> rule.runOnUiThread { v.clearForTest() } } }

    @Test fun theSwitchTurnsOnAndSaysWhatIsTrue() {
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        rule.onNodeWithText("this uses some battery", substring = true).performScrollTo().assertExists()
        rule.onNodeWithTag("keep-connected").performScrollTo().assertIsOff().performClick()
        rule.onNodeWithTag("keep-connected").assertIsOn()
        rule.onNodeWithTag("keep-connected-state").assertTextContains("On. No server is open.")
        assertTrue(AppPrefs(app).keepConnected)
    }

    @Test fun theCacheShowsItsSizeAndCanBeCleared() { // 2.2.33
        val dir = java.io.File(app.cacheDir, "chats-ui-2233").apply { deleteRecursively() }
        val store = com.billmongan.herdrdroid.transcript.ChatStore(dir, { b: ByteArray -> b }, { b: ByteArray -> b })
        store.saveScreens("s", "x".repeat(3_000))
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest(); it.chatStoreForTest = store } }.also { vm = it }
        rule.setContent { SettingsScreen(v, Screen.Home) }
        // keptBytes() reads on Dispatchers.IO and resumes on Robolectric's paused main looper, so each
        // pass drains the looper; without that the resume can sit queued while the clock runs (the same
        // race DrawerTmpClose2217UiTest fixed).
        fun size(wait: String, text: String) = try {
            rule.waitUntil(10_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                rule.onAllNodes(androidx.compose.ui.test.hasText("Cached chats and screens: $text")).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            val shown = runCatching {
                rule.onAllNodes(androidx.compose.ui.test.hasTestTag("cache-size")).fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }
            }.getOrDefault(listOf("<unreadable>"))
            val workers = Thread.getAllStackTraces().entries
                .filter { (t, _) -> t.name.contains("DefaultDispatcher") || t.name.contains("AndroidUiDispatcher") || t.name == "main" }
                .joinToString("\n") { (t, st) -> "$t ${st.firstOrNull()}" }
            throw AssertionError(
                "cache size wait '$wait' timed out; shown=$shown\nworkers:\n$workers\n" +
                    "diag log:\n" + com.billmongan.herdrdroid.diag.DiagLog.text().lineSequence().takeLast(8).joinToString("\n"),
                e,
            )
        }
        size("first", "2 KB")
        rule.onNodeWithTag("clear-cache").performScrollTo().performClick()
        size("second", "empty")
        assertTrue(store.loadScreens("s") == null)
    }

    @Test fun aGlanceSaysItsAgeAndOffersNothingToAnswer() { // 2.2.33
        val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
        val pane = com.billmongan.herdrdroid.herdr.Pane("p", "t", "w", "claude", com.billmongan.herdrdroid.herdr.Status.UNKNOWN, "", "/x", tabLabel = "Build")
        val asked = com.billmongan.herdrdroid.herdr.Prompt("Delete the old folders?", listOf(com.billmongan.herdrdroid.herdr.Choice("Yes", "1", false)))
        rule.setContent {
            com.billmongan.herdrdroid.ui.GlanceScreen(v, Glance("s", "Fixture", pane, "Row one\nRow two", null, asked, System.currentTimeMillis() - 300_000)) {}
        }
        rule.onNodeWithTag("glance-note").assertTextContains("Seen 5m ago. Connecting to Fixture…")
        rule.onNodeWithText("Row two", substring = true).assertExists()
        rule.onNodeWithText("It asked, when last seen").assertExists()
        rule.onNodeWithText("Yes").assertExists()
        rule.onAllNodes(androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasText("Yes")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun backOrServersOnAGlanceGivesUpTheConnectionItWaitsFor() { // 2.2.33. SIMULATION: a server that never answers.
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { silent ->
            val server = com.billmongan.herdrdroid.store.Server(id = "s", name = "Fixture", host = "127.0.0.1", port = silent.localPort, user = "u", herdrPath = "herdr", fingerprint = "x")
            val v = rule.runOnUiThread { AppViewModel(app).also { it.holdReconnectForTest() } }.also { vm = it }
            val pane = com.billmongan.herdrdroid.herdr.Pane("p", "t", "w", "claude", com.billmongan.herdrdroid.herdr.Status.UNKNOWN, "", "/x", tabLabel = "Build")
            fun begin() = rule.runOnUiThread {
                v.screen = Screen.Servers
                v.connect(server, "x", remember = false, openAgent = true)
                v.paneReader.kept.glance = Glance("s", "Fixture", pane, "Row one", null, null, 0)
            }
            begin()
            lateinit var back: androidx.activity.OnBackPressedDispatcher
            rule.setContent {
                back = checkNotNull(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                AppScreens(v)
            }
            for (leave in listOf({ rule.runOnUiThread { back.onBackPressed() } }, { rule.onNodeWithText("Servers").performClick(); Unit })) {
                begin()
                rule.onNodeWithTag("glance").assertExists()
                leave()
                rule.onNodeWithTag("glance").assertDoesNotExist()
                rule.runOnIdle { assertTrue(!v.connecting && v.screen == Screen.Servers) }
            }
        }
    }
}
