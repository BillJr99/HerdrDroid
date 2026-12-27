package com.billmongan.herdrdroid.ui

import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferPhase
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * races-f34012487d: the close dialog matched a session by server, tab and label only, so a reused
 * pane id in the same tab could be closed. The match now also pins the pane id the card recorded.
 */
class TmpOfferSessionMatch237Test {
    private fun session(paneId: String, tabId: String = "t1", label: String = "claude") = AppViewModel.Session(
        server = Server(id = "s1", name = "S", host = "h", port = 22, user = "u", herdrPath = "herdr"),
        pane = Pane(
            id = paneId, tabId = tabId, workspaceId = "w", agent = "claude",
            status = Status.IDLE, title = "t", cwd = "/", tabLabel = label,
        ),
        status = Status.IDLE, pinned = false, current = false,
    )

    private fun card(paneId: String?) = TmpOfferCard(
        serverId = "s1", tabId = "t1", label = "claude", paneId = paneId,
        originPaneId = null, sentAtWallMs = 0L, phase = TmpOfferPhase.OFFERED, instanceId = 1L,
    )

    @Test fun theRecordedPaneMatches() {
        assertTrue(tmpOfferSessionMatches(card("p1"), session("p1")))
    }

    @Test fun anotherPaneInTheSameTabDoesNotMatch() {
        assertFalse(tmpOfferSessionMatches(card("p1"), session("p2")))
    }

    @Test fun aCardWithNoRecordedPaneStillMatchesItsTabAndLabel() {
        assertTrue(tmpOfferSessionMatches(card(null), session("p2")))
    }

    @Test fun aDifferentTabOrLabelDoesNotMatch() {
        assertFalse(tmpOfferSessionMatches(card("p1"), session("p1", tabId = "t2")))
        assertFalse(tmpOfferSessionMatches(card("p1"), session("p1", label = "codex")))
    }
}
