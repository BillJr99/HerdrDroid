package com.billmongan.herdrdroid.diag

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import com.billmongan.herdrdroid.ui.ScreenFixturePreview
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFixture2217Test {
    @Test fun reportRemovesIdentifiersFromBothReadsAndKeepsTheQuestion() {
        val file = screenFixture("claude", "sampleuser@samplebox /home/user/work\nAllow this action?",
            "sampleuser on samplebox, user@example.com\n~/private/file", listOf("sampleuser", "samplebox"), 0)
        assertEquals("claude-19700101-0000.txt", file.fileName)
        for (value in listOf("sampleuser", "samplebox", "/home/", "example.com", "private/file")) {
            assertFalse(value, file.text.contains(value))
        }
        assertTrue(file.text.contains("Allow this action?"))
        assertTrue(file.text.contains("Visible screen"))
        assertTrue(file.text.contains("Recent output"))
    }

    @Test fun unknownAgentIsNeverUsedAsAFilePath() {
        assertEquals("agent-19700101-0000.txt", screenFixture("../sampleuser", "", "", emptyList(), 0).fileName)
    }
}

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
@org.robolectric.annotation.Config(qualifiers = "w420dp-h1200dp")
class ScreenFixturePreview2217Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    @Test fun previewOnlySharesAfterExplicitTap() {
        val shared = mutableListOf<PaneScreenExport>()
        val file = screenFixture("claude", "Question", "Recent", emptyList(), 0)
        rule.setContent { ScreenFixturePreview(file, false, {}, { shared += it }) }
        rule.runOnIdle { assertTrue(shared.isEmpty()) }
        rule.onNodeWithText("Share report").performClick()
        rule.runOnIdle { assertEquals(listOf(file), shared) }
    }
}
