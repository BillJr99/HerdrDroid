package com.billmongan.herdrdroid.herdr

import java.time.Instant
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.22: a Claude row shows the account figure only when something proves it is the whole account's.
 * The per-pane payload the server returns carries one tab's percentage, so parsing and decorating it
 * never makes it an account quota for a report-only agent; only the saved quota report does.
 */
class ClaudeQuotaRows2222Test {
    private val now = Instant.now()

    private fun pane(agent: String, id: String = "p1", reading: PaneQuotaReading? = null) =
        Pane(id, "tab-$id", "w1", agent, Status.NEEDS_YOU, "", "/fixture/$id",
            tabLabel = agent, scrollOffset = 0, terminalId = "t-$id").copy(quotaReading = reading)

    @Test fun anAccountLevelReadingStillShowsOnAReportOnlyRow() {
        val usage = QuotaReading(now.toEpochMilli(), listOf(QuotaItem("Weekly limit", 55.0, null)))
        assertEquals(55.0, shownPaneQuota(usage, pane("claude"))!!.usedPercent, 0.0)
    }

    @Test fun aParsedPerPanePayloadIsNotAnAccountFigureForAReportOnlyRow() {
        val readings = parsePaneQuotas("""{"p1":{"used_percent":88.0,"observed_at":"$now"}}""", now)
        assertEquals(88.0, readings["p1"]!!.usedPercent, 0.0)
        assertNull("a per-pane percentage is not account proof", shownPaneQuota(null, pane("claude", reading = readings["p1"])))
    }

    @Test fun aContextPercentageNeverBecomesAnAccountQuota() {
        val contextLike = PaneQuotaReading(88.0, now)
        assertNull(shownPaneQuota(null, pane("claude", reading = contextLike)))
    }

    @Test fun decorateSharesThePayloadAcrossVariantsWithoutProvingAccountOrigin() {
        val conn = Any()
        val payload = """{"p1":{"used_percent":42.0,"observed_at":"$now"},"p2":{"used_percent":42.0,"observed_at":"$now"}}"""
        val source = PaneQuotaSource(currentConnection = { conn }, read = { _, _ -> 0 to payload.toByteArray() })
        val panes = listOf(pane("claude", "p1"), pane("claude-code", "p2"))
        val decorated = runBlocking { source.decorate(panes, "quota-cmd", conn) { panes } }
        assertEquals("both variants share the same figure", decorated[0].quotaReading, decorated[1].quotaReading)
        assertNull("the shared per-pane figure is still not an account quota", shownPaneQuota(null, decorated[0]))
        assertNull(shownPaneQuota(null, decorated[1]))
    }

    @Test fun temporaryAndRenamedClaudeLabelsShareOneAccountKey() {
        assertEquals("claude", QuotaProfiles.key("claude"))
        assertEquals("claude", QuotaProfiles.key("claude-code"))
        assertEquals("claude", QuotaProfiles.key("claudecode"))
        assertEquals("claude", QuotaProfiles.key("Claude_Code"))
        assertEquals("claude", QuotaProfiles.key("claude-tmp2"))
    }

    @Test fun theNewestReadingOfAnAccountServesEveryPaneOfThatAccount() {
        val rows = listOf(
            pane("claude", "a", PaneQuotaReading(10.0, now.minusSeconds(60))),
            pane("claude-code", "b", PaneQuotaReading(70.0, now)),
        )
        val shared = accountReadings(rows.associateWith { it.quotaReading })
        val figure = shared[QuotaProfiles.key("claude")]
        assertNotNull(figure)
        assertEquals(70.0, figure!!.usedPercent, 0.0)
    }

    @Test fun anExplicitHoldOnOneClaudeVariantCoversTheOthersOnTheServer() {
        val held = PaneQuotaHold(null, now)
        val rows = shareAgentHolds(
            listOf(pane("claude", "a").copy(quotaHold = held), pane("claude-code", "b")),
        )
        assertNotNull(rows.first { it.id == "b" }.quotaHold)
        assertEquals(held, rows.first { it.id == "b" }.quotaHold)
    }

    @Test fun aStaleAccountReadingIsNotReachableAsAFallback() {
        val stale = QuotaReading(now.toEpochMilli(), listOf(QuotaItem("Weekly limit", 55.0, null)))
            .current(now.plusSeconds(3 * 86_400).toEpochMilli())
        assertNull("the age gate drops a stale reading before any fallback", stale)
    }

    @Test fun anAliasDoesNotInventAGroupOrASecondAccount() {
        assertFalse("claude-code is an ungrouped Claude account", QuotaProfiles.forAgent("claude-code")!!.groupedModels)
        assertEquals("claude-tmp2 is the claude profile", "claude", QuotaProfiles.forAgent("claude-tmp2")!!.agents.first())
        // 2.2.32: a numbered pane is the same agent; any other suffix is still not guessed into one.
        assertEquals("claude", QuotaProfiles.forAgent("claude-7")!!.agents.first())
        assertNull("an arbitrary suffix is not guessed into an agent", QuotaProfiles.forAgent("claude-other"))
    }

    @Test fun anotherAccountsReadingNeverBecomesThisAccountsFigure() {
        val codex = pane("codex", "x", PaneQuotaReading(99.0, now))
        val claude = pane("claude", "y", PaneQuotaReading(20.0, now))
        val shared = accountReadings(listOf(codex, claude).associateWith { it.quotaReading })
        assertEquals(20.0, shared[QuotaProfiles.key("claude")]!!.usedPercent, 0.0)
        assertEquals(99.0, shared[QuotaProfiles.key("codex")]!!.usedPercent, 0.0)
    }

    @Test fun aGroupedClaudeReadingKeepsItsAccountFigureWithoutAKnownModel() {
        val reading = QuotaReading(now.toEpochMilli(), listOf(
            QuotaItem("Gemini weekly", 20.0, null, "gemini-shared"),
            QuotaItem("Claude and GPT weekly", 80.0, null, "claude-gpt-shared"),
        ))
        // The plan is the roomiest group's fullest window, here Gemini at 20%.
        assertEquals(20.0, shownPaneQuota(reading, pane("claude"), null)!!.usedPercent, 0.0)
        assertEquals(20.0, shownPaneQuota(reading, pane("claude"), "longcat/LongCat-2.5")!!.usedPercent, 0.0)
    }

    @Test fun aGroupedProviderWithAnUnknownModelStillShowsNothing() {
        val reading = QuotaReading(now.toEpochMilli(), listOf(
            QuotaItem("Gemini weekly", 20.0, null, "gemini-shared"),
            QuotaItem("Claude and GPT weekly", 80.0, null, "claude-gpt-shared"),
        ))
        assertNull(shownPaneQuota(reading, pane("agy"), null))
        assertNull(shownPaneQuota(reading, pane("agy"), "longcat/LongCat-2.5"))
    }

    @Test fun theHoldAndTheFigureUseTheSameFallbackWindow() {
        val reading = QuotaReading(now.toEpochMilli(), listOf(
            QuotaItem("Gemini weekly", 96.0, null, "gemini-shared"),
            QuotaItem("Claude and GPT weekly", 97.0, null, "claude-gpt-shared"),
        ))
        val figure = shownPaneQuota(reading, pane("claude"), null)
        assertNotNull(figure)
        assertEquals(96.0, figure!!.usedPercent, 0.0)
        assertNotNull(quotaHeldLabel(reading, ZonedDateTime.now(), null, null))
    }
}
