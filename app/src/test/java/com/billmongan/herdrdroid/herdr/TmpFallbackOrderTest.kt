package com.billmongan.herdrdroid.herdr

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dispatch-recovery-1229: the opt-in fallback order for the New temporary pane sheet. The pool is
 * the probe's approved agents in probe order minus the chosen one; the pick is the shared picker,
 * reduced by the held targets so an explicit free-route hold (no quota group) is honored too.
 * Synthetic panes only; no host.
 */
class TmpFallbackOrderTest {
    private val now = Instant.now()

    private fun hold(until: Instant? = null, observed: Instant = now, none: Boolean = false) =
        PaneQuotaHold(until, observed, none)

    private fun pane(id: String, agent: String?, tabLabel: String, hold: PaneQuotaHold? = null) =
        Pane(id, "w2:t$id", "w2", agent, Status.IDLE, "", "/fixture", tabLabel = tabLabel, quotaHold = hold)

    private fun agent(name: String, modelFlag: Boolean? = null, defaultModel: String? = null, unknown: Boolean = false) =
        TmpAgent(name, modelFlag, defaultModel, unknown)

    @Test fun poolFollowsProbeOrderAndDropsTheChosenAgent() {
        val agents = listOf(agent("pi", true, "m1"), agent("codex", true, "m2"), agent("omp"))
        val pool = tmpFallbackPool(agents, "pi")
        assertEquals(listOf("codex", "omp"), pool.map { it.agent })
        assertEquals("m2", pool[0].model)
        assertNull(pool[1].model)
        assertEquals(listOf("pi", "codex", "omp"), tmpFallbackPool(agents, null).map { it.agent })
    }

    @Test fun chosenAgentIsDroppedByBaseName() {
        val agents = listOf(agent("pi"), agent("omp"))
        assertEquals(listOf("omp"), tmpFallbackPool(agents, "pi-tmp1").map { it.agent })
    }

    @Test fun modelIsOfferedOnlyWhenTheLauncherTakesOne() {
        val agents = listOf(agent("pi", modelFlag = false, defaultModel = "m1"), agent("codex", modelFlag = true, defaultModel = "m2"))
        val pool = tmpFallbackPool(agents, null)
        assertNull(pool[0].model)
        assertEquals("m2", pool[1].model)
    }

    @Test fun unknownAgentIsNeverOffered() {
        val agents = listOf(agent("pi"), agent("omp", unknown = true))
        assertEquals(listOf("pi"), tmpFallbackPool(agents, null).map { it.agent })
    }

    @Test fun explicitFreeRouteHoldBlocksTheHeldAgent() {
        val panes = listOf(pane("p1", "pi", "pi-tmp1", hold()))
        val held = tmpHeldTargets(panes, now)
        assertTrue("a hold on pi-tmp1 must hold candidate pi by name", "pi" in held)
        assertTrue(isTmpAgentHeld("pi", held))
        val agents = listOf(agent("pi"), agent("omp"))
        val pick = pickTmpFallback(tmpFallbackPool(agents, null), agents, heldQuotaGroups(panes, now), held)
        assertEquals("omp", pick?.candidate?.agent)
    }

    @Test fun groupHoldBlocksEveryCandidateInIt() {
        val panes = listOf(pane("p1", "codex-tmp1", "codex-tmp1", hold()))
        val held = tmpHeldTargets(panes, now)
        val groups = heldQuotaGroups(panes, now)
        assertTrue("codex-tmp1 holds the codex group", "codex" in groups)
        assertTrue(isTmpAgentHeld("codex", held))
        assertTrue(isTmpAgentHeld("codex-tmp2", held))
        val agents = listOf(agent("codex"), agent("pi"))
        val pick = pickTmpFallback(tmpFallbackPool(agents, null), agents, groups, held)
        assertEquals("pi", pick?.candidate?.agent)
    }

    @Test fun heldGroupCoversEveryAgentInIt() {
        val held = setOf("codex")
        assertTrue(isTmpAgentHeld("codex-tmp2", held))
        assertTrue(isTmpAgentHeld("codex", held))
        assertFalse(isTmpAgentHeld("pi", held))
        assertFalse(isTmpAgentHeld(null, held))
    }

    @Test fun probePaneHoldsAreIgnored() {
        val panes = listOf(pane("p1", "pi", "probe-1", hold()))
        assertTrue(tmpHeldTargets(panes, now).isEmpty())
        assertTrue(heldQuotaGroups(panes, now).isEmpty())
    }

    @Test fun inactiveHoldIsIgnored() {
        val expired = listOf(pane("p1", "pi", "pi-tmp1", hold(until = now.minusSeconds(10))))
        assertTrue(tmpHeldTargets(expired, now).isEmpty())
        val notYet = listOf(pane("p2", "pi", "pi-tmp2", hold(observed = now.plusSeconds(10))))
        assertTrue(tmpHeldTargets(notYet, now).isEmpty())
        val none = listOf(pane("p3", "pi", "pi-tmp3", hold(none = true)))
        assertTrue(tmpHeldTargets(none, now).isEmpty())
    }

    @Test fun noEligibleFallbackReturnsNull() {
        val panes = listOf(pane("p1", "pi", "pi-tmp1", hold()), pane("p2", "omp", "omp-tmp1", hold()))
        val held = tmpHeldTargets(panes, now)
        val agents = listOf(agent("pi"), agent("omp"))
        assertNull(pickTmpFallback(tmpFallbackPool(agents, "pi"), agents, heldQuotaGroups(panes, now), held))
    }

    @Test fun baseNameStripsTheNumberedTail() {
        assertEquals("pi", tmpAgentBase("pi-tmp1"))
        assertEquals("codex", tmpAgentBase("codex-3"))
        assertEquals("claude", tmpAgentBase("claude-tmp2"))
        assertEquals("claude", tmpAgentBase("Claude"))
        assertEquals("", tmpAgentBase(null))
        assertEquals("", tmpAgentBase("  "))
    }
}
