package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text; card hd2217-safe-answers): tests for [TypedFallback].
 * Free text goes only into a prompt's own typed-answer row (answered per-harness in
 * `AppViewModel.answerTyped`); an unbound raw-text-plus-Enter send on a choice prompt is refused
 * for every harness. A zero-choice prompt keeps the ordinary composer path.
 */
class TypedFallbackTest {

    private fun screen(h: String, n: String) =
        checkNotNull(javaClass.getResource("/captures/hd2215/$h/$n.txt")) { "$h/$n" }.readText().trimEnd()

    private fun card(h: String, n: String): Prompt =
        checkNotNull(detectPrompt(screen(h, n), blocked = true, agent = h)) { "$h/$n did not parse" }

    private fun plainPrompt() = Prompt(
        question = "Which one?",
        choices = listOf(Choice("Yes", "1", pressEnter = false), Choice("No", "2", pressEnter = false)),
    )

    @Test fun claudeChoicePromptHasNoUnboundFallback() {
        // 2.2.17 safe-answers: free text into a dialog is refused on choice prompts.
        val p = card("claude", "20-reask-1")
        assertNull(TypedFallback.freeTextPlan("claude", p, "hello there"))
        assertNull(TypedFallback.freeTextPlan("Claude Code", p, "hello"))
    }

    @Test fun zeroChoicePromptKeepsTheComposerPath() {
        val p = Prompt(question = "Type your answer", choices = emptyList())
        assertEquals("hello there", TypedFallback.freeTextPlan("claude", p, "hello there"))
        assertEquals("hello there", TypedFallback.freeTextPlan("codex", p, "hello there"))
    }

    @Test fun unprovenHarnessesStayDisabledForUnboundFallback() {
        val p = plainPrompt()
        for (agent in listOf("codex", "grok", "copilot", "omp", "Oh My Pi", "opencode", "agy", "Antigravity")) {
            assertNull("unproven harness $agent must stay disabled for raw text+Enter fallback", TypedFallback.freeTextPlan(agent, p, "custom answer"))
        }
    }

    @Test fun hermesReturnsNullForTypedFallback() {
        val p = card("hermes", "20-approval-try")
        assertNull(TypedFallback.freeTextPlan("hermes", p, "any text"))
    }

    @Test fun unknownAgentReturnsNullForTypedFallback() {
        val p = card("claude", "20-reask-1")
        assertNull(TypedFallback.freeTextPlan("unknown", p, "any text"))
    }

    @Test fun textWithSpacesQuotesAndNewlinesIsSentAsOneAnswer() {
        // 2.2.17 safe-answers: on a zero-choice prompt the composer path carries the text as one
        // answer, spaces, quotes and newlines included; a choice prompt never takes it.
        val p = Prompt(question = "Type your answer", choices = emptyList())
        val text = "Hello \"world\"\nwith newlines"
        val result = TypedFallback.freeTextPlan("claude", p, text)
        assertNotNull(result)
        assertEquals(text, result)
    }

    @Test fun ompApprovalHasNoTypedFallback() {
        val p = Prompt("Allow the tool?", listOf(Choice("Allow once", "1", pressEnter = false), Choice("Deny", "2", pressEnter = false)), ompApproval = true)
        assertNull(TypedFallback.freeTextPlan("omp", p, "no thanks"))
    }

    @Test fun openCodePermissionHasNoTypedFallback() {
        val p = Prompt("Allow the tool?", listOf(Choice("Allow once", "1", pressEnter = false), Choice("Reject", "2", pressEnter = false)), openCodePermission = true)
        assertNull(TypedFallback.freeTextPlan("opencode", p, "no thanks"))
        assertNull(TypedFallback.freeTextPlan("claude", p, "no thanks"))
    }
}
