package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * bugs-f3d96feadb: the split Send button showed "Steer" or "Queue" while its accessible action said
 * "Send when ready". A visible override is now announced as itself; with none, the announcement
 * still names what the click does.
 */
class SplitSendLabel237Test {
    @Test fun aWorkingDraftAnnouncesItsOwnSteerLabel() {
        assertEquals("Steer" to "Steer", splitSendLabels(null, "Steer", working = true, hasText = true, steered = false))
        assertEquals("Queue" to "Queue", splitSendLabels(null, "Queue", working = true, hasText = true, steered = true))
    }

    @Test fun anIdleDraftOrBlankBoxFallsBackToSend() {
        assertEquals("Send" to "Send immediately", splitSendLabels(null, "Steer", working = false, hasText = true, steered = false))
        assertEquals("Send" to "Send immediately", splitSendLabels(null, "Steer", working = true, hasText = false, steered = false))
    }

    @Test fun noOverrideStillAnnouncesTheTwoPlainActions() {
        assertEquals("Send" to "Send when ready", splitSendLabels(null, null, working = true, hasText = true, steered = true))
        assertEquals("Send" to "Send immediately", splitSendLabels(null, null, working = true, hasText = true, steered = false))
    }

    @Test fun anExplicitLabelWins() {
        assertEquals("Execute" to "Execute", splitSendLabels("Execute", "Steer", working = true, hasText = true, steered = false))
    }
}
