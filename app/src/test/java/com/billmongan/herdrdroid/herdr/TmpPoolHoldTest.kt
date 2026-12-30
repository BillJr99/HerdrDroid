package com.billmongan.herdrdroid.herdr

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic contract tests for TmpModelPool hold, exclusion and duplicate rules. */
internal class TmpPoolHoldTest {
    private val now = Instant.parse("2027-01-01T00:00:00Z")
    private fun agent(name: String, modelFlag: Boolean? = true, unknown: Boolean = false) =
        TmpAgent(name, modelFlag, null, unknown)
    private fun pane(agent: String?, tab: String, hold: PaneQuotaHold? = null) = Pane(
        id = "w:$tab", tabId = "t-$tab", workspaceId = "w", agent = agent,
        status = Status.IDLE, title = "", cwd = "/fixture", tabLabel = tab, quotaHold = hold,
    )

    @Test fun numberSuffixedAgentsShareQuotaGroup() {
        assertEquals(setOf("codex"), heldQuotaGroups(listOf(
            pane("codex-tmp1", "codex-tmp1", PaneQuotaHold(null, now.minusSeconds(1))),
        ), now))
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("codex-2", "gpt-5"), TmpModelCandidate("pi", "free")),
            listOf(agent("codex-2"), agent("pi")), setOf("codex"),
        )
        assertEquals(TmpModelCandidate("pi", "free"), pick?.candidate)
    }

    @Test fun activeExpiredFutureAndNoneHoldsHaveExpectedResults() {
        val active = PaneQuotaHold(null, now.minusSeconds(1))
        val expired = PaneQuotaHold(now.minusSeconds(1), now.minusSeconds(60))
        val future = PaneQuotaHold(null, now.plusSeconds(1))
        val none = PaneQuotaHold(null, now.minusSeconds(1), none = true)
        assertTrue(active.active(now))
        assertFalse(expired.active(now))
        assertFalse(future.active(now))
        assertFalse(none.active(now))
        assertEquals(setOf("codex"), heldQuotaGroups(listOf(
            pane("codex", "a", active), pane("claude", "b", expired),
            pane("grok", "c", future), pane("kiro", "d", none),
        ), now))
    }

    @Test fun probeAndIndependentAntigravityGroupsDoNotHoldCandidates() {
        val groups = heldQuotaGroups(listOf(
            pane("agy", "agy", PaneQuotaHold(null, now.minusSeconds(1))),
            pane("antigravity", "antigravity", PaneQuotaHold(null, now.minusSeconds(1))),
            pane("codex", "probe-1", PaneQuotaHold(null, now.minusSeconds(1))),
        ), now)
        assertEquals(emptySet<String>(), groups)
    }

    @Test fun excludedUnknownAndUnapprovedAgentsStayExcluded() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("copilot", "x"), TmpModelCandidate("gone", "x"), TmpModelCandidate("pi", "free")),
            listOf(agent("copilot"), agent("gone", unknown = true), agent("pi")), emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "free"), pick?.candidate)
        assertEquals(2, pick?.skipped?.size)
    }

    @Test fun modelFlagAndModelShapeAreRequiredOnlyForExplicitModels() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("omp", "bad model!"), TmpModelCandidate("omp", ""), TmpModelCandidate("pi", "ok")),
            listOf(agent("omp", modelFlag = false), agent("pi")), emptySet(),
        )
        assertEquals(TmpModelCandidate("omp", null), pick?.candidate)
    }

    @Test fun duplicateExactEntriesCollapseButDifferentModelsRemainDistinct() {
        val first = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "a"), TmpModelCandidate("pi", "a"), TmpModelCandidate("omp", "b")),
            listOf(agent("pi"), agent("omp")), emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "a"), first?.candidate)
        val second = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "bad!"), TmpModelCandidate("pi", "good"), TmpModelCandidate("omp", "b")),
            listOf(agent("pi"), agent("omp")), emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "good"), second?.candidate)
    }

    @Test fun emptyAndAllHeldPoolsReturnNull() {
        assertNull(pickTmpModelCandidate(emptyList(), listOf(agent("pi")), emptySet()))
        assertNull(pickTmpModelCandidate(listOf(TmpModelCandidate("codex", "x")), listOf(agent("codex")), setOf("codex")))
    }
}
