package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.cardChoiceBlockedReason
import com.billmongan.herdrdroid.herdr.claudeAskFooter
import com.billmongan.herdrdroid.herdr.claudeAskFooterSpan
import com.billmongan.herdrdroid.herdr.detectPrompt
import com.billmongan.herdrdroid.herdr.isCardTypedRow
import com.billmongan.herdrdroid.herdr.moveKeys
import com.billmongan.herdrdroid.herdr.shownChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Claude Code 2.1.341 lowercases the Ask footer, and a 52-column pane drops "to navigate".
 * Those dialogs must still be keyed claudeAsk cards. The older wide layouts stay as they are.
 */
class ClaudeAsk2217Test {
    private data class Opt(val label: String, val description: String?)

    private val tasksQuestion = "How should Tasks task data be classed for pane routing?"
    private val protectQuestion = "Which tooling should the protect gate cover first?"
    private val rulesQuestion = "How should edits to the shared rules files be handled?"
    private val askTabs = listOf("Protect", "Rules files", "Submit")

    private val tasks = listOf(
        Opt(
            "Private: subscription only (Recommended)",
            "Treat Tasks like the other account connectors: subscription panes or own-API models only.",
        ),
        Opt(
            "Public if task is public",
            "Let free panes take Tasks tasks whose content is already public, such as course website work.",
        ),
        Opt("Leave as is", "Keep the current rules unchanged and decide case by case."),
    )
    private val typedElse = Opt("Type something else", null)
    private val typedDot = Opt("Type something.", null)
    private val protect = listOf(
        Opt("Policy only (Recommended)", "Gate changes to the shared policy module first."),
        Opt("Policy and bin tools", "Gate the policy module and every shared tool in the bin folder."),
    )
    private val rules = listOf(
        Opt("Lead tap required (Recommended)", "Every rules file edit waits for a Messages tap."),
        Opt("Free for subscription panes", "Subscription panes edit rules files without a tap."),
    )

    private fun raw(name: String): String =
        checkNotNull(javaClass.getResource("/captures/hd2217/claude-ask/$name")?.readText()) { name }

    private fun assertAsk(
        name: String,
        question: String,
        options: List<Opt>,
        typed: Opt,
        tabs: List<String>,
        current: String,
        done: List<Boolean>,
    ) {
        for (ext in listOf("txt", "ansi")) {
            val file = "$name.$ext"
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file is terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertFalse("$file question starts Ask", prompt.question.startsWith("Ask"))
            assertEquals("$file question", question, prompt.question)
            assertEquals("$file selected", "1", prompt.selected)
            val shown = shownChoices(prompt.choices)
            val expected = options + typed
            assertEquals("$file labels", expected.map { it.label }, shown.map { it.label })
            assertEquals("$file descriptions", expected.map { it.description }, shown.map { it.description })
            assertNull("$file typed description", shown.last().description)
            val shownTabs = prompt.shownParts().tabs
            assertEquals("$file tabs", tabs, shownTabs.map { it.title })
            assertEquals("$file current", current, shownTabs.single { it.current }.title)
            assertEquals("$file done", done, shownTabs.map { it.done })
        }
    }

    @Test fun lowercaseAndNarrowAsksParseAsCards() {
        assertTrue(claudeAskFooter("↑/↓ to navigate · enter to select · esc to cancel"))
        assertTrue(claudeAskFooter("↑/↓ to navigate · ←/→ to switch · enter to select · esc to cancel"))
        assertTrue(claudeAskFooter("Enter to select · Esc to cancel"))
        assertTrue(claudeAskFooter("←/→ to switch · Enter to select · Esc to cancel"))
        assertTrue(claudeAskFooter("enter to select · esc to cancel"))
        assertEquals(2, claudeAskFooterSpan(listOf("enter to select · esc to", "cancel"), 0))
        for (name in listOf(
            "claude-2.1.339-ask1-q1-52",
            "claude-2.1.341-ask1-q1-133",
            "claude-2.1.341-bg-ask1-q1-133",
            "claude-2.1.341-bg-ask1-q1-52",
        )) {
            assertAsk(name, tasksQuestion, tasks, typedElse, listOf("Tasks"), "Tasks", listOf(false))
        }
        for (name in listOf("claude-2.1.339-ask2-q1-52", "claude-2.1.341-bg-ask2-q1-134")) {
            assertAsk(name, protectQuestion, protect, typedElse, askTabs, "Protect", listOf(false, false, false))
        }
        assertAsk(
            "claude-2.1.341-bg-ask2-q2-134",
            rulesQuestion,
            rules,
            typedElse,
            askTabs,
            "Rules files",
            listOf(true, false, false),
        )
    }

    @Test fun wideAsksStayAnswerable() {
        for (name in listOf("claude-2.1.337-ask1-q1-133", "claude-2.1.337-bg-ask1-q1-133")) {
            assertAsk(name, tasksQuestion, tasks, typedDot, listOf("Tasks"), "Tasks", listOf(false))
        }
        for (name in listOf("claude-2.1.339-ask1-q1-133", "claude-2.1.339-ask1-q1-72")) {
            assertAsk(name, tasksQuestion, tasks, typedElse, listOf("Tasks"), "Tasks", listOf(false))
        }
        for (name in listOf("claude-2.1.339-ask2-q1-134")) {
            assertAsk(name, protectQuestion, protect, typedElse, askTabs, "Protect", listOf(false, false, false))
        }
        assertAsk(
            "claude-2.1.339-ask2-q2-134",
            rulesQuestion,
            rules,
            typedElse,
            askTabs,
            "Rules files",
            listOf(true, false, false),
        )
    }

    /**
     * 2.2.19 (the user, 2026-12-17: the Submit answers step "didn't render ... I wanted everything"): the plain review
     * step is now an answerable card with each question's answer, no longer a Terminal-only review.
     */
    @Test fun submitScreenIsAnAnswerableReviewCard() {
        for (ext in listOf("txt", "ansi")) {
            val file = "claude-2.1.339-ask2-submit-134.$ext"
            val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
            assertFalse("$file terminalReview", prompt.terminalReview)
            assertTrue("$file claudeAsk", prompt.claudeAsk)
            assertEquals("$file choices", listOf("Submit answers", "Cancel"), prompt.choices.map { it.label })
            assertEquals("$file answers", listOf("Protect: Policy only (Recommended)", "Rules files: Lead tap required (Recommended)"),
                prompt.shownParts().details.map { it.replace(Regex("""\s+"""), " ") }.take(2))
        }
    }

    @Test fun copilotFooterAndProseAreNotClaudeAskFooters() {
        assertFalse(claudeAskFooter("enter to confirm · esc to cancel"))
        assertFalse(claudeAskFooter("1–3 to select · ↑/↓ to navigate · enter to confirm · esc to cancel"))
        assertFalse(claudeAskFooter("The notes are ready. Press esc to cancel"))
        assertFalse(claudeAskFooter("Enter to submit · Esc to cancel"))
        assertFalse(claudeAskFooter("Press Enter to submit · to navigate · Esc to cancel"))
    }

    @Test fun plainProceedPromptIsNotMarkedAsClaudeAsk() {
        for (footer in listOf("Enter to select · Esc to cancel", "enter to select · esc to cancel")) {
            val s = " Do you want to proceed?\n ❯ 1. Yes\n   2. No\n $footer"
            val plain = checkNotNull(detectPrompt(s, true))
            val claude = checkNotNull(detectPrompt(s, true, "claude", "2.1.325"))
            assertFalse("plain Yes/No permission prompt ($footer) must not set claudeAsk", claude.claudeAsk)
            assertEquals(plain, claude)
        }
    }

    @Test fun boxedPermissionAndOldAskAbovePermissionStayPlain() {
        val boxed = listOf(
            "──────────────────────────────────────────────────",
            "│ Bash command: git status",
            "│ Rule Bash(git:*) says to ask.",
            " Do you want to proceed?",
            " ❯ 1. Yes",
            "   2. No",
            " Enter to select · Esc to cancel",
        ).joinToString("\n")
        val boxedPrompt = checkNotNull(detectPrompt(boxed, true, "claude"))
        assertFalse("boxed plain permission prompt must not set claudeAsk", boxedPrompt.claudeAsk)

        val oldAskAbove = listOf(
            "  3. Chat about this",
            "──────────────────────────────────────────────────",
            " Bash command",
            " Do you want to proceed?",
            " ❯ 1. Yes",
            "   2. No",
            " Enter to select · Esc to cancel",
        ).joinToString("\n")
        val permPrompt = checkNotNull(detectPrompt(oldAskAbove, true, "claude"))
        assertFalse("old Ask above a new permission prompt must not set claudeAsk", permPrompt.claudeAsk)
    }

    @Test fun realNarrowPermissionCaptureWithoutAskCueStaysPlain() {
        val capture = checkNotNull(javaClass.getResource("/claudecorpus/perm-bash/t1-60x21.visible.txt"))
            .readText()
        val withSelectFooter = capture.replace("Esc to cancel · Tab to amend", "Enter to select · Esc to cancel")
        for (screen in listOf(capture, withSelectFooter)) {
            val claude = checkNotNull(detectPrompt(screen, true, "claude"))
            assertFalse("real narrow permission capture must not set claudeAsk", claude.claudeAsk)
            assertEquals(listOf("Yes", "No"), claude.choices.map { it.label })
        }
    }

    @Test fun typeSomethingRowIsTappableAndNavigableOnAllClaudeAskCaptures() {
        for (name in listOf(
            "claude-2.1.337-ask1-q1-133",
            "claude-2.1.339-ask1-q1-52",
            "claude-2.1.339-ask2-q1-52",
            "claude-2.1.341-ask1-q1-133",
            "claude-2.1.341-bg-ask1-q1-52",
            "claude-2.1.341-bg-ask2-q1-134",
            "claude-2.1.341-bg-ask2-q2-134",
        )) {
            for (ext in listOf("txt", "ansi")) {
                val file = "$name.$ext"
                val prompt = checkNotNull(detectPrompt(raw(file), blocked = true, agent = "claude")) { "$file: null" }
                val typed = shownChoices(prompt.choices).last()
                assertNull("$file typed row must not be blocked", cardChoiceBlockedReason(prompt, typed))
                assertTrue("$file typed row must open the chat answer field", isCardTypedRow(prompt, typed))
                assertTrue("$file typed row must be reachable with arrow keys",
                    moveKeys(prompt, typed)?.isNotEmpty() == true)
            }
        }
    }

    @Test fun expectedInventoryRetainsClaudeAskRowsAlongsideMergedBaseRows() {
        val tsv = checkNotNull(javaClass.getResource("/inventory-2215/expected.tsv")?.readText())
        assertTrue("claude-ask inventory rows must remain after base merge",
            tsv.contains("captures/hd2217/claude-ask/claude-2.1.341-bg-ask1-q1-52\tCARD\t"))
        assertTrue("merged base inventory rows must remain after conflict resolution",
            tsv.contains("captures/hd2217-freehand/fixture-trust\tCARD\t"))
    }
}
