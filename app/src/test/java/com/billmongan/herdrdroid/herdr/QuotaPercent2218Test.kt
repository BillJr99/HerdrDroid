package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.2.18 (the user, 2026-12-15): the server list shows the agent's highest *real* usage window, never a
 * session or context figure. Quota is per account; a per-pane context gauge or "Current session"
 * would make two panes of the same account disagree.
 *
 * The labels below are the real ones each agent draws (from [QuotaTest], [NewAgentsTest] and
 * [MuseQuotaTest]), so a parser that yields a session or context row for one of them is caught.
 */
class QuotaPercent2218Test {
    private fun planPercent(r: QuotaReading?): Int? = r?.plan?.usedPercent?.toInt()

    private fun reading(vararg items: Pair<String, Double>) =
        QuotaReading(at = 0L, items = items.map { QuotaItem(it.first, it.second, null) })

    @Test fun claudeShowsTheHighestRealWindowNotTheSession() {
        // The user's case: a session at 92% and a weekly all-models at 70% showed 92 on one pane.
        val r = reading(
            "Current session" to 92.0,
            "Current week (all models)" to 70.0,
            "Current week (Sonnet only)" to 40.0,
        )
        assertEquals(70, planPercent(r))
        // Two panes on one account read the same account quota: the same reading gives the same number.
        assertEquals(planPercent(r), planPercent(reading("Current week (all models)" to 70.0)))
    }

    @Test fun codexShowsTheWeeklyLimitNotTheContextWindow() {
        // Codex's /status rows, with its context gauge, which is not a limit.
        val r = reading("Weekly limit" to 31.0, "Context window" to 95.0)
        assertEquals(31, planPercent(r))
        assertEquals(31, planPercent(reading("Weekly limit" to 31.0)))
    }

    @Test fun antigravityShowsTheHighestGroupWindow() {
        val r = reading(
            "Claude and GPT Models · Weekly Limit Remaining" to 20.0,
            "Claude and GPT Models · Five Hour Limit Remaining" to 8.03,
            "Gemini 4 Neon · Weekly Limit Remaining" to 31.21,
            "Gemini 4 Argon Weekly Limit" to 100.0,
        )
        assertEquals(100, planPercent(r))
    }

    @Test fun museShowsTheHighestOfWindowAndWeekly() {
        val r = reading("Muse window" to 1.0, "Muse weekly" to 31.0)
        assertEquals(31, planPercent(r))
    }

    @Test fun grokShowsItsWeeklyLimit() {
        // Grok's /usage dialog holds one window, the weekly limit; the credits balance it prints
        // beside it is a dollar figure with no percent, so it never becomes a quota item.
        assertEquals(44, planPercent(reading("Weekly limit (SuperGrok)" to 44.0)))
    }

    @Test fun kiroShowsItsCreditsAndNeverTheSessionSpend() {
        // Kiro's panel: "This session" is the spend so far, "Credits" is the plan.
        val r = reading("This session" to 90.0, "Credits (0.06 of 50 covered in plan)" to 0.1)
        assertEquals(0, planPercent(r))
        assertEquals(0, planPercent(reading("Credits (0.06 of 50 covered in plan)" to 0.1)))
    }

    @Test fun vibeShowsItsFooterUsageAndNeverTheContextGauge() {
        // Vibe's footer holds two gauges: the plan's usage, then the pane's context, whose label is
        // a token gauge ("9.26k/202k"), never a percent. Only the usage row is quota.
        val r = reading("Vibe usage" to 7.0, "ctx 9.26k/202k" to 9.26)
        assertEquals(7, planPercent(r))
        assertEquals(7, planPercent(reading("Vibe usage" to 7.0)))
    }

    @Test fun copilotShowsItsPlanRow() {
        assertEquals(0, planPercent(reading("Plan" to 0.0)))
    }

    @Test fun aContextOnlyReadingShowsNothingRatherThanTheContextPercent() {
        // No real window at all: the reading is not shown rather than inventing a percent.
        assertNull(planPercent(reading("Context window" to 92.0)))
        assertNull(planPercent(reading("Current context" to 25.0)))
        assertNull(planPercent(null))
        assertNull(planPercent(QuotaReading(at = 0L, items = emptyList())))
    }

    @Test fun tightestStillIncludesASessionRow() {
        // tightest keeps every window, session included; the list percent and the Held badge use plan only.
        val r = reading("Current session" to 96.0, "Current week (all models)" to 70.0)
        assertEquals(96.0, r.tightest!!.usedPercent, 0.01)
        assertEquals(70, planPercent(r))
    }

    @Test fun theHoldBadgeNeverFiresOnAContextOrTokenGaugeRow() {
        // A context figure is not quota, so it cannot hold a pane (agy review M1).
        val r = reading("Context window" to 97.0, "ctx 9.26k/202k" to 96.0, "Current week (all models)" to 30.0)
        assertEquals(30.0, r.tightest!!.usedPercent, 0.01)
        assertNull(quotaHeldLabel(reading("Context window" to 97.0), java.time.ZonedDateTime.now()))
    }

    @Test fun claudeUsageScreenWithAHighContextGaugeParsesToTheQuotaOnly() {
        // Parser level (agy review H2): the screen carries a context gauge at 92% beside the real windows.
        val screen = """
            Status   Config   Usage
            Context window  92% used  (184k/200k)
            Current week (all models)
            [██████████████      ] 70% used
            Resets Dec 18, 2:59am (UTC)
        """.trimIndent()
        val items = parseQuota(screen)
        assertEquals(listOf("Current week (all models)"), items.map { it.label })
        assertEquals(70, planPercent(QuotaReading(0L, items)))
    }

    @Test fun codexStatusScreenParsesToTheWeeklyLimitOnly() {
        val screen = """
  Weekly limit:        [██████░░░░░░░░░░░░░░] 31% used (resets 6:04 AM on 18 Nov)
  Context window:      [███████████████████░] 95% used (240K used / 258K)
"""
        assertEquals(31, planPercent(QuotaReading(0L, parseQuota(screen))))
    }

    @Test fun aRealQuotaLabelThatMentionsContextIsKept() {
        // A quota window is not a context gauge just because its label has the word (omp review M1).
        val r = reading("Context-aware weekly limit" to 64.0, "Context window" to 97.0)
        assertEquals(64, planPercent(r))
        assertEquals(64.0, r.tightest!!.usedPercent, 0.01)
        val screen = """
            Status   Config   Usage
            Context-aware weekly limit
            [██████████████      ] 64% used
            Resets Dec 18, 2:59am (UTC)
        """.trimIndent()
        assertEquals(listOf("Context-aware weekly limit"), parseQuota(screen).map { it.label })
    }

    @Test fun theParserAndTheReadingAgreeOnWhatIsAGauge() {
        // One shared predicate: whatever the reading drops, the parser drops (omp review L1).
        for (label in listOf("Context window", "Current context", "ctx 9.26k/202k", "Window: 240K used / 258K")) {
            assertNull(label, planPercent(reading(label to 90.0)))
        }
    }

    @Test fun aCodexTokenFigureWithUsedInItIsAGaugeNotAQuota() {
        assertNull(planPercent(reading("Window: 240K used / 258K" to 93.0)))
        assertNull(quotaHeldLabel(reading("Window: 240K used / 258K" to 97.0), java.time.ZonedDateTime.now()))
    }

    @Test fun theHeldBadgeTakesItsResetFromTheSameWindowAsItsPercent() {
        // A gauge with a reset text and a higher percent must not lend its reset to the real window.
        val now = java.time.ZonedDateTime.now()
        val r = QuotaReading(0L, listOf(
            QuotaItem("Context window", 99.0, "resets Dec 1"),
            QuotaItem("Weekly limit", 96.0, null),
        ))
        assertEquals("Held", quotaHeldLabel(r, now))
    }

    @Test fun theHeldBadgeIgnoresASessionRowLikeTheListPercent() {
        // The held badge and the list percent read the same window (omp review M3): a session row
        // at 97% beside a weekly at 70% is neither shown as 97 nor held.
        val r = reading("Current session" to 97.0, "Current week (all models)" to 70.0)
        assertNull(quotaHeldLabel(r, java.time.ZonedDateTime.now()))
        assertEquals(70, planPercent(r))
    }

    @Test fun aSectionHeadingBeforeTheSessionRowDoesNotMakeItCount() {
        // Codex M1: the parser prefixes the heading ("Usage · Current session"); the session row is still dropped.
        val items = parseQuota("USAGE\nCurrent session 96% used\nCurrent week 70% used")
        val r = QuotaReading(0L, items)
        assertEquals(70, planPercent(r))
        assertNull(quotaHeldLabel(r, java.time.ZonedDateTime.now()))
    }

    @Test fun aRealWindowWhoseNameEndsInSessionStillCounts() {
        // omp tmp6 M2: only the exact session labels (and the parser's "Heading · " form) are dropped.
        assertEquals(88, planPercent(reading("Weekly current session" to 88.0, "Current session" to 95.0)))
        assertEquals(88, planPercent(reading("Daily this session" to 88.0, "This session" to 95.0)))
    }

    @Test fun aRealPlanLabelThatMentionsSessionStillCounts() {
        assertEquals(88, planPercent(reading("Session pass weekly limit" to 88.0, "Current session" to 95.0)))
    }

    @Test fun aProviderPrefixedSessionLabelIsKeptOnPurpose() {
        // omp tmp3: ompUsage prefixes the provider, and no omp window is known to be called "current session";
        // a wider rule would drop real windows such as "Weekly current session", so this one is accepted as counted.
        assertEquals(96, planPercent(reading("anthropic Current session" to 96.0, "anthropic Weekly" to 70.0)))
    }

    /** 2.2.33 (the user, 2026-12-23): the plan has a 5-hour limit; Claude calls it "Current session" and says when it resets. */
    private val fiveHour = """
   Current session
   ███████████████████████████████████████████████▌   96% used
   Resets 12:19pm (America/New_York)

   Current week (all models)
   ▌                                                  1% used
   Resets Dec 24, 2:59am (America/New_York)
"""

    @Test fun claudesSessionRowWithAResetIsTheFiveHourLimit() {
        val now = java.time.ZonedDateTime.of(2026, 12, 23, 8, 30, 0, 0, java.time.ZoneId.systemDefault())
        val r = QuotaReading(now.toInstant().toEpochMilli(), parseQuota(fiveHour))
        assertEquals(96, planPercent(r))
        assertEquals("5h", quotaWindowName(r.plan!!.label))
        assertTrue(quotaHeldLabel(r, now)!!.contains("12:19"))
    }

    @Test fun theFiveHourLimitIsGoneAfterItsResetAndTheWeekStays() {
        val seen = java.time.ZonedDateTime.of(2026, 12, 23, 8, 30, 0, 0, java.time.ZoneId.systemDefault())
        val r = QuotaReading(seen.toInstant().toEpochMilli(), parseQuota(fiveHour))
        assertEquals(1, planPercent(r.current(seen.plusHours(8).toInstant().toEpochMilli())))
    }

    @Test fun aFullWeekStillWinsOverTheFiveHourLimit() {
        val r = QuotaReading(0L, listOf(QuotaItem("Current session", 20.0, "12:19pm"), QuotaItem("Current week (all models)", 60.0, "Dec 24, 2:59am")))
        assertEquals(60, planPercent(r))
        assertEquals("week", quotaWindowName(r.plan!!.label))
    }

    @Test fun anotherAgentsThisSessionRowNeverCounts() {
        val r = QuotaReading(0L, listOf(QuotaItem("This session", 95.0, "12:19pm"), QuotaItem("Weekly", 30.0, null)))
        assertEquals(30, planPercent(r))
    }
}
