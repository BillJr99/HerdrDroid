package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Test

/** 2.2.17: a Draft flag is dropped when its pane's status changes, so a submit cannot leave a stale Draft. */
class DraftClearsOnSubmitTest {
    @Test fun a_submit_clears_the_draft_and_done_keeps_it_clear() {
        val prev = setOf("p1", "p2")
        val idle = mapOf("p1" to Status.IDLE, "p2" to Status.IDLE)
        val working = mapOf("p1" to Status.WORKING, "p2" to Status.IDLE)
        assertEquals(setOf("p2"), draftsAfterPaneUpdate(prev, idle, working))
        val done = mapOf("p1" to Status.DONE, "p2" to Status.IDLE)
        assertEquals(setOf("p2"), draftsAfterPaneUpdate(prev, idle, done))
    }

    @Test fun an_idle_pane_with_no_status_change_keeps_its_draft() {
        val prev = setOf("p1")
        val idle = mapOf("p1" to Status.IDLE)
        assertEquals(prev, draftsAfterPaneUpdate(prev, idle, idle))
    }

    @Test fun a_working_pane_is_never_a_stale_draft() {
        val prev = setOf("p1")
        val working = mapOf("p1" to Status.WORKING)
        assertEquals(emptySet<String>(), draftsAfterPaneUpdate(prev, working, working))
    }
}
