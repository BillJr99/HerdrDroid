package com.billmongan.herdrdroid.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.IssueDraft
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.diag.IssueState
import com.billmongan.herdrdroid.diag.Known
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * 2.3.2: the page before a public issue.
 * Runs at 320 dp wide: under Robolectric a dialog with a wider text field never goes idle.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w320dp-h760dp")
class IssuePage232UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val known = Known(servers = listOf("quokka"))
    private val posts = mutableListOf<Pair<String, String>>()
    private var closed = 0

    private fun draft(lines: List<String> = listOf("Not sent on quokka.", "", "Agent: claude"), screen: List<String>? = listOf("Screen at that moment:", "hello")) =
        IssueDraft("id", known, "Not sent on quokka.", lines, screen)

    private fun show(d: IssueDraft, state: IssueState? = null) = rule.setContent {
        IssuePage(d, state, "box", { t, b -> posts += t to b }, { closed++ })
    }

    private fun text(tag: String): String = rule.onNodeWithTag(tag).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }

    @Test fun whatThePageShowsIsWhatIsSent() {
        val d = draft()
        show(d)
        rule.onNodeWithText("This will be posted publicly on GitHub").assertExists()
        rule.onNodeWithText("2 private details taken out", substring = true).assertExists()
        rule.onNodeWithTag("issue-line-2").performScrollTo().performClick()
        rule.onNodeWithTag("issue-post").performClick()
        val shown = listOf(text("issue-fence-open"), text("issue-line-0"), text("issue-line-1"), text("issue-fence-close")).joinToString("\n")
        assertEquals("Not sent on [server]." to shown, posts.single())
    }

    @Test fun theTypedTitleIsCleanedAndShownAsItGoes() {
        show(draft())
        rule.onNodeWithTag("issue-title").performScrollTo().performTextReplacement("quokkabroke for a@b.example")
        rule.runOnIdle {}
        assertEquals("[server]broke for [email]", text("issue-title-posted"))
        rule.onNodeWithTag("issue-post").performClick()
        assertEquals("[server]broke for [email]", posts.single().first)
    }

    @Test fun theScreenGoesOnlyWhenAsked() {
        val d = draft()
        show(d)
        rule.onNodeWithText("Screen text may still hold private words.").assertExists()
        rule.onNodeWithText("Add the screen text").performScrollTo().performClick()
        rule.onNodeWithTag("issue-post").performClick()
        assertTrue(posts.single().second.contains("hello"))
    }

    @Test fun aPrivatePaneOffersNoScreen() {
        show(draft(screen = null))
        rule.onNodeWithText("Add the screen text").assertDoesNotExist()
    }

    @Test fun cancelSendsNothing() {
        show(draft())
        rule.onNodeWithTag("issue-cancel").performClick()
        assertEquals(1, closed)
        assertTrue(posts.isEmpty())
    }

    @Test fun backSendsNothing() {
        show(draft())
        rule.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        rule.waitForIdle()
        assertEquals(1, closed)
        assertTrue(posts.isEmpty())
    }

    @Test fun aRotationSendsNothingAndKeepsTheLinesTakenOut() {
        val d = draft()
        val restore = StateRestorationTester(rule)
        restore.setContent { IssuePage(d, null, "box", { t, b -> posts += t to b }, { closed++ }) }
        rule.onNodeWithTag("issue-line-0").performScrollTo().performClick()
        restore.emulateSavedInstanceStateRestore()
        assertTrue(posts.isEmpty())
        assertEquals(setOf(0), d.removed)
    }

    @Test fun aSecretStillThereStopsThePostAndNamesTheLine() {
        // Cut in two by the screen, so no rule for one line can see it.
        val d = draft(lines = listOf("Not sent.", "ghp_abcdefghij", "0123456789abcdefgh"), screen = null)
        show(d)
        rule.onNodeWithTag("issue-secret").assertExists()
        rule.onNodeWithTag("issue-post").assertIsNotEnabled()
        rule.onNodeWithTag("issue-line-1").performScrollTo().performClick()
        rule.onNodeWithTag("issue-post").assertIsEnabled()
    }

    @Test fun aLongReportShowsItsCut() {
        show(draft(lines = List(61) { "w ".repeat(500).trim() }, screen = null))
        rule.onNodeWithTag("issue-cut").assertExists()
    }

    @Test fun aPostUnderWayTakesNoSecondTap() {
        show(draft(), IssueState.Posting)
        rule.onNodeWithTag("issue-post").assertIsNotEnabled()
    }

    @Test fun afterwardsThePageSaysWhatHappened() {
        var state by mutableStateOf<IssueState>(IssueState.Uncertain)
        val d = draft()
        rule.setContent { IssuePage(d, state, "box", { t, b -> posts += t to b }, { closed++ }) }
        rule.onNodeWithText("It may have been posted. Check GitHub before you post again.").assertExists()
        rule.onNodeWithText("See the issues").assertExists()
        state = IssueState.NotPosted("gh is not installed on box.")
        rule.onNodeWithText("Not posted. gh is not installed on box.").assertExists()
        rule.onNodeWithText("Open GitHub in the browser").assertExists()
        state = IssueState.Posted("https://github.com/BillJr99/HerdrDroid/issues/41")
        rule.onNodeWithText("Issue #41 posted").assertExists()
        rule.onNodeWithText("Open").assertExists()
        rule.onNodeWithTag("issue-post").assertDoesNotExist()
    }
}
