package com.billmongan.herdrdroid.ui

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.diag.CrashReport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The next start after a crash or freeze: the offer is shown once and cleared after send or dismiss. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class CrashReportOfferUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @After fun clean() {
        CrashReport.dir(app).deleteRecursively()
        File(app.cacheDir, "shared").deleteRecursively()
    }

    @Test fun dismissClearsTheOffer() {
        CrashReport.write(app, "crash", "stack", "agents")
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Report a problem").assertExists()
        rule.onNodeWithText("Dismiss").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertTrue(CrashReport.pending(app).isEmpty())
    }

    /** 2.3.2: Back, or a tap beside it, only puts it away: the report stays in Settings, Report a problem. */
    @Test fun backKeepsTheReport() {
        CrashReport.write(app, "crash", "stack", "agents")
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Dismiss").assertExists()
        rule.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, CrashReport.pending(app).size)
    }

    @Test fun sendDeletesTheReportAndStartsTheChooser() {
        CrashReport.write(app, "crash", "stack", "agents")
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Send crash report").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertTrue(CrashReport.pending(app).isEmpty())
        val started = rule.runOnIdle { shadowOf(rule.activity).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        assertTrue(File(app.cacheDir, "shared").listFiles().orEmpty().isNotEmpty())
    }
}
