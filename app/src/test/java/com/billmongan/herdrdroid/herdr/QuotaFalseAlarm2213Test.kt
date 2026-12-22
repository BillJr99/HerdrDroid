package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.13: a red quota-error card on a Claude pane whose agent was fine. Its screen held a tool result that printed
 * another pane's cooldown record,
 * sanitized here (pane and wording kept, the rest generic):
 *   "  ⎿  {'worker': {'since': 1700000000, 'reason': 'quota or rate-limit error: │ 402│Not started. When the work is done"
 * The detector read "⎿" (Claude Code's gutter for every tool result) as an error mark, and then matched the bare "402"
 * (a line number in the quoted text) as HTTP 402. The prose around it ("a quota hold", "out of credits", "a 402 line
 * number") must never raise a card either; Claude Code's own error lines still must.
 */
class QuotaFalseAlarm2213Test {
    private fun screen(vararg rows: String) = (rows.toList() + listOf(
        "─".repeat(60), "❯ ", "─".repeat(60), "  ⏵⏵ auto mode on · 1 shell · ↓ to manage",
    )).joinToString("\n")

    private val trigger = "  ⎿  {'worker': {'since': 1700000000, 'reason': 'quota or rate-limit error: │ 402│Not started. When the work is done"

    @Test fun theToolResultThatRaisedTheRedCardIsNotAnError() {
        val s = screen("● Checking the hold:", "", trigger, "     this section must record the exact test counts", "")
        assertNull(detectAgentError(s))
        assertNull(agentErrorNotice(s, "claude", "Claude"))
    }

    @Test fun prosAboutQuotaAndCreditsIsNotAnError() {
        // Lines from the Claude pane that day (sanitized), as the assistant wrote them.
        val prose = screen(
            "● The worker pane is on a quota hold, so nothing was sent. Checking why:",
            "  - It was briefly held by a false quota alarm: a \"402\" line number on its screen looked like an HTTP 402 error.",
            "● The send failed: the worker is out of credits on the free tier until the reset.",
            "  Two new bugs: each has a card. The worker takes both first, on API credit.",
        )
        assertNull(detectAgentError(prose))
    }

    @Test fun toolResultsWithNumbersAreNotErrors() {
        for (row in listOf("  ⎿  Read 402 lines", "  ⎿  Wrote 429 lines to notes.md", "  ⎿  anthropic: room; openai: out of credits",
            "  ⎿  PANE_QUOTA: worker: quota hold; nothing sent", "  ⎿  Found 401 files"))
            assertNull(row, detectAgentError(screen("● Running a check", row)))
    }

    @Test fun claudeCodesOwnErrorLinesStillRaiseTheCard() {
        val rate = detectAgentError(screen(
            "  ⎿  API Error: 429 {\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"Rate limit exceeded\"}}"))!!
        assertTrue(rate, rate.contains("model rate-limited") && rate.contains("API error"))
        assertEquals("out of credits", detectAgentError(screen(
            "  ⎿  Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing to upgrade or purchase credits.")))
        assertEquals("usage limit reached", detectAgentError(screen(
            "  ⎿  Claude usage limit reached. Your limit will reset at 7pm (America/New_York).")))
        assertTrue(detectAgentError(screen("  ⎿  API Error: 402 Payment Required"))!!.contains("out of credits"))
        assertTrue(detectAgentError(screen("  ✗ Error: 402 billing_block: the provider refused the request"))!!.contains("out of credits"))
        assertTrue(detectAgentError("429 Too Many Requests")!!.contains("model rate-limited"))
        assertTrue(detectAgentError("  ✗ Error: Rate limited (429). Retry after 20 s.")!!.contains("model rate-limited"))
        assertTrue(detectAgentError(screen("  ⎿  API Error: 401 {\"type\":\"error\"} · Please run /login"))!!.contains("signed out or not allowed"))
        val notice = agentErrorNotice(screen("  ⎿  Claude usage limit reached. Your limit will reset at 7pm."), "claude", "Claude")
        assertEquals("Claude error", notice?.title)
    }

    // Round 2 (codex review): explicit protocol statuses still raise the card, even as a bare result row.
    @Test fun protocolStatusRowsStillRaiseTheCard() {
        for (row in listOf("  ⎿  HTTP 429", "  ⎿  HTTP/2 429", "  ⎿  HTTP/1.1 429 Too Many Requests", "HTTP/2 429", "  ⎿  status 429"))
            assertTrue(row, detectAgentError(screen("● Calling the API", row))?.contains("model rate-limited") == true)
        for (row in listOf("  ⎿  HTTP 402", "  ⎿  HTTP/2 402 Payment Required"))
            assertTrue(row, detectAgentError(screen("● Calling the API", row))?.contains("out of credits") == true)
    }

    @Test fun aBareNumberOrAStatusInsideASentenceIsNot() {
        for (row in listOf("  ⎿  429", "  ⎿  Upstream test expected status 429, got 200", "  ⎿  checked 402 HTTP routes"))
            assertNull(row, detectAgentError(screen("● Running the tests", row)))
    }

    // 2.2.13 (the user, 2026-12-03): his own typed "out of credits" raised a red card.
    @Test fun yourOwnMessageAboutCreditsIsNotAnError() {
        for (user in listOf("> Openai says out of credits for api", "› Openai says out of credits for api", "❯ Openai says out of credits for api")) {
            val s = screen(user, "", "● Understood, checking the balance.")
            assertNull(user, detectAgentError(s))
            assertNull(user, agentErrorNotice(s, "claude", "Claude"))
        }
    }

    @Test fun yourWrappedMessageIsNotAnErrorOnItsSecondRow() {
        // The user turn wraps; the second row opens with "out of credits" and used to match the error lead.
        for (mark in listOf(">", "›", "❯")) {
            val s = screen("$mark Openai says that the api key for the account I gave me is", "  out of credits for api", "", "● On it.")
            assertNull(mark, detectAgentError(s))
            assertNull(mark, agentErrorNotice(s, "claude", "Claude"))
        }
    }

    @Test fun aRealErrorAfterYourMessageStillRaisesTheCard() {
        val s = screen("> Openai says out of credits for api", "  please check", "  ⎿  API Error: 402 {\"error\":{\"message\":\"Your credit balance is too low\"}}")
        assertTrue(detectAgentError(s).orEmpty(), detectAgentError(s)?.contains("out of credits") == true)
        val b = screen("> hello", "", "Out of credits", "")
        assertNotNull(detectAgentError(b))
        val c = screen("> hello", "● Trying", "  HTTP 429 Too Many Requests")
        assertNotNull(detectAgentError(c))
    }

    @Test fun aBannerRightAfterAShortUserLineStillRaisesTheCard() {
        for (banner in listOf("  HTTP 429 Too Many Requests", "  402 Payment Required", "  Out of credits")) {
            assertNotNull(banner, detectAgentError(screen("> hello", banner)))
            assertNotNull(banner, detectAgentError(screen("> hello", "", banner)))
        }
    }

    // Round 3 (codex BLOCK be4a1364): a near-width user row must not mask a later indented quota error.
    private val nearWidthUser = "> " + "a".repeat(56)

    @Test fun nearWidthUserRowDoesNotMaskABannerAcrossABlankRow() {
        for (banner in listOf("  HTTP 429 Too Many Requests", "  402 Payment Required", "  Out of credits"))
            assertNotNull(banner, detectAgentError(screen(nearWidthUser, "", banner)))
    }

    @Test fun nearWidthUserRowDoesNotMaskAnAdjacentBanner() {
        for (banner in listOf("  HTTP 429 Too Many Requests", "  402 Payment Required", "  Out of credits"))
            assertNotNull(banner, detectAgentError(screen(nearWidthUser, banner)))
    }

    @Test fun aBlankRowEndsYourWrappedText() {
        val s = screen("> Openai says that the api key for the account I gave me is", "", "  out of credits for api", "")
        assertNotNull(detectAgentError(s))
    }
}
