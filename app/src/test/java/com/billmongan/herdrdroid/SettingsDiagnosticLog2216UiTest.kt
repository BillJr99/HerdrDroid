package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.ui.SettingsPart
import com.billmongan.herdrdroid.ui.SettingsPartScreen
import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.diag.DiagLog
import java.io.ByteArrayOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class SettingsDiagnosticLog2216UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var vm: AppViewModel? = null

    @After fun close() {
        vm?.let { v -> rule.runOnUiThread { v.clearForTest() } }
        DiagLog.clear()
    }

    private fun settings(registryOwner: ActivityResultRegistryOwner) {
        val v = rule.runOnUiThread {
            AppViewModel(app).also { it.holdReconnectForTest() }
        }.also { vm = it }
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                SettingsPartScreen(v, Screen.Part(SettingsPart.DIAGNOSTICS, Screen.Home))
            }
        }
    }

    @Test fun settingsDoesNotRenderTheLog() {
        DiagLog.clear()
        DiagLog.log("fixture", "diagnostic entry visible in the old preview")
        settings(DocumentPicker())
        rule.onNodeWithText("Copy").performScrollTo().assertExists()
        rule.onNodeWithText("diagnostic entry visible in the old preview", substring = true).assertDoesNotExist()
    }

    @Test fun copyAndSaveReadTheFullLogAndClearStillWorks() {
        DiagLog.clear()
        repeat(220) { DiagLog.log("fixture", "entry $it") }
        val destination = Uri.parse("content://diagnostics-test/connection-log.txt")
        val output = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(destination, output)
        val picker = DocumentPicker()
        settings(picker)

        rule.runOnIdle { DiagLog.log("fixture", "entry added after Settings opened") }
        val expected = DiagLog.text()
        rule.onNodeWithText("Copy").performScrollTo().performClick()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(expected, rule.runOnIdle { clipboard.primaryClip?.getItemAt(0)?.text.toString() })

        rule.onNodeWithText("Save to phone").performScrollTo().performClick()
        rule.runOnIdle { picker.complete(destination) }
        assertEquals(expected, output.toString(Charsets.UTF_8.name()))
        rule.onNodeWithText("Saved.").assertExists()

        rule.onNodeWithText("Clear").performScrollTo().performClick()
        assertEquals("", DiagLog.text())
        rule.onNodeWithText("Copy").assertIsNotEnabled()
        rule.onNodeWithText("Save to phone").assertIsNotEnabled()
        rule.onNodeWithText("Clear").assertIsNotEnabled()
    }

    internal class DocumentPicker(var prefix: String = "herdrdroid-diagnostics-") : ActivityResultRegistryOwner {
        private var pendingRequest: Int? = null

        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                assertTrue(input.toString().startsWith(prefix))
                pendingRequest = requestCode
            }
        }

        fun complete(destination: Uri) {
            val request = checkNotNull(pendingRequest) { "Save did not launch the document picker" }
            assertTrue(activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(destination)))
        }
    }
}
