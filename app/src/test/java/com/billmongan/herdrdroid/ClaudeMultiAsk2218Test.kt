package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.shownChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for Claude Code's 2-question AskUserQuestion flow:
 * 1) Q1 multi-select with checkboxes + Next step (cursor on option 1 or on Next),
 * 2) Q2 single-select in the same Ask,
 * 3) Final "Review your answers" Submit / Cancel screen.
 */
class ClaudeMultiAsk2218Test {
    private val expectedTabs = listOf("Parked lanes", "Lane pick", "Submit")

    private fun raw(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2218/claude-ask/$name")?.readText()) { name }

    @Test fun q1MultiselectCursorOnOptionOneDetectsAndAdvancesViaNext() {
        for (file in listOf("multi-ask-q1-multiselect-134.txt", "multi-ask-q1-multiselect-60.txt")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertTrue("$file multi", prompt.multi)
            assertEquals("$file question", "Which parked lanes should keep running after the round cap?", prompt.question)
            assertEquals("$file selected", "1", prompt.selected)

            val tabs = prompt.shownParts().tabs
            assertEquals("$file tabs", expectedTabs, tabs.map { it.title })
            assertEquals("$file current tab", "Parked lanes", tabs.single { it.current }.title)

            val choices = shownChoices(prompt.choices)
            assertEquals(
                "$file choices",
                listOf("[ ] lane-a", "[ ] lane-b", "Chat about this"),
                choices.map { it.label },
            )
            val nextAction = checkNotNull(prompt.claudeCheckboxAction) { "$file missing Next action" }
            assertEquals("$file action label", "Next", nextAction.label)

            // Toggle checkboxes with Space.
            assertEquals("$file toggle 1", listOf("space"), menuKeys(prompt, choices[0]))
            assertEquals("$file toggle 2", listOf("down", "space"), menuKeys(prompt, choices[1]))

            // Advance via Next: Down, Down to reach Next, then Enter.
            assertEquals("$file move to Next", listOf("down", "down"), moveKeys(prompt, nextAction))
            assertEquals("$file press Next", listOf("down", "down", "enter"), menuKeys(prompt, nextAction))
        }
    }

    @Test fun q1MultiselectCursorOnNextDetectsAndSubmitsWithEnter() {
        for (file in listOf("multi-ask-q1-multiselect-next-134.txt", "multi-ask-q1-multiselect-next-60.txt")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertTrue("$file multi", prompt.multi)
            assertEquals("$file selected", CLAUDE_CHECKBOX_ACTION, prompt.selected)

            val nextAction = checkNotNull(prompt.claudeCheckboxAction) { "$file missing Next action" }
            assertEquals("$file action label", "Next", nextAction.label)
            assertEquals("$file move to Next", emptyList<String>(), moveKeys(prompt, nextAction))
            assertEquals("$file press Next", listOf("enter"), menuKeys(prompt, nextAction))

            val choices = shownChoices(prompt.choices)
            assertEquals("$file toggle 2 from Next", listOf("up", "space"), menuKeys(prompt, choices[1]))
            assertEquals("$file toggle 1 from Next", listOf("up", "up", "space"), menuKeys(prompt, choices[0]))
        }
    }

    @Test fun q1MultiselectLowercaseFooterStillDetectsNext() {
        val lower = raw("multi-ask-q1-multiselect-134.txt")
            .replace("Enter to select · ↑/↓ to navigate · Esc to cancel", "enter to select · ↑/↓ to navigate · esc to cancel")
        val prompt = checkNotNull(detectPrompt(lower, blocked = true, agent = "claude"))
        assertFalse(prompt.terminalReview)
        assertTrue(prompt.claudeAsk)
        val nextAction = checkNotNull(prompt.claudeCheckboxAction)
        assertEquals("Next", nextAction.label)
        assertEquals(listOf("down", "down", "enter"), menuKeys(prompt, nextAction))
    }

    @Test fun q2SingleSelectDetectsAndAnswersWithDownAndEnter() {
        for (file in listOf("multi-ask-q2-single-134.txt", "multi-ask-q2-single-60.txt")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertFalse("$file multi", prompt.multi)
            assertEquals("$file question", "Which lane should run next?", prompt.question)
            assertEquals("$file selected", "1", prompt.selected)

            val tabs = prompt.shownParts().tabs
            assertEquals("$file tabs", expectedTabs, tabs.map { it.title })
            assertEquals("$file current tab", "Lane pick", tabs.single { it.current }.title)
            assertEquals("$file done", listOf(true, false, false), tabs.map { it.done })

            val choices = shownChoices(prompt.choices)
            assertEquals(
                "$file choices",
                listOf("slim-18 (Recommended)", "lane-c", "Type something.", "Chat about this"),
                choices.map { it.label },
            )
            assertEquals("$file pick 1", listOf("enter"), menuKeys(prompt, choices[0]))
            assertEquals("$file pick 2", listOf("down", "enter"), menuKeys(prompt, choices[1]))
            assertEquals("$file move to 2", listOf("down"), moveKeys(prompt, choices[1]))
        }
    }

    @Test fun submitReviewScreenDetectsAndAnswersSubmitOrCancel() {
        for (file in listOf("multi-ask-submit-134.txt", "multi-ask-submit-60.txt")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertEquals("$file selected", "1", prompt.selected)

            val tabs = prompt.shownParts().tabs
            assertEquals("$file tabs", expectedTabs, tabs.map { it.title })
            assertEquals("$file current tab", "Submit", tabs.single { it.current }.title)
            assertEquals("$file done", listOf(true, true, false), tabs.map { it.done })

            val choices = shownChoices(prompt.choices)
            assertEquals("$file choices", listOf("Submit answers", "Cancel"), choices.map { it.label })
            assertEquals("$file submit keys", listOf("enter"), menuKeys(prompt, choices[0]))
            assertEquals("$file cancel keys", listOf("down", "enter"), menuKeys(prompt, choices[1]))
        }

        // Plain submit review without footer also keeps claudeAsk = true and stays answerable.
        val noFooter = raw("multi-ask-submit-134.txt")
            .replace("\nEnter to select · ↑/↓ to navigate · Esc to cancel\n", "\n")
        val noFooterPrompt = checkNotNull(detectPrompt(noFooter, blocked = true, agent = "claude"))
        assertFalse("no-footer terminalReview", noFooterPrompt.terminalReview)
        assertTrue("no-footer claudeAsk", noFooterPrompt.claudeAsk)
        assertEquals(listOf("Submit answers", "Cancel"), shownChoices(noFooterPrompt.choices).map { it.label })
        assertEquals(listOf("enter"), menuKeys(noFooterPrompt, shownChoices(noFooterPrompt.choices)[0]))
    }

    @Test fun submitReviewWithCancelFocusedMovesUpToSubmitOrEnterToCancel() {
        val prompt = checkNotNull(
            detectPrompt(raw("multi-ask-submit-cancel-134.txt"), blocked = true, agent = "claude")
        )
        assertFalse(prompt.terminalReview)
        assertTrue(prompt.claudeAsk)
        assertEquals("2", prompt.selected)

        val choices = shownChoices(prompt.choices)
        assertEquals(listOf("Submit answers", "Cancel"), choices.map { it.label })
        assertNotNull(moveKeys(prompt, choices[0]))
        assertEquals(listOf("up"), moveKeys(prompt, choices[0]))
        assertEquals(listOf("up", "enter"), menuKeys(prompt, choices[0]))
        assertEquals(listOf("enter"), menuKeys(prompt, choices[1]))
    }
}
