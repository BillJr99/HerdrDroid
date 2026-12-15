package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * S5 preparatory slice (pane-features-PLAN 3.4): the pure Ready-target eligibility check.
 * Fixture panes only; the caller owns the pinned fetch and the guarded delivery. Eligible
 * only for an exact Ready match in one fresh, complete snapshot on the pinned server.
 */
class TmpSendCoordinatorTest {
    private val server = "server-1"
    private val conn = Any()
    private val ready = TmpOpenState.Ready(label = "pi-tmp2", tab = "w2:t102", pane = "w2:p102")
    private val target = Pane(
        id = "w2:p102", tabId = "w2:t102", workspaceId = "w2", agent = "pi",
        status = Status.IDLE, title = "", cwd = "/fixture", tabLabel = "pi-tmp2",
        terminalId = "t102",
    )
    private val other = target.copy(id = "w2:p103", tabId = "w2:t103", terminalId = "t103")

    private fun snapshot(panes: List<Pane>, complete: Boolean = true) = PaneSnapshot(panes, complete)

    @Test fun exactReadyMatchInAFreshCompleteSnapshotIsEligible() {
        val found = tmpReadyTarget(ready, snapshot(listOf(other, target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn)
        assertSame(target, found)
        assertEquals("w2:p102", found?.id)
        assertEquals("w2:t102", found?.tabId)
    }

    @Test fun nonReadyStatesAreNeverEligible() {
        assertNull(tmpReadyTarget(null, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Idle, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Opening, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Unknown, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Unsupported, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Starting("pi-tmp2", "w2:t102", "w2:p102"), snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.AgentFailed("pi-tmp2", "w2:t102", "w2:p102"), snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(TmpOpenState.Refused("launch", "boom"), snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        // Found carries no pane ID: it can guide navigation but never this send.
        assertNull(tmpReadyTarget(TmpOpenState.Found("pi-tmp2", "w2:t102"), snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun incompleteOrMissingSnapshotIsNeverEligible() {
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target), complete = false), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, null, server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun wrongPinnedServerIsNeverEligible() {
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, "server-2", fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), "", "", fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, "", fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun missingWrongTabAndDuplicatePanesAreNeverEligible() {
        // Pane ID absent from the snapshot.
        assertNull(tmpReadyTarget(ready, snapshot(listOf(other)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(emptyList()), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        // Same pane ID, wrong tab: reused ID in another tab.
        val wrongTab = target.copy(tabId = "w2:t999")
        assertNull(tmpReadyTarget(ready, snapshot(listOf(wrongTab)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        // Duplicate pane IDs: ambiguous, never pick one.
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target, target.copy())), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target, target.copy(tabLabel = "other"))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun staleSnapshotIsNeverEligible() {
        // A cached snapshot from before the open is never fresh enough, even when complete.
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, server, fresh = false, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun replacedConnectionIsNeverEligible() {
        // Same server, different connection object: the read was not on the pinned connection.
        val replaced = Any()
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = replaced))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = null, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = null))
    }

    @Test fun blankReadyIdsAreNeverEligible() {
        val blankPane = TmpOpenState.Ready(label = "pi-tmp2", tab = "w2:t102", pane = "")
        assertNull(tmpReadyTarget(blankPane, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        val blankTab = TmpOpenState.Ready(label = "pi-tmp2", tab = "", pane = "w2:p102")
        assertNull(tmpReadyTarget(blankTab, snapshot(listOf(target)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        // Even a pane literally carrying blank IDs cannot match a blank Ready ID.
        val blankRow = target.copy(id = "", tabId = "")
        assertNull(tmpReadyTarget(blankPane, snapshot(listOf(blankRow)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun plainShellOrBlankAgentIsNeverEligible() {
        // The exact pane/tab with no live agent: a shell, or an agent that exited. Never a target.
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target.copy(agent = null))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target.copy(agent = ""))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        assertNull(tmpReadyTarget(ready, snapshot(listOf(target.copy(agent = "  "))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
    }

    @Test fun displayLabelNeverAuthorizes() {
        // A matching label with the wrong pane/tab IDs is still refused: only exact IDs count.
        val labelled = target.copy(id = "w2:p999", tabId = "w2:t999")
        assertNull(tmpReadyTarget(ready, snapshot(listOf(labelled)), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn))
        // And a blank or mismatched label on the exact IDs still passes: labels are display only.
        val unlabelled = tmpReadyTarget(ready, snapshot(listOf(target.copy(tabLabel = ""))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn)
        assertEquals("w2:p102", unlabelled?.id)
        assertEquals("", unlabelled?.tabLabel)
        assertEquals("w2:p102", tmpReadyTarget(ready, snapshot(listOf(target.copy(tabLabel = "claude"))), server, server, fresh = true, expectedConnection = conn, pinnedConnection = conn)?.id)
    }
}
