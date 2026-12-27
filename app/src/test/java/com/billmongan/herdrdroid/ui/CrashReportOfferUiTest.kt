package com.billmongan.herdrdroid.ui

import android.app.Application

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.cogload.CoordinatorFile
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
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

    /** What a Copy put on this phone's clipboard, as a share would read it. */
    private fun clip(): String =
        app.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            ?.getItemAt(0)?.text?.toString().orEmpty()

    /** Writes a view model's own state field, which a test needs to seed before the screen opens. */
    private fun state(v: AppViewModel, name: String, value: Any?) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
            .get(v) as androidx.compose.runtime.MutableState<Any?>).value = value
    }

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
        one()
        CrashReport.markOffered(CrashReport.pending(app).single())
        val text = CrashReport.pending(app).single().text
        val vm = AppViewModel(app)
        try {
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("Copy report: thread main: IllegalStateException").performClick()
            rule.runOnIdle { assertEquals(text, clip()) }
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performClick()
            // F1: a crash row's review carries every action a problem report's does. The row stays in the tree
            // behind the dialog, so each shared action reads twice: once on the row, once on the review.
            rule.onNodeWithText("Send to coordinator").assertDoesNotExist()
            rule.onNodeWithText("Save to phone").assertExists()
            for (what in listOf("Share", "Delete")) {
                val described = rule.onAllNodesWithContentDescription(
                    "$what report: thread main: IllegalStateException", useUnmergedTree = true,
                ).fetchSemanticsNodes()
                assertEquals("$what on the row and on its review", 2, described.size)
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
        one()
        val text = CrashReport.pending(app).single().text
        rule.setContent { CrashReportOffer() }
        rule.onNodeWithTag("crash-copy").performClick()
        rule.runOnIdle {
            val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip
            assertEquals(text, clip?.getItemAt(0)?.text?.toString())
        }
        assertEquals(1, CrashReport.pending(app).size)
    }

    /** F2: with no coordinator the button is still there, off, and says why. */
    @Test fun withNoCoordinatorTheButtonIsHiddenAndSaysWhy() {
        one()
        val vm = AppViewModel(app)
        try {
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performScrollTo().performClick()
            rule.onNodeWithText("Send to coordinator").assertDoesNotExist()
            // No coordinator file, so the reason names it in plain words.
            rule.onNodeWithTag("crash-destination").assertTextContains("No coordinator", substring = true)
        } finally {
            vm.clearForTest()
        }
    }

    /** F4: two taps make one ticket; the second finds the button off. */
    // Robolectric #8460 spins layout for a dialog text field at 420dp.
    @Config(qualifiers = "w320dp-h1000dp")
    @Test fun everyExportOpensThePhonePickerAndReviewsBeforeQueueing() {
        val vm = AppViewModel(app)
        try {
            val kinds = listOf("debug", "screen", "diagnostics", "crash", "freeze", "problem", "chat", "bench", "usage", "issue")
            val picker = com.billmongan.herdrdroid.SettingsDiagnosticLog2216UiTest.DocumentPicker()
            val selected = androidx.compose.runtime.mutableStateOf(kinds.first())
            com.billmongan.herdrdroid.DraftSeal.seal = { it }
            rule.runOnIdle {
                state(vm, "servers", listOf(Server(id = "fixture", name = "Fixture", host = "fixture", port = 1,
                    user = "fixture", herdrPath = "/fixture/herdr")))
                state(vm, "current", vm.servers.single())
                state(vm, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "lead")))
                val file = CoordinatorFile("lead", "p1")
                vm.coordinatorSync.files["fixture"] = file
                vm.crashDelivery.checked("fixture", vm.panes, file, Any())
            }
            rule.setContent {
                val kind = selected.value
                androidx.compose.runtime.CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides picker) {
                    androidx.compose.runtime.key(kind) {
                        Column { ReportActions(vm, "fixture", "export-$kind") {
                            com.billmongan.herdrdroid.PhoneReport(kind, "$kind content", "fixture")
                        } }
                    }
                }
            }
            for ((index, kind) in kinds.withIndex()) {
                rule.runOnIdle { selected.value = kind }
                val destination = android.net.Uri.parse("content://report-test/$kind.txt")
                val output = java.io.ByteArrayOutputStream()
                shadowOf(app.contentResolver).registerOutputStream(destination, output)
                picker.prefix = "herdrdroid-$kind.txt"
                rule.onNodeWithText("Save to phone").performClick()
                rule.runOnIdle { picker.complete(destination) }
                assertEquals("$kind content", output.toString("UTF-8"))
                rule.onNodeWithText("Send to coordinator").performClick()
                rule.onNodeWithTag("report-preview").assertTextContains(if (kind == "diagnostics") "[omitted]" else "$kind content")
                rule.runOnIdle { assertEquals(index, vm.crashDelivery.ticketsForTest()) }
                rule.onNodeWithTag("confirm-report").performClick()
                rule.waitUntil(10_000) { rule.runOnIdle { vm.crashDelivery.ticketsForTest() == index + 1 } }
            }
        } finally { vm.clearForTest() }
    }

    // Robolectric #8460 spins layout for a dialog text field at 420dp.
    @Config(qualifiers = "w320dp-h1000dp")
    @Test fun twoTapsMakeOneTicketAndTheSecondIsOff() {
        one()
        val vm = AppViewModel(app)
        try {
            rule.runOnIdle {
                state(vm, "servers", listOf(Server(id = "fixture", name = "Fixture", host = "fixture", port = 1,
                    user = "fixture", herdrPath = "/fixture/herdr")))
                state(vm, "current", vm.servers.single())
                state(vm, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture", tabLabel = "lead")))
                val file = CoordinatorFile("lead", "p1")
                vm.coordinatorSync.files["fixture"] = file
                // A target is only known once the pane list has been read against this connection.
                vm.crashDelivery.checked("fixture", vm.panes, file, Any())
            }
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performScrollTo().performClick()
            rule.onNodeWithTag("crash-coordinator").performScrollTo().performClick()
            assertEquals(0, vm.crashDelivery.ticketsForTest())
            rule.onNodeWithTag("report-preview").assertExists()
            com.billmongan.herdrdroid.DraftSeal.seal = { it }
            rule.onNodeWithTag("confirm-report").performClick()
            rule.waitUntil(10_000) { rule.runOnIdle { vm.crashDelivery.ticketsForTest() == 1 } }
            rule.onNodeWithTag("crash-coordinator").assertExists().assertIsNotEnabled()
        } finally {
            vm.clearForTest()
        }
    }

    /** F5: a row of each kind says what it is, when, whose, and where it is now. */
    @Test fun eachRowShowsKindTimeWhoAndState() {
        val vm = AppViewModel(app)
        try {
            one()
            rule.runOnIdle {
                state(vm, "servers", listOf(Server(id = "fixture", name = "Fixture", host = "fixture", port = 1,
                    user = "fixture", herdrPath = "/fixture/herdr")))
                state(vm, "current", vm.servers.single())
                state(vm, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/fixture")))
            }
            vm.noteSendProblem("fixture", "p1", "Not sent: the pane is busy.")
            val r = checkNotNull(vm.failureReports.find("fixture", "p1", "claude", "Not sent: the pane is busy."))
            vm.failureReports.keep(r.id, r.lines, "")
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithText("problem · ", substring = true).assertExists()
            rule.onNodeWithText("claude · on this phone", substring = true).assertExists()
            rule.onNodeWithText("crash · ", substring = true).assertExists()
        } finally {
            vm.clearForTest()
        }
    }

    private val row = "report: thread main: IllegalStateException"

    /** Only the report's name is state: the app going to the background with a review open must not fail. */
    @Test fun anOpenCrashReviewSurvivesARestart() {
        one()
        val vm = AppViewModel(app)
        try {
            val restore = StateRestorationTester(rule)
            restore.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("View $row").performScrollTo().performClick()
            rule.onNodeWithTag("report-text").assertExists()
            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithTag("report-text").assertExists()
        } finally {
            vm.clearForTest()
        }
    }

    /** A deleted crash file has no version to tell the list: the row and the count go all the same. */
    @Test fun aDeletedCrashFileLeavesTheListAtOnce() {
        one()
        val vm = AppViewModel(app)
        try {
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("Delete $row").performScrollTo().performClick()
            rule.onNodeWithText("Delete report").performClick()
            rule.onNodeWithContentDescription("View $row").assertDoesNotExist()
            rule.onNodeWithText("No reports yet.", substring = true).assertExists()
        } finally {
            vm.clearForTest()
        }
    }

    @Test fun aCrashReviewPostsToGitHubSavesOnTheServerAndDeletesAfterAsking() {
        one()
        val vm = AppViewModel(app)
        try {
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("View $row").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Save on server $row").performScrollTo().performClick()
            rule.onNodeWithText("Not saved: no server is connected.", substring = true).assertExists()
            rule.onNodeWithContentDescription("Post to GitHub $row").performScrollTo().performClick()
            rule.runOnIdle { assertTrue(checkNotNull(vm.issues.draft).title.contains("crash report")) }
            rule.onAllNodesWithContentDescription("Delete $row")[1].performScrollTo().performClick()
            assertEquals("deleted without asking", 1, CrashReport.pending(app).size)
            rule.onNodeWithText("Delete report").performClick()
            assertTrue(CrashReport.pending(app).isEmpty())
            rule.onNodeWithTag("report-text").assertDoesNotExist()
        } finally {
            vm.clearForTest()
        }
    }
}
