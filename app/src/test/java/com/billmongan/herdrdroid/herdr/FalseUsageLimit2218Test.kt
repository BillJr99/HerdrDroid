package com.billmongan.herdrdroid.herdr

import org.junit.Assert.*
import org.junit.Test

/**
 * 2.2.18 (the user, 2026-12-16: "Sometimes a false usage-limit card appears; please fix it in 2.2.18."). Two screens read
 * from live panes that day, sanitized:
 *  - OpenCode's reply quoted the card's own summary at the start of a wrapped row:
 *    `"usage limit reached" is what the user likely sees as the false usage-limit card.` The opening quote passed the
 *    "up to three marks before the error" allowance, so the row read as an agent's own "Usage limit reached" error and
 *    raised the red error card ("usage limit reached"), and the row after it was carried in as part of the error.
 *  - A relayed message, shown in the user's box on the Claude and OpenCode panes, named the matcher
 *    "usageLimitScreen 0% left". The bare "0% left" made [usageLimitScreen] call the pane out of usage, so notices
 *    skipped it. A real "0% left" always follows a usage window's name ("5h: 0% left", "Weekly limit: [...] 0% left").
 */
class FalseUsageLimit2218Test {
    private fun opencode(vararg rows: String) = (listOf("     I checked the detector.") + rows.toList() + listOf(
        "", "     Build · llmproxy LongCat · 3h 20m · 92.3 tok/s", "",
        "  ┃", "  ┃  ", "  ┃", "  ┃  Build  LongCat-2.5 llmproxy", "  ╹▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀▀",
    )).joinToString("\n")

    @Test fun aQuotedSummaryOpeningARowIsNotTheAgentsError() {
        val s = opencode(
            "     - The chat error card (AgentErrorNotice, 2.2.0) is a card you acknowledge and clear; summary",
            "       \"usage limit reached\" is what Bill likely sees as the false usage-limit card.",
            "     - The background grep for \"false usage|usage limit card|usage-limit card\" over",
            "       outputs and active returned nothing.",
        )
        assertNull(detectAgentError(s))
        assertNull(agentErrorNotice(s, "opencode", "OpenCode"))
        for (q in listOf("'Usage limit reached' is the card's summary.", "“Quota exceeded” is Gemini's wording.",
            "`Rate limited` shows when llmproxy throttles.", "\"Error: usage limit\" was the old text."))
            assertNull(q, detectAgentError(opencode("     $q")))
    }

    @Test fun aRelayedMessageNamingZeroPercentLeftIsNotOutOfUsage() {
        val claude = listOf(
            "❯ [FROM:opencode] Bill relay: Sometimes a false usage-limit card appears; please fix it. Context: opencode located",
            "  candidate patterns (AGENT_ERRORS usage-limit regex, ERROR_LEAD, AGENT_OWN_ERROR,",
            "  usageLimitScreen 0% left); no root cause pinned yet.",
            "  ⎿  20 skills available", "", "─".repeat(60), "❯ ", "─".repeat(60),
        ).joinToString("\n")
        assertNull(usageLimitScreen(claude))
        val box = listOf("     The message I sent:", "",
            "     │ patterns (AGENT_ERRORS usage-limit regex, ERROR_LEAD, AGENT_OWN_ERROR,",
            "     │ usageLimitScreen 0% left); no root cause pinned yet.", "",
            "     Build · llmproxy LongCat · 3h 20m · 92.3 tok/s").joinToString("\n")
        assertNull(usageLimitScreen(box))
    }

    @Test fun realLimitNoticesStillCount() {
        for (s in listOf(
            "⚠ Usage exhausted (last reported) · 5h: 0% left · resets 12:59 PM · as of 12:16 PM · /usage",
            "  5h: 0% left · resets",
            "  Weekly limit:        [                    ] 0% left (resets 6:04 AM on 18 Nov)",
            "  5h limit:            [                    ] 0% left (resets 1:00 PM)",
            "  Gemini Week 0% left · Gemini 5h 0% left",
            "  Weekly limit left: 0% · Grok 4.7 (high) · auto-review",
            "  This turn stopped because your usage limit was reached.",
        )) assertNotNull(s, usageLimitScreen(s))
        assertNull(usageLimitScreen("  Weekly limit:        [████████████████████] 100% left (resets 6:04 AM on 18 Nov)"))
        assertNull(usageLimitScreen("  Gemini Week 98% left · Gemini 5h 10% left"))

        assertEquals("usage limit reached", detectAgentError("  ⎿  Claude usage limit reached. Your limit will reset at 7pm."))
        assertEquals("usage limit reached", detectAgentError("Usage limit reached. Try again at 5pm."))
        assertEquals("usage limit reached", detectAgentError("  ✗ Error: usage limit reached for this model"))
        assertEquals("usage limit reached", detectAgentError("■ You've hit your usage limit. Upgrade to Pro or try again at 3:00 PM."))
        assertTrue(detectAgentError("● Quota exceeded for model gemini; retry later")!!.contains("usage limit reached"))
    }

    @Test fun aQuotedHttpErrorOpeningARowIsNotTheAgentsError() {
        for (q in listOf(
            "\"HTTP 429 Too Many Requests\" is what the log said.",
            "'status 503' was the response.",
            "`HTTP 502 Bad Gateway` was returned.",
        )) assertNull(q, detectAgentError(opencode("     $q")))
    }

    @Test fun aProseRateLimitWithZeroPercentLeftIsNotOutOfUsage() {
        assertNull(usageLimitScreen("  the rate limit: 0% left in the relay"))
        assertNull(usageLimitScreen("  a limit 0% left mention"))
    }

    @Test fun aMarkedRowQuotingAProtocolStatusIsNotTheAgentsError() {
        for (q in listOf(
            "✗ \"HTTP 429\" was the log line.",
            "✗ 'Error: 429' is the wording.",
            "✗ \"status 429\" was the reply.",
            "✗ \"HTTP 402\" was the log line.",
            "✗ \"HTTP 401\" was the reply.",
        )) assertNull(q, detectAgentError("$q\n"))
    }
}
