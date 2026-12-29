package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** dispatch-recovery-1229: explicit ordered backup model pools and group-aware holds, no host. */
internal class TmpModelPoolTest {
    private val now: Instant = Instant.now()

    private fun agent(name: String, modelFlag: Boolean? = true, defaultModel: String? = null) =
        TmpAgent(name = name, modelFlag = modelFlag, defaultModel = defaultModel)

    private fun pane(agent: String?, tabLabel: String, hold: PaneQuotaHold? = null) = Pane(
        id = "w:$tabLabel",
        tabId = "w:t-$tabLabel",
        workspaceId = "w",
        agent = agent,
        status = Status.IDLE,
        title = "",
        cwd = "/fixture",
        tabLabel = tabLabel,
        quotaHold = hold,
    )

    @Test
    fun explicitOrderPicksTheFirstEligibleCandidate() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "llmproxy/flagship__free"), TmpModelCandidate("omp", "x")),
            listOf(agent("pi"), agent("omp")),
            emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "llmproxy/flagship__free"), pick?.candidate)
        assertTrue(pick!!.skipped.isEmpty())
    }

    @Test
    fun heldGroupSkipsEveryCandidateInTheSameGroup() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("codex", "gpt-5"), TmpModelCandidate("claude", "opus"), TmpModelCandidate("pi", "p")),
            listOf(agent("codex"), agent("claude"), agent("pi")),
            setOf("codex"),
        )
        assertEquals(TmpModelCandidate("claude", "opus"), pick?.candidate)
        assertEquals(listOf(TmpModelCandidate("codex", "gpt-5")), pick!!.skipped)
    }

    @Test
    fun unapprovedExcludedAndUnknownCandidatesAreSkipped() {
        val pick = pickTmpModelCandidate(
            listOf(
                TmpModelCandidate("copilot", "x"),
                TmpModelCandidate("junie", "y"),
                TmpModelCandidate("gone", null),
                TmpModelCandidate("omp", "z"),
            ),
            listOf(
                agent("copilot"),
                agent("junie", modelFlag = false),
                TmpAgent("gone", null, null, unknown = true),
                agent("omp"),
            ),
            emptySet(),
        )
        // copilot is excluded even though this probe reported it; junie takes no launch model here;
        // the unknown agent's flags read null and are never guessed; omp is the first eligible line.
        assertEquals(TmpModelCandidate("omp", "z"), pick?.candidate)
        assertEquals(3, pick!!.skipped.size)
    }

    @Test
    fun aModelNeedsTheLaunchFlagAndTheLauncherShape() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("omp", "no flag"), TmpModelCandidate("pi", "bad model!"), TmpModelCandidate("pi", "ok-model")),
            listOf(agent("omp", modelFlag = false), agent("pi")),
            emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "ok-model"), pick?.candidate)
        assertEquals(2, pick!!.skipped.size)
    }

    @Test
    fun aBlankModelUsesTheLauncherDefault() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "   ")),
            listOf(agent("pi")),
            emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", null), pick?.candidate)
    }

    @Test
    fun duplicateEntriesCollapseToTheirFirstOccurrence() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "a"), TmpModelCandidate("pi", "a"), TmpModelCandidate("omp", "b")),
            listOf(agent("pi"), agent("omp")),
            emptySet(),
        )
        assertEquals(TmpModelCandidate("pi", "a"), pick?.candidate)
        assertTrue(pick!!.skipped.isEmpty())
    }

    @Test
    fun anEmptyPoolAndAnAllHeldPoolReturnNull() {
        assertNull(pickTmpModelCandidate(emptyList(), listOf(agent("pi")), emptySet()))
        assertNull(
            pickTmpModelCandidate(listOf(TmpModelCandidate("codex", "x")), listOf(agent("codex")), setOf("codex")),
        )
    }

    @Test
    fun aFreeRouteCandidateHasNoGroupSoNoHoldSkipsIt() {
        val pick = pickTmpModelCandidate(
            listOf(TmpModelCandidate("pi", "x")),
            listOf(agent("pi")),
            setOf("codex", "claude"),
        )
        assertEquals(TmpModelCandidate("pi", "x"), pick?.candidate)
    }

    @Test
    fun heldQuotaGroupsShareNumberSuffixesAndIgnoreProbesAntigravityAndInactiveHolds() {
        val groups = heldQuotaGroups(
            listOf(
                pane("codex-tmp1", "codex-tmp1", PaneQuotaHold(null, now.minusSeconds(30))),
                pane("claude", "claude", PaneQuotaHold(now.minusSeconds(1), now.minusSeconds(60))),
                pane("agy", "agy", PaneQuotaHold(null, now.minusSeconds(30))),
                pane("probe-1", "probe-1", PaneQuotaHold(null, now.minusSeconds(30))),
            ),
            now,
        )
        assertEquals(setOf("codex"), groups)
    }
}
