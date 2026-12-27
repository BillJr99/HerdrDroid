package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * bugs-f3d96feadb: the split Send button showed "Steer" or "Queue" while its accessible action said
 * "Send when ready". The drawn label and the announced action now come from [splitSendLabel].
 */
class SplitSendLabel237Test {
    @Test fun aWorkingDraftAnnouncesItsOwnSteerLabel() {
        assertEquals("Steer", splitSendLabel(null, "Steer", working = true, hasText = true))
        assertEquals("Queue", splitSendLabel(null, "Queue", working = true, hasText = true))
    }

    @Test fun anIdleDraftOrBlankBoxAnnouncesSend() {
        assertEquals("Send", splitSendLabel(null, "Steer", working = false, hasText = true))
        assertEquals("Send", splitSendLabel(null, "Steer", working = true, hasText = false))
    }

    @Test fun anExplicitLabelWins() {
        assertEquals("Execute", splitSendLabel("Execute", "Steer", working = true, hasText = true))
    }
}
