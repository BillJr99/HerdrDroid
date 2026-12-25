package com.billmongan.herdrdroid.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.5 (hd235-usage): an agent with no figure says why in one plain line, never a bare "no usage". */
class UnreadReasonTest {
    @Test fun freeRouteSaysItsTokensAreNotRead() {
        assertTrue(unreadReason("pi").contains("free route"))
        assertTrue(unreadReason("freehand").contains("free route"))
    }

    @Test fun unknownAgentSaysNoSource() {
        assertTrue(unreadReason("junie").contains("No usage source"))
    }

    @Test fun anAgentWithAReportSaysTheServerHasNone() {
        assertTrue(unreadReason("claude").contains("no saved quota report"))
    }
}