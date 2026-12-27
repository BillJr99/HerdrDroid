package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.questions.recommendedChoice
import com.billmongan.herdrdroid.quota.parseQuotaReport
import com.billmongan.herdrdroid.ui.paneQuotaLabel
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.3.8 (hd238-agy-5h-quota): Antigravity's saved report now carries 4 windows across two groups
 * (gemini-shared and claude-gpt-shared, each 18000 s and 604800 s). Proves the parsed report, pane badge,
 * per-group hold text, and Google AI Pro limit menu card.
 */
class AgyFiveHourQuota238Test {
    private val ny = ZoneId.of("America/New_York")
    private val nowZdt = ZonedDateTime.of(2026, 12, 27, 10, 15, 0, 0, ny)
    private val now = nowZdt.toInstant()
    private val gemini5hReset = ZonedDateTime.of(2026, 12, 27, 10, 55, 0, 0, ny).toInstant()
    private val geminiWeekReset = ZonedDateTime.of(2026, 12, 31, 2, 31, 3, 0, ZoneId.of("UTC")).toInstant()
    private val claude5hReset = ZonedDateTime.of(2026, 12, 27, 15, 19, 21, 0, ny).toInstant()
    private val claudeWeekReset = ZonedDateTime.of(2027, 1, 3, 15, 19, 21, 0, ZoneId.of("UTC")).toInstant()
    private val agyPane = Pane("w2:p7", "w2:t4", "w2", "agy", Status.IDLE, "agy", "/fixture")

    private fun reportJson(
        observedAt: Instant = Instant.now().minusSeconds(60),
        geminiWeek: Double = 49.5,
        gemini5h: Double = 100.0,
        claudeWeek: Double = 50.0,
        claude5h: Double = 12.0,
        g5Reset: Instant = gemini5hReset,
        gWReset: Instant = geminiWeekReset,
        c5Reset: Instant = claude5hReset,
        cWReset: Instant = claudeWeekReset,
    ): String {
        val obs = observedAt.epochSecond
        return """{"observed_at":$obs,"providers":{"gemini":{"observed_at":$obs,"source":"agy-usage-cli","windows":[
            {"scope":"gemini-shared","duration_seconds":604800,"used_percent":$geminiWeek,"reset_at":${gWReset.epochSecond},"reset_label":null},
            {"scope":"gemini-shared","duration_seconds":18000,"used_percent":$gemini5h,"reset_at":${g5Reset.epochSecond},"reset_label":null},
            {"scope":"claude-gpt-shared","duration_seconds":604800,"used_percent":$claudeWeek,"reset_at":${cWReset.epochSecond},"reset_label":null},
            {"scope":"claude-gpt-shared","duration_seconds":18000,"used_percent":$claude5h,"reset_at":${c5Reset.epochSecond},"reset_label":null}
        ]}}}"""
    }

    @Test fun savedReportParsesBothGroupsBothWindowsAndExactResets() {
        val report = parseQuotaReport(reportJson())
        val reading = report.readings.getValue("agy")
        assertEquals(
            listOf("Gemini weekly", "Gemini 5-hour", "Claude and GPT weekly", "Claude and GPT 5-hour"),
            reading.items.map { it.label },
        )
        assertEquals(
            listOf("gemini-shared", "gemini-shared", "claude-gpt-shared", "claude-gpt-shared"),
            reading.items.map { it.group },
        )
        assertEquals(listOf(604_800L, 18_000L, 604_800L, 18_000L), reading.items.map { it.durationSeconds })
        assertEquals(
            listOf(geminiWeekReset.toString(), gemini5hReset.toString(), claudeWeekReset.toString(), claude5hReset.toString()),
            reading.items.map { it.resets },
        )
        // Only Gemini 5-hour is full; Claude and GPT still has room so the provider hold stays false.
        val hold = report.holds.single()
        assertEquals("agy", hold.pane)
        assertEquals(50.0, hold.usedPercent, 0.0)
        assertFalse(hold.held)
    }

    @Test fun paneBadgeShowsActiveGroupFiveHourAndFallsBackAfterReset() {
        val reading = parseQuotaReport(reportJson(observedAt = now.minusSeconds(60))).readings.getValue("agy")
        val geminiBadge = shownPaneQuota(reading, agyPane, "Gemini Neon · high")!!
        assertEquals("Quota Gemini 5h 100%", paneQuotaLabel(geminiBadge, now))

        val claudeBadge = shownPaneQuota(reading, agyPane, "Claude Opus 5.5 · medium")!!
        assertEquals("Quota Claude/GPT week 50%", paneQuotaLabel(claudeBadge, now))

        // After Gemini 5-hour resets, the 5h window drops out and Gemini falls back to its weekly figure.
        val after5h = gemini5hReset.plusSeconds(60)
        val afterReading = reading.current(after5h.toEpochMilli())!!
        val geminiAfter = shownPaneQuota(afterReading, agyPane, "Gemini Neon · high")!!
        assertEquals("Quota Gemini week 49.5%", paneQuotaLabel(geminiAfter, after5h))

        // When Claude 5-hour fills above its weekly figure, Claude pane badge shows Claude/GPT 5h.
        val claudeHot = parseQuotaReport(reportJson(observedAt = now.minusSeconds(60), gemini5h = 20.0, claude5h = 98.0)).readings.getValue("agy")
        val claudeHotBadge = shownPaneQuota(claudeHot, agyPane, "Claude Opus 5.5 · medium")!!
        assertEquals("Quota Claude/GPT 5h 98%", paneQuotaLabel(claudeHotBadge, now))
    }

    @Test fun fullFiveHourWindowHoldsOnlyThatGroupUntilItsReset() {
        val reading = parseQuotaReport(reportJson(observedAt = now.minusSeconds(60))).readings.getValue("agy")

        // Before 10:55a: Gemini is held until 10:55a; Claude and GPT is NOT held.
        assertEquals("Held until 10:55a", quotaHeldLabel(reading, nowZdt, null, "Gemini Neon · high"))
        assertNull(quotaHeldLabel(reading, nowZdt, null, "Claude Opus 5.5 · medium"))
        assertEquals(
            "Gemini is full (100% used); Claude and GPT (50% used) has room.",
            quotaGroupNote(reading, "Gemini Neon · high"),
        )
        assertNull(quotaGroupNote(reading, "Claude Opus 5.5 · medium"))

        // At/after 10:55a: Gemini 5-hour hold lifts automatically.
        val afterGemini5h = ZonedDateTime.ofInstant(gemini5hReset.plusSeconds(1), ny)
        assertNull(quotaHeldLabel(reading, afterGemini5h, null, "Gemini Neon · high"))

        // If Gemini weekly is ALSO full (98%) when Gemini 5-hour resets, weekly hold still applies!
        val bothGemini = parseQuotaReport(reportJson(observedAt = now.minusSeconds(60), geminiWeek = 98.0, gemini5h = 100.0)).readings.getValue("agy")
        assertEquals("Held until 10:55a", quotaHeldLabel(bothGemini, nowZdt, null, "Gemini Neon · high"))
        assertEquals("Held until Wed 12/30", quotaHeldLabel(bothGemini, afterGemini5h, null, "Gemini Neon · high"))
        assertNull(quotaHeldLabel(bothGemini, afterGemini5h, null, "Claude Opus 5.5 · medium"))

        // Both groups full on 5-hour: each shows its own reset, and only Gemini clears after 10:55a.
        val bothFull = parseQuotaReport(reportJson(observedAt = now.minusSeconds(60), gemini5h = 100.0, claude5h = 100.0)).readings.getValue("agy")
        assertEquals("Held until 10:55a", quotaHeldLabel(bothFull, nowZdt, null, "Gemini Neon · high"))
        assertEquals("Held until 3:19p", quotaHeldLabel(bothFull, nowZdt, null, "Claude Opus 5.5 · medium"))
        assertNull(quotaHeldLabel(bothFull, afterGemini5h, null, "Gemini Neon · high"))
        assertEquals("Held until 3:19p", quotaHeldLabel(bothFull, afterGemini5h, null, "Claude Opus 5.5 · medium"))
    }

    private val rule = "─".repeat(80)

    private fun limitMenuScreen(headline: String, footer: String, selectedRow: Int = 1): String {
        fun row(n: Int, label: String) = (if (n == selectedRow) "❯ " else "  ") + "$n. $label"
        return listOf(
            rule,
            headline,
            row(1, "Upgrade"),
            row(2, "Add AI credits"),
            row(3, "Switch model"),
            row(4, "Not now"),
            rule,
            "? for shortcuts                                      $footer",
        ).joinToString("\n")
    }

    @Test fun googleAiProLimitMenuShowsGroupAndResetAndOnlySafeChoices() {
        val cases = listOf(
            Triple("You've reached your Google AI Pro quota limit. Resets 10:55 AM.", "Gemini Neon · high", "Gemini" to "10:55 AM"),
            Triple("You have reached your Google AI Pro quota limit. Resets 10:55", "Gemini Neon · high", "Gemini" to "10:55"),
            Triple("You've reached your Google AI Pro quota limit. Resets 3:19 PM.", "Claude Opus 5.5 · medium", "Claude and GPT" to "3:19 PM"),
        )
        for ((headline, footer, expected) in cases) {
            val screen = limitMenuScreen(headline, footer, selectedRow = 1)
            assertNotNull(headline, usageLimitScreen(screen))
            for (blocked in listOf(true, false)) {
                val p = detectPrompt(screen, blocked, "agy", null)
                assertNotNull("$headline blocked=$blocked", p)
                assertTrue(p!!.limitNotice)
                assertTrue("question names group ${expected.first}: ${p.question}", expected.first in p.question)
                assertTrue("question names reset ${expected.second}: ${p.question}", expected.second in p.question)
                assertEquals(listOf("Switch model", "Not now"), p.choices.map { it.label })
                assertTrue(p.choices.none { Regex("(?i)upgrade|credit|buy|purchase").containsMatchIn(it.label) })
                assertEquals(listOf("down", "down", "enter"), menuKeys(p, p.choices[0]))
                assertEquals(listOf("down", "down", "down", "enter"), menuKeys(p, p.choices[1]))
                assertNull(cardChoiceBlockedReason(p, p.choices[0]))
                assertNull(cardChoiceBlockedReason(p, p.choices[1]))
                assertNull(recommendedChoice(p))
                assertNull(cardPrimaryChoice(p))
            }
        }
    }

    @Test fun limitMenuCursorOnSwitchModelSendsEnterAndPurchaseRowsAreAlwaysBlocked() {
        val screen = limitMenuScreen("You have reached your Google AI Pro quota limit. Resets 10:55", "Gemini Neon · high", selectedRow = 3)
        val p = detectPrompt(screen, true, "agy", null)!!
        assertEquals(listOf("enter"), menuKeys(p, p.choices[0]))
        assertEquals(listOf("down", "enter"), menuKeys(p, p.choices[1]))

        // Even if any synthetic Prompt carries Upgrade or Add AI credits, cardChoiceBlockedReason blocks them.
        assertNotNull(cardChoiceBlockedReason(p, Choice("Upgrade", "1", false)))
        assertNotNull(cardChoiceBlockedReason(p, Choice("Add AI credits", "2", false)))

        // Stale limit menu above a later user prompt produces no card.
        val stale = screen + "\n❯ keep going\nWorking on tests...\n$rule\n❯\n$rule\n? for shortcuts   Gemini Neon · high\n"
        assertNull(detectPrompt(stale, false, "agy", null))
    }

    @Test fun ordinaryQuestionUpgradeOptionsAreNotBlockedH1() {
        val ask = Prompt(
            "What should we do first?",
            listOf(
                Choice("Upgrade the library", "1", false),
                Choice("Upgrade", "2", false),
                Choice("Keep current version", "3", false),
            ),
            selected = "1",
        )
        assertNull(cardChoiceBlockedReason(ask, ask.choices[0]))
        assertNull(cardChoiceBlockedReason(ask, ask.choices[1]))
        assertNull(cardChoiceBlockedReason(ask, ask.choices[2]))

        // On an actual limit notice, Upgrade and Add AI credits stay blocked while Switch model and Not now work.
        val notice = detectPrompt(
            limitMenuScreen("You've reached your Google AI Pro quota limit. Resets 10:55 AM.", "Gemini Neon · high"),
            true, "agy", null,
        )!!
        assertNotNull(cardChoiceBlockedReason(notice, Choice("Upgrade", "1", false)))
        assertNotNull(cardChoiceBlockedReason(notice, Choice("Add AI credits", "2", false)))
        assertNull(cardChoiceBlockedReason(notice, notice.choices[0]))
        assertNull(cardChoiceBlockedReason(notice, notice.choices[1]))
    }

    @Test fun staleOrQuotedLimitHeadlineDoesNotHideLaterWorkOrPermissionH2() {
        // 1. Headline left in scrollback after Not now / Switch model, followed by working text -> null.
        val afterDismiss = listOf(
            "You've reached your Google AI Pro quota limit. Resets 10:55 AM.",
            "Switched model to Claude Opus 5.5.",
            "● Running tests...",
            rule,
            ">",
            rule,
            "? for shortcuts                                     Claude Opus 5.5 · medium",
        ).joinToString("\n")
        assertNull(detectPrompt(afterDismiss, false, "agy", null))
        assertNull(detectPrompt(afterDismiss, true, "agy", null))
        assertNull(usageLimitScreen(afterDismiss))

        // 2. Headline in scrollback followed by a later permission dialog -> returns the permission prompt, not limit card.
        val laterPermission = listOf(
            "You've reached your Google AI Pro quota limit. Resets 10:55 AM.",
            "Allow running git status?",
            "❯ 1. Yes",
            "  2. No",
            rule,
            "? for shortcuts                                     Claude Opus 5.5 · medium",
        ).joinToString("\n")
        val perm = detectPrompt(laterPermission, true, "agy", null)
        assertNotNull(perm)
        assertFalse("must be the later permission prompt, not the old limit notice", perm!!.limitNotice)
        assertEquals(listOf("Yes", "No"), perm.choices.map { it.label })

        // 3. Quoted headline in an assistant answer -> null.
        val quoted = listOf(
            "● The old capture showed \"You've reached your Google AI Pro quota limit. Resets 10:55 AM.\" before reset.",
            rule,
            "❯",
            rule,
            "? for shortcuts                                          Gemini Neon · high",
        ).joinToString("\n")
        assertNull(detectPrompt(quoted, false, "agy", null))
        assertNull(usageLimitScreen(quoted))
    }

    @Test fun usageLimitScreenIgnoresFarApartWordsAndPrefixChoicesAreNotDrawnM1M2() {
        // M1: "5-hour" and "usage limit reached" far apart on different lines or unrelated prose must not match.
        val farApartLines = listOf(
            "The 5-hour quota window resets at noon.",
            "Checked build logs and tests.",
            "Note in docs: usage limit reached messages are tested elsewhere.",
            rule,
            "❯",
            rule,
            "? for shortcuts                                          Gemini Neon · high",
        ).joinToString("\n")
        assertNull(usageLimitScreen(farApartLines))

        val farApartSameLine = "● Discussed the 5-hour window behavior when a test mentions a usage limit reached string in fixtures."
        assertNull(usageLimitScreen(farApartSameLine))

        // Live 5-hour banner at bottom of screen still matches.
        val live5hBanner = listOf(
            rule,
            "5-hour third-party usage limit reached. Please try again later. Resets in 2h57m58s.",
            rule,
            "? for shortcuts                                     Claude Opus 5.5 · medium",
        ).joinToString("\n")
        assertNotNull(usageLimitScreen(live5hBanner))

        // M2: a row with extra words after "Switch model" is not accepted as a safe label (whole-label check shared).
        val prefixed = listOf(
            rule,
            "You've reached your Google AI Pro quota limit. Resets 10:55 AM.",
            "❯ 1. Upgrade",
            "  2. Add AI credits",
            "  3. Switch model and buy plan",
            "  4. Not now",
            rule,
            "? for shortcuts                                          Gemini Neon · high",
        ).joinToString("\n")
        val p = detectPrompt(prefixed, true, "agy", null)!!
        assertEquals(listOf("Not now"), p.choices.map { it.label })
        assertTrue(p.choices.all { cardChoiceBlockedReason(p, it) == null })
    }
}
