package com.billmongan.herdrdroid.hermes

import com.billmongan.herdrdroid.herdr.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 2.2.17 (hd2217-pr48, L1): the gateway 'starting' rollup pins a pane to WORKING only for the
 * open chat's own non-null session id, never for another session's abandoned queue.
 */
class HermesStartingRollup2217Test {
    @Test fun startingOnAnotherSessionDoesNotMarkOpenPaneWorking() {
        val states = listOf(HermesLiveState(sessionKey = "other-key", status = "starting", id = "other-session"))
        assertNull(hermesLiveRollupStatus(states, openSessionId = "open-session"))
        assertNull(hermesLiveRollupStatus(states, openSessionId = null))
    }

    @Test fun startingWithNullIdDoesNotMatchNullOpenSession() {
        val states = listOf(HermesLiveState(sessionKey = "anon", status = "starting", id = null))
        assertNull(hermesLiveRollupStatus(states, openSessionId = null))
        assertNull(hermesLiveRollupStatus(states, openSessionId = "open-session"))
    }

    @Test fun startingOnOpenSessionMarksPaneWorking() {
        val states = listOf(HermesLiveState(sessionKey = "open-key", status = "starting", id = "open-session"))
        assertEquals(Status.WORKING, hermesLiveRollupStatus(states, openSessionId = "open-session"))
    }

    @Test fun waitingTakesPriorityAndWorkingOrStreamingStayGlobal() {
        val waitingAndStarting = listOf(
            HermesLiveState(sessionKey = "k1", status = "starting", id = "open-session"),
            HermesLiveState(sessionKey = "k2", status = "waiting", id = "other-session"),
        )
        assertEquals(Status.NEEDS_YOU, hermesLiveRollupStatus(waitingAndStarting, openSessionId = "open-session"))

        val workingOther = listOf(HermesLiveState(sessionKey = "k3", status = "working", id = "other-session"))
        assertEquals(Status.WORKING, hermesLiveRollupStatus(workingOther, openSessionId = "open-session"))

        val streamingOther = listOf(HermesLiveState(sessionKey = "k4", status = "streaming", id = "other-session"))
        assertEquals(Status.WORKING, hermesLiveRollupStatus(streamingOther, openSessionId = null))
    }
}
