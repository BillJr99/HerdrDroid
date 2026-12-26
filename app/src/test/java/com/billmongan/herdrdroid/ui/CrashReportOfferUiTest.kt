package com.billmongan.herdrdroid.ui

import android.app.Application

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.ReportEntry
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.reportEntries
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.diag.CrashReport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** The next start after a crash or freeze: the offer is shown once, and the report stays until it is deleted. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1400dp")
class CrashReportOfferUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** What the list's last Copy put down, and what the list said about it. */
    private var copied = ""
    private var copiedNote: String? = null

    @After fun clean() {
        CrashReport.dir(app).deleteRecursively()
        File(app.cacheDir, "shared").deleteRecursively()
    }

    private fun one() = CrashReport.write(app, "crash", "thread main: java.lang.IllegalStateException: boom\n\tat a.B.c(B.kt:1)", "claude")

    @Test fun notNowKeepsTheReport() {
        one()
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("It is kept in Diagnostics.", substring = true).assertExists()
        rule.onNodeWithText("Not now").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, CrashReport.pending(app).size)
        assertTrue(CrashReport.unoffered(app).isEmpty())
    }

    /** 2.3.2: Back, or a tap beside it, only puts it away: the report stays in Settings, Crash reports. */
    @Test fun backKeepsTheReport() {
        CrashReport.write(app, "crash", "stack", "agents")
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Not now").assertExists()
        rule.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, CrashReport.pending(app).size)
    }

    @Test fun theBoxShowsOncePerReport() {
        one()
        CrashReport.markOffered(CrashReport.pending(app).single())
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
    }

    @Test fun aRotationKeepsTheBoxThatIsUp() {
        one()
        val restore = StateRestorationTester(rule)
        restore.setContent { CrashReportOffer() }
        rule.onNodeWithText("Report a problem").assertExists()
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Report a problem").assertExists()
    }

    @Test fun sendStartsTheChooserAndKeepsTheReport() {
        one()
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithText("Send crash report").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, CrashReport.pending(app).size)
        val started = rule.runOnIdle { shadowOf(rule.activity).nextStartedActivity }
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        assertTrue(File(app.cacheDir, "shared").listFiles().orEmpty().isNotEmpty())
    }

    @Test fun postToGitHubAsksForThePageAndKeepsTheReport() {
        one()
        var asked = 0
        rule.setContent { CrashReportOffer(onPost = { asked++ }) }
        rule.onNodeWithText("Post to GitHub").performClick()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, asked)
        assertEquals(1, CrashReport.pending(app).size)
    }

    @Test fun aTapBesideOrBackKeepsTheReport() {
        one()
        rule.setContent { CrashReportOffer() }
        rule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Report a problem").assertDoesNotExist()
        assertEquals(1, CrashReport.pending(app).size)
    }

    @Test fun savingOnTheServerSaysWhatHappenedAndKeepsTheReport() {
        one()
        rule.setContent { CrashReportOffer(onSave = { _, done -> done("Saved on box: /inbox/crash.txt", true) }) }
        rule.onNodeWithText("Save on server").performClick()
        rule.onNodeWithText("Saved on box: /inbox/crash.txt").assertExists()
        assertEquals(1, CrashReport.pending(app).size)
    }

    /** 2.3.6 slice 5: the one Diagnostics list holds a crash file too, and deletes it on your word. */
    @Test fun oneListHoldsACrashFileAndDeletesIt() {
        copied = ""; copiedNote = null
        one()
        CrashReport.markOffered(CrashReport.pending(app).single())
        val text = CrashReport.pending(app).single().text
        val vm = AppViewModel(app)
        try {
            // The row's count is what the list reads now, so it does not depend on the store having loaded.
            rule.setContent {
                Column { ReportsList(vm, reportEntries(app, vm), note = null, onNote = { copiedNote = it }, onCopy = { _, text -> copied = text }, onClose = {}) }
            }
            rule.onNodeWithContentDescription("Copy report: thread main: IllegalStateException").performClick()
            rule.runOnIdle { assertEquals(text, copied) }
            rule.runOnIdle { assertEquals("Copied.", copiedNote) }
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performClick()
            rule.onNodeWithTag("report-text").assertExists()
            // F1: a crash row's review carries every action a problem report's does.
            for (label in listOf("Send to coordinator", "Share", "Save…", "Delete")) {
                rule.onNodeWithText(label).assertExists()
            }
            rule.onNodeWithText("Done").performClick()
            assertEquals(1, CrashReport.pending(app).size)
            rule.onNodeWithContentDescription("Delete report: thread main: IllegalStateException").performClick()
            rule.onNodeWithText("Cancel").performClick()
            assertEquals(1, CrashReport.pending(app).size)
            rule.onNodeWithContentDescription("Delete report: thread main: IllegalStateException").performClick()
            rule.onNodeWithText("Delete report").performClick()
            assertTrue(CrashReport.pending(app).isEmpty())
        } finally {
            vm.clearForTest()
        }
    }

    /** 2.3.6 slice 5: the offer dialog has the same Copy as the list, so a report can be copied before it is kept. */
    @Test fun theOfferDialogCopiesTheReport() {
        val report = one()
        val text = report.text
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithTag("crash-copy").performClick()
        rule.runOnIdle {
            val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip
            assertEquals(text, clip?.getItemAt(0)?.text?.toString())
        }
        assertEquals(1, CrashReport.pending(app).size)
    }

    /** F2: with no coordinator the button is still there, off, and says why. */
    @Test fun withNoCoordinatorTheButtonIsOffAndSaysWhy() {
        val vm = AppViewModel(app)
        try {
            rule.setContent { Column { ReportsList(vm, listOf(entry(onePending())), note = null, onNote = {}, onClose = {}) } }
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performClick()
            rule.onNodeWithText("Send to coordinator").assertExists().assertIsNotEnabled()
            // No coordinator file, so the reason names it in plain words.
            rule.onNodeWithTag("crash-destination").assertTextContains("No coordinator", substring = true)
        } finally {
            vm.clearForTest()
        }
    }

    private fun onePending(): com.billmongan.herdrdroid.diag.PendingCrashReport {
        one(); return CrashReport.pending(app).single()
    }

    /** A list row for one crash file, as [reportEntries] makes it. */
    private fun entry(r: com.billmongan.herdrdroid.diag.PendingCrashReport) =
        ReportEntry(r.name, r.kind, r.file.lastModified(), "2.3.5", r.text, null)

    /** F4: two taps make one ticket; the second finds the button off. */
    @Test fun twoTapsMakeOneTicketAndTheSecondIsOff() {
        val vm = AppViewModel(app)
        try {
            vm.coordinatorSync.files["fixture"] = CoordinatorFile("lead", "p1")
            rule.setContent { Column { ReportsList(vm, listOf(entry(onePending())), note = null, onNote = {}, onClose = {}) } }
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performClick()
            rule.onNodeWithTag("crash-coordinator").performClick()
            assertEquals(1, vm.crashDelivery.ticketsForTest())
            rule.onNodeWithTag("crash-coordinator").assertExists().assertIsNotEnabled()
        } finally {
            vm.clearForTest()
        }
    }

    /** F5: a row of each kind says what it is, when, whose, and where it is now. */
    @Test fun eachRowShowsKindTimeWhoAndState() {
        val vm = AppViewModel(app)
        try {
            vm.noteSendProblem("fixture", "p1", "Not sent: the pane is busy.")
            rule.setContent { Column { ReportsList(vm, reportEntries(app, vm), note = null, onNote = {}, onClose = {}) } }
            rule.onNodeWithText("problem · claude · on this phone", substring = true).assertExists()
            rule.onNodeWithText("crash · ", substring = true).assertExists()
        } finally {
            vm.clearForTest()
        }
    }
}
