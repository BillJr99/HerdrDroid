package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Choice
import com.billmongan.herdrdroid.herdr.Prompt
import com.billmongan.herdrdroid.herdr.TypedFallback
import com.billmongan.herdrdroid.herdr.detectPrompt
import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.17 (card hd2217-question-free-text): tests for [TypedFallback], which offers an unbound
 * text plan only for harnesses with a proven raw-text-plus-Enter capture and never for permission
 * or structured-approval prompts.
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

    @Test fun claudeHasTypedFallback() {
        val p = card("claude", "20-reask-1")
        val text = TypedFallback.freeTextPlan("claude", p, "hello there")
        assertNotNull(text)
        assertEquals("hello there", text)
    }

    @Test fun claudeDisplayLabelResolvesToStableId() {
        val p = card("claude", "20-reask-1")
        assertEquals("hello", TypedFallback.freeTextPlan("Claude Code", p, "hello"))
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
        val p = card("claude", "20-reask-1")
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
