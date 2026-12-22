package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.CLAUDE_CHECKBOX_ACTION
import com.billmongan.herdrdroid.herdr.QuestionPills
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.menuKeys
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.shownChoices
import com.billmongan.herdrdroid.herdr.stripAnsi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the user's four multi-select AskUserQuestion navigation bugs (2.2.18):
 * 1) Multi-question cards render question bubbles (tabs) right on a checked middle tab,
 * 2) Navigation between tab bubbles works (left/right, including on checkbox rows),
 * 3) Next below "Type something else" is detected across all cursor positions and widths,
 * 4) Tapping Next sends the exact key list (down, down, enter from option 4; enter from Next),
 * plus multi-select Submit/Cancel and the full phone action key map table.
 *
 * Red-first evidence: these tests were committed at 03ad071f9 against the base, where the
 * QuestionPills members and Prompt.claudeCheckboxAction they call already exist, so they failed
 * as behaviour failures (not compile errors); dad624713 is the fix.
 *
 * Fixture extensions: the five tab-bar captures carry ANSI reverse video and are `.ansi`; the two
 * submit captures are plain text and keep `.txt`. Both are real captures, so the extension follows
 * the content rather than one folder-wide convention.
 *
 * Tab done flags: a tab is done when its answers are complete, and that includes the current tab,
 * so a checked middle tab reads [true, true, false, false] rather than marking only tabs before it.
 */
class ClaudeMultiSelectNav2218Test {
    private val expectedTabs = listOf("Tab one", "Tab two", "Tab three", "Submit")

    private fun raw(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2218/claude-ask/$name")?.readText()) { name }

    @Test fun checkedMiddleTabRendersTabsInOrderWithCurrentAndDoneState() {
        for (file in listOf("multiselect-nav-tab2-checked4-134.ansi", "multiselect-nav-tab2-checked4-60.ansi")) {
            val text = raw(file)
            val prompt = checkNotNull(detectPrompt(text, blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertTrue("$file multi", prompt.multi)

            val tabs = prompt.shownParts().tabs
            assertEquals("$file tab titles", expectedTabs, tabs.map { it.title })
            // Done means the tab's answers are complete; the current tab can be done too.
            assertEquals("$file done flags", listOf(true, true, false, false), tabs.map { it.done })
            assertEquals("$file current tab", "Tab two", tabs.single { it.current }.title)

            val bar = checkNotNull(QuestionPills.bar(text)) { "$file bar null" }
            assertTrue("$file bar must be marked for pill navigation", bar.marked)
            assertEquals("$file bar current index", 1, bar.current)
        }
    }

    @Test fun tabBubbleNavigationMovesLeftAndRightFromMiddleTabAndCheckboxRows() {
        for (file in listOf(
            "multiselect-nav-tab2-checked4-134.ansi",
            "multiselect-nav-tab2-checked4-60.ansi",
            "multiselect-nav-tab2-next-134.ansi",
            "multiselect-nav-tab2-next-60.ansi",
        )) {
            val text = raw(file)
            val stripped = stripAnsi(text)
            val prompt = checkNotNull(detectPrompt(text, blocked = true, agent = "claude")) { "$file: null" }
            assertTrue("$file pills tappable", QuestionPills.tappable("claude", prompt))

            val leftPlan = QuestionPills.plan("claude", prompt, 0, "Tab one", stripped, prompt)
            assertEquals("$file left to Tab one", QuestionPills.Plan.Send(listOf("left"), 1, 0), leftPlan)

            val rightPlan = QuestionPills.plan("claude", prompt, 2, "Tab three", stripped, prompt)
            assertEquals("$file right to Tab three", QuestionPills.Plan.Send(listOf("right"), 1, 2), rightPlan)

            val submitPlan = QuestionPills.plan("claude", prompt, 3, "Submit", stripped, prompt)
            assertEquals("$file right twice to Submit", QuestionPills.Plan.Send(listOf("right", "right"), 1, 3), submitPlan)

            val samePlan = QuestionPills.plan("claude", prompt, 1, "Tab two", stripped, prompt)
            assertEquals("$file already on Tab two", QuestionPills.Plan.Already, samePlan)
        }

        // Last checkbox before "Chat about this" (no Type something row) is NOT a typed row: tab nav must work.
        val noTyped = raw("multi-ask-q1-multiselect-134.txt")
            .replace("❯ 1. [ ] lane-a", "  1. [ ] lane-a")
            .replace("  2. [ ] lane-b", "❯ 2. [ ] lane-b")
        val noTypedPrompt = checkNotNull(detectPrompt(noTyped, blocked = true, agent = "claude"))
        assertFalse("checkbox row before Chat about this must not block tab navigation",
            QuestionPills.focusOnTypedRow(noTypedPrompt))
    }

    @Test fun nextBelowTypeSomethingElseIsDetectedAndSendsExactKeysAcrossAllCursorRows() {
        // 1) Cursor on Option D (row 4, all 4 checked): Next must be detected and take down, down, enter.
        for (file in listOf("multiselect-nav-tab2-checked4-134.ansi", "multiselect-nav-tab2-checked4-60.ansi")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertEquals("$file selected", "4", prompt.selected)
            val next = checkNotNull(prompt.claudeCheckboxAction) { "$file missing Next below Type something else" }
            assertEquals("$file action label", "Next", next.label)

            val rows = prompt.answerRows()
            assertEquals(
                "$file answerRows order",
                listOf("[x] Option A", "[x] Option B", "[x] Option C", "[x] Option D", "Type something else", "Next"),
                rows.map { it.label },
            )
            assertEquals("$file move to Next from option 4", listOf("down", "down"), moveKeys(prompt, next))
            assertEquals("$file press Next from option 4", listOf("down", "down", "enter"), menuKeys(prompt, next))
            assertEquals("$file toggle Option D", listOf("space"), menuKeys(prompt, rows[3]))
            assertEquals("$file toggle Option C (up)", listOf("up", "space"), menuKeys(prompt, rows[2]))
            assertEquals("$file toggle Option A (up x3)", listOf("up", "up", "up", "space"), menuKeys(prompt, rows[0]))
        }

        // 2) Cursor on "5. Type something else": Next is down, enter; tab nav refused on typed row.
        val typedText = raw("multiselect-nav-tab2-typed-134.ansi")
        val typedPrompt = checkNotNull(detectPrompt(typedText, blocked = true, agent = "claude"))
        assertEquals("5", typedPrompt.selected)
        val typedNext = checkNotNull(typedPrompt.claudeCheckboxAction)
        assertEquals(listOf("down"), moveKeys(typedPrompt, typedNext))
        assertEquals(listOf("down", "enter"), menuKeys(typedPrompt, typedNext))
        assertTrue(QuestionPills.focusOnTypedRow(typedPrompt))

        // 3) Cursor on Next: Next is enter only; Option D is up, up, space.
        for (file in listOf("multiselect-nav-tab2-next-134.ansi", "multiselect-nav-tab2-next-60.ansi")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertEquals("$file selected", CLAUDE_CHECKBOX_ACTION, prompt.selected)
            val next = checkNotNull(prompt.claudeCheckboxAction) { "$file missing Next" }
            assertEquals("$file move to Next", emptyList<String>(), moveKeys(prompt, next))
            assertEquals("$file press Next", listOf("enter"), menuKeys(prompt, next))
            val rows = prompt.answerRows()
            assertEquals("$file toggle Option D from Next", listOf("up", "up", "space"), menuKeys(prompt, rows[3]))
        }
    }

    @Test fun submitTabWithMultiSelectAnswersSendsExactSubmitAndCancelKeys() {
        for (file in listOf("multiselect-nav-submit-134.txt", "multiselect-nav-submit-60.txt")) {
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertEquals("$file selected", "1", prompt.selected)
            val tabs = prompt.shownParts().tabs
            assertEquals("$file tabs", expectedTabs, tabs.map { it.title })
            assertEquals("$file current", "Submit", tabs.single { it.current }.title)
            val choices = shownChoices(prompt.choices)
            assertEquals(listOf("Submit answers", "Cancel"), choices.map { it.label })
            assertEquals(listOf("enter"), menuKeys(prompt, choices[0]))
            assertEquals(listOf("down", "enter"), menuKeys(prompt, choices[1]))
        }
    }

    @Test fun phoneActionKeyMapTableMatchesClaudeCodeKeys() {
        val midRaw = raw("multiselect-nav-tab2-checked4-134.ansi")
        val mid = checkNotNull(detectPrompt(midRaw, blocked = true, agent = "claude"))
        val midRows = mid.answerRows()
        val next = checkNotNull(mid.claudeCheckboxAction)
        val submit = checkNotNull(detectPrompt(raw("multiselect-nav-submit-134.txt"), blocked = true, agent = "claude"))
        val submitChoices = shownChoices(submit.choices)

        val keyMap: Map<String, List<String>?> = mapOf(
            "option_tap_focused" to menuKeys(mid, midRows[3]),
            "arrow_up_move" to moveKeys(mid, midRows[2]),
            "arrow_down_move" to moveKeys(mid, midRows[4]),
            "next_from_option4" to menuKeys(mid, next),
            "tab_bubble_left" to QuestionPills.claudeKeys(1, 0),
            "tab_bubble_right" to QuestionPills.claudeKeys(1, 2),
            "submit_focused" to menuKeys(submit, submitChoices[0]),
            "cancel_from_submit" to menuKeys(submit, submitChoices[1]),
        )

        assertEquals(
            mapOf(
                "option_tap_focused" to listOf("space"),
                "arrow_up_move" to listOf("up"),
                "arrow_down_move" to listOf("down"),
                "next_from_option4" to listOf("down", "down", "enter"),
                "tab_bubble_left" to listOf("left"),
                "tab_bubble_right" to listOf("right"),
                "submit_focused" to listOf("enter"),
                "cancel_from_submit" to listOf("down", "enter"),
            ),
            keyMap,
        )
    }

    @Test fun boxBarMultiSelectWithTypeSomethingElseStillShowsNext() {
        // Review L1 (muse): a box-bar ("← ☐ ... →") multi-select with an unchecked
        // "Type something else" row above Next must still detect Next and move past the write-in row.
        val screen = raw("multi-ask-q1-multiselect-134.txt")
            .replace("     Next\n", "  3. Type something else\n     Next\n")
            .replace("  3. Chat about this", "  4. Chat about this")
        val p = checkNotNull(detectPrompt(screen, blocked = true, agent = "claude"))
        val action = checkNotNull(p.claudeCheckboxAction) { "Next missing on box-bar multi-select with Type something else" }
        assertEquals("Next", action.label)
        assertEquals(listOf("down", "down", "down", "enter"), menuKeys(p, action))
    }
}
