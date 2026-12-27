package com.billmongan.herdrdroid.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.clearForTest
import com.billmongan.herdrdroid.diag.CrashReport
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Server
import com.billmongan.herdrdroid.diag.FailureReport
import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 2.2.33: the Report this button, the review of a report, and the Reports list.
 * Runs at 320 dp wide: under Robolectric a dialog with a wider text field never goes idle.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h760dp")
class ReportThis2233UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val noted = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val cards = mutableListOf<Prompt>()
    private val report = ReportThis({ why, _ -> noted += why }, { why, _ -> opened += why }, { cards += it })

    private fun sample(lines: List<String> = listOf("Not sent.", "Agent: claude", "Allow this action?"), leftOut: String? = null, kept: Boolean = false) =
        FailureReport("id", "key", "base", "srv", "p1", "claude", "Not sent.", 0, 0, 1, lines, leftOut, kept = kept)

    @Test fun aFailureNoteOffersAReportAndAnOrdinaryOneDoesNot() {
        rule.setContent { CompositionLocalProvider(LocalReportThis provides report) {
            androidx.compose.foundation.layout.Column {
                ErrorBanner("Could not confirm delivery. Refresh the question.") {}
                ErrorBanner("Message sent.") {}
            }
        } }
        rule.onAllNodesWithText("Report this").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        rule.runOnIdle { assertEquals(listOf("Could not confirm delivery. Refresh the question."), noted) }
        rule.onNodeWithText("Report this").performClick()
        rule.runOnIdle { assertEquals(noted, opened) }
    }

    @Test fun noButtonWhereNothingCanBeReported() {
        rule.setContent { ErrorBanner("Not sent.") {} }
        rule.onNodeWithText("Report this").assertDoesNotExist()
    }

    @Test fun aWaitingMessageThatFailedOffersAReportInBothLooks() {
        rule.setContent { CompositionLocalProvider(LocalReportThis provides report) {
            androidx.compose.foundation.layout.Column {
                for (bubble in listOf(true, false)) PendingMessageRow("Not sent", "Hello", {}, null, null, chatBubble = bubble, report = "Not sent: row $bubble")
                PendingMessageRow("Queued", "Later", {}, null, null)
            }
        } }
        rule.runOnIdle { assertEquals(listOf("Not sent: row true", "Not sent: row false"), noted) }
        assertEquals(2, rule.onAllNodesWithText("Report this").fetchSemanticsNodes().size)
    }

    @Test fun aCardsMenuReportsThatCard() {
        val card = Prompt("Delete it?", listOf(Choice("Yes", "1", false), Choice("No", "2", false)))
        rule.setContent { CompositionLocalProvider(LocalReportThis provides report) {
            PromptCard(card, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
        } }
        rule.onNodeWithContentDescription("Card options").performClick()
        rule.onNodeWithText("Report this card").performClick()
        rule.runOnIdle { assertEquals(listOf("Delete it?"), cards.map { it.question }) }
    }

    /** 2.3.5: what an answer sends is one tap away, and a row to type in has its box like the others. */
    @Test fun aCardShowsTheKeysOnlyWhenAskedAndEveryRowWithABoxHasOne() {
        val screen = checkNotNull(javaClass.getResource("/screens/claude/captured-2.1.332-multiselect/screen.ansi")).readText()
        val card = checkNotNull(com.billmongan.herdrdroid.herdr.detectPrompt(screen, blocked = true, agent = "claude"))
        rule.setContent { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            PromptCard(card, "Claude", onChoice = {}, onKey = {}, onTypeAnswer = {})
        } }
        assertEquals(3, rule.onAllNodesWithTag("claude-choice-checkbox", useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("[ ] Type", substring = true, useUnmergedTree = true).assertDoesNotExist()
        fun sends() = rule.onAllNodesWithText("Send", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size
        val quiet = sends()
        for (shown in listOf(true, false)) {
            rule.onNodeWithTag("card-menu").performScrollTo().performClick()
            rule.onNodeWithText("Report this card").assertDoesNotExist()
            rule.onNodeWithTag("card-keys").performClick(); rule.waitForIdle()
            assertEquals(shown, sends() > quiet)
        }
    }

    private fun review(r: FailureReport, leftOut: List<String>? = null, saved: MutableList<Pair<List<String>, String>> = mutableListOf()):
        MutableList<Pair<List<String>, String>> {
        rule.setContent {
            ReportReviewDialog(r, leftOut, "Desk", saving = false, result = null,
                onSave = { l, n -> saved += l to n }, onShare = { l, n -> saved += (l + "shared") to n }, onDone = {})
        }
        return saved
    }

    @Test fun linesCanBeTakenOutAndASentenceAdded() {
        val saved = review(sample())
        rule.onNodeWithText("Allow this action?").performScrollTo().assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In the report")).performClick()
        rule.onNodeWithText("Allow this action?").assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Taken out"))
        rule.onNodeWithTag("report-note").performScrollTo().performTextInput("It was idle.")
        rule.runOnIdle { assertTrue(saved.isEmpty()) }
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals(listOf(listOf("Not sent.", "Agent: claude") to "It was idle."), saved) }
    }

    @Test fun aSecondShareOfAnEditedReportTakesNothingMoreOut() {
        var shown by mutableStateOf(sample(listOf("one", "two", "three")))
        val shared = mutableListOf<List<String>>()
        rule.setContent {
            ReportReviewDialog(shown, null, "Desk", saving = false, result = null,
                onSave = { _, _ -> }, onShare = { l, n -> shared += l; shown = shown.copy(lines = l, note = n, kept = true) }, onDone = {})
        }
        for (line in listOf("one", "two")) {
            rule.onNodeWithText(line).performScrollTo().performClick()
            rule.onNodeWithText("Share report").performClick()
        }
        rule.onNodeWithText("Share report").performClick()
        rule.runOnIdle { assertEquals(listOf(listOf("two", "three"), listOf("three"), listOf("three")), shared) }
    }

    @Test fun aPrivateScreenIsAddedOnlyByATap() {
        val saved = review(sample(leftOut = "This pane is private."), listOf("Screen at that moment:", "Hidden row"))
        rule.onNodeWithTag("report-left-out").assertExists()
        rule.onNodeWithText("Hidden row").assertDoesNotExist()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals("Screen: left out.", saved.single().first.last()) }
        rule.onNodeWithText("Add the screen text").performScrollTo().performClick()
        rule.onNodeWithText("Hidden row").assertExists()
        rule.onNodeWithText("Share report").performClick()
        rule.runOnIdle { assertTrue("Hidden row" in saved.last().first) }
    }

    @Test fun theReviewSurvivesARestart() {
        val saved = mutableListOf<Pair<List<String>, String>>()
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            ReportReviewDialog(sample(), null, "Desk", saving = false, result = null,
                onSave = { l, n -> saved += l to n }, onShare = { _, _ -> }, onDone = {})
        }
        rule.onNodeWithText("Agent: claude").performScrollTo().performClick()
        rule.onNodeWithTag("report-note").performScrollTo().performTextInput("Mine")
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("Save").performClick()
        rule.runOnIdle { assertEquals(listOf(listOf("Not sent.", "Allow this action?") to "Mine"), saved) }
    }

    @Test fun aLongReportWithLargeTextKeepsItsButtonsAndScrolls() {
        RuntimeEnvironment.setFontScale(2f)
        review(sample(List(200) { "row $it " + "wide ".repeat(30) }))
        for (button in listOf("Save", "Share report", "Cancel")) rule.onNodeWithText(button).assertIsDisplayed()
        rule.onNodeWithTag("report-line-199").performScrollTo().assertIsDisplayed()
    }

    /** The dialog's own words are what Copy hands on: lines taken out stay out, the sentence goes along. */
    @Test fun theReviewCopiesExactlyWhatItShows() {
        rule.setContent {
            ReportReviewDialog(sample(), null, "Desk", saving = false, result = null,
                onSave = { _, _ -> }, onShare = { _, _ -> }, onDone = {},
                onCopy = { lines, note -> clip = "HerdrDroid problem report\n" + copyOf(lines, note) })
        }
        // Take one line out, add a sentence: that is what the copy holds.
        rule.onNodeWithText("Allow this action?").performScrollTo().performClick()
        rule.onNodeWithTag("report-note").performScrollTo().performTextInput("Idle.")
        rule.onNodeWithText("Copy").performClick()
        assertTrue("the kept line went", "Agent: claude" in clip)
        assertFalse("a taken-out line went", "Allow this action?" in clip)
        assertTrue("the sentence went", "Note: Idle." in clip)
    }

    /** F1: a problem report opened from the merged list opens its review, not just a crash file's. */
    @Test fun aProblemReportRowOpensItsOwnReview() {
        clip = ""
        val vm = AppViewModel(app)
        try {
            rule.runOnIdle {
                state(vm, "servers", listOf(Server(id = "srv", name = "Srv", host = "srv", port = 1,
                    user = "srv", herdrPath = "/srv/herdr")))
                state(vm, "current", vm.servers.single())
                state(vm, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/srv")))
            }
            vm.noteSendProblem("srv", "p1", "Not sent: the pane is busy.")
            // The store reads its files on its own thread, so the report is looked up once they are in.
            rule.waitUntil(10_000) { rule.runOnIdle { vm.failureReports.ready } }
            val r = checkNotNull(vm.failureReports.find("srv", "p1", "claude", "Not sent: the pane is busy."))
            vm.failureReports.keep(r.id, r.lines, "")
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            // The row's description carries the problem report's own title, not a crash stack.
            rule.onNodeWithContentDescription("View report: ${r.title}").performScrollTo().performClick()
            // The problem review is the dialog's own line list and note box, not a crash file's raw text.
            rule.onNodeWithTag("report-line-0").assertExists()
            rule.onNodeWithTag("report-note").assertExists()
        } finally {
            vm.clearForTest()
        }
    }

    /** 2.3.6 slice 5: a crash row's title is the thread and the exception class, never the message. */
    @Test fun aCrashTitleIsTheThreadAndClassNotTheMessage() {
        assertEquals("thread main: IllegalStateException",
            stackFirst("HerdrDroid 2.3.5 crash report\napp version: 2.3.5\nagents: none\n" +
                "\nthread main: java.lang.IllegalStateException: open a file on a host failed\n\tat a.B.c(B.kt:1)\n"))
        assertEquals("", stackFirst("HerdrDroid 2.3.5 freeze report\nno stack here\n"))
    }

    /** 2.3.6 slice 5: the review's Send to coordinator keeps the review's own words and says where it goes. */
    @Test fun sendToCoordinatorKeepsTheReviewsWords() {
        rule.setContent {
            ReportReviewDialog(sample(), null, "Desk", saving = false, result = null,
                onSave = { _, _ -> }, onShare = { _, _ -> }, onDone = {},
                onCopy = { lines, note -> clip = copyOf(lines, note) },
                actions = { lines, note ->
                    androidx.compose.material3.Button(onClick = { sent += lines to note }) {
                        androidx.compose.material3.Text("Review file")
                    }
                })
        }
        rule.onNodeWithText("Allow this action?").performScrollTo().performClick()
        rule.onNodeWithTag("report-note").performScrollTo().performTextInput("Idle.")
        rule.onNodeWithText("Review file").performScrollTo().performClick()
        rule.runOnIdle {
            val (lines, note) = sent.single()
            assertFalse("the taken-out line went", "Allow this action?" in lines)
            assertEquals("Idle.", note)
        }
        // And Copy puts the same words on the clipboard.
        rule.onNodeWithText("Copy").performClick()
        assertTrue("the sentence went", "Note: Idle." in clipboardText())
        assertFalse("the taken-out line went", "Allow this action?" in clipboardText())
    }

    private val sent = mutableListOf<Pair<List<String>, String>>()
    private var clip = ""
    private fun copyOf(lines: List<String>, note: String) = lines.joinToString("\n") + if (note.isBlank()) "" else "\nNote: $note"
    private fun clipboardText(): String = clip

    /** What a Copy put on this phone's clipboard, as a share would read it. */
    private fun clipBoard(): String =
        app.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            ?.getItemAt(0)?.text?.toString().orEmpty()

    /** Writes a view model's own state field, which a test needs to seed before the screen opens. */
    private fun state(v: AppViewModel, name: String, value: Any?) {
        @Suppress("UNCHECKED_CAST")
        (AppViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
            .get(v) as androidx.compose.runtime.MutableState<Any?>).value = value
    }

    /** 2.3.6 slice 5: one Diagnostics list holds both kinds, and a row's Copy holds that report's own words. */
    @Test fun oneListHoldsACrashReportAndCopiesIt() {
        val vm = AppViewModel(app)
        try {
            CrashReport.write(app, "crash", "thread main: java.lang.IllegalStateException: boom\n\tat a.B.c(B.kt:1)", "agents")
            val crash = CrashReport.pending(app).single()
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithContentDescription("Copy report: thread main: IllegalStateException").performClick()
            rule.runOnIdle { assertEquals(crash.text, clipBoard()) }
            rule.onNodeWithContentDescription("View report: thread main: IllegalStateException").performScrollTo().performClick()
            // Every row opens the same review: a crash file's carries the actions a problem report's does.
            rule.onNodeWithText("Send to coordinator").assertDoesNotExist()
            rule.onNodeWithText("Save to phone").assertExists()
            rule.onNodeWithTag("report-text").assertExists()
            rule.onNodeWithText("Done").performClick()
            assertEquals(1, CrashReport.pending(app).size)
        } finally {
            CrashReport.dir(app).deleteRecursively()
            vm.clearForTest()
        }
    }

    /** The button makes a real ticket: words kept, one ticket, and the row says where the report is. */
    @Test fun sendToCoordinatorAsksForTheDeliveryOnce() {
        val vm = AppViewModel(app)
        try {
            rule.runOnIdle {
                state(vm, "servers", listOf(Server(id = "srv", name = "Srv", host = "srv", port = 1, user = "srv", herdrPath = "/srv/herdr")))
                state(vm, "current", vm.servers.single())
                state(vm, "panes", listOf(Pane("p1", "tab", "w1", "claude", Status.IDLE, "", "/srv", tabLabel = "lead")))
                val file = com.billmongan.herdrdroid.cogload.CoordinatorFile("lead", "p1")
                vm.coordinatorSync.files["srv"] = file
                vm.crashDelivery.checked("srv", vm.panes, file, Any())
            }
            vm.noteSendProblem("srv", "p1", "Not sent: the pane is busy.")
            rule.waitUntil(10_000) { rule.runOnIdle { vm.failureReports.ready } }
            val r = checkNotNull(vm.failureReports.find("srv", "p1", "claude", "Not sent: the pane is busy."))
            vm.failureReports.keep(r.id, r.lines, "")
            vm.failureReports.saved(r.id, "/srv/inbox/report.txt")
            rule.setContent { Column { ReportsSetting(vm) } }
            rule.onNodeWithTag("reports").performClick()
            rule.onNodeWithText("saved on", substring = true).assertExists()
            rule.onNodeWithContentDescription("View report: ${r.title}").performScrollTo().performClick()
            assertEquals(null, vm.crashDelivery.status(r.id))
            rule.onNodeWithTag("report-coordinator").performScrollTo().performClick()
            rule.runOnIdle { assertEquals(0, vm.crashDelivery.ticketsForTest()) }
            rule.onNodeWithTag("report-preview").assertExists()
            com.billmongan.herdrdroid.DraftSeal.seal = { it }
            rule.onNodeWithTag("confirm-report").performClick()
            rule.waitUntil(10_000) { rule.runOnIdle { vm.crashDelivery.ticketsForTest() == 1 } }
            rule.runOnIdle {
                assertEquals(1, vm.crashDelivery.ticketsForTest())
                assertTrue(checkNotNull(vm.crashDelivery.status(r.id)).startsWith("Waiting"))
            }
            rule.onNodeWithTag("report-coordinator").performScrollTo().assertIsNotEnabled()
        } finally {
            vm.clearForTest()
        }
    }
}
