package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S5 preparatory slice (pane-features-PLAN 3.4, decision 5): the pure eligibility model for the
 * "finished, close it?" offer. Fake clock only; no watcher wiring, notification, send or UI here.
 * Eligibility needs WORKING seen (or 20 s aged) and then DONE or IDLE sustained for 10 s;
 * unverified, stale, and post-offer samples never qualify or re-emit.
 */
class TmpOfferWatcherTest {
    @Test fun workingThenDoneForTenSecondsOffersOnce() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.WORKING, 1_000))
        assertFalse(w.observe(Status.DONE, 2_000))
        assertFalse(w.observe(Status.DONE, 11_999))
        assertTrue(w.observe(Status.DONE, 12_000))
        assertTrue(w.get())
        // A duplicate delivery after the offer re-emits nothing.
        assertFalse(w.observe(Status.DONE, 13_000))
        assertTrue(w.get())
    }

    @Test fun neverWorkingQualifiesByAgeAloneAfterTwentySeconds() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.IDLE, 0))
        assertFalse(w.observe(Status.IDLE, 19_999))
        // Aged past 20 s with only 1 ms of dwell: not yet, the done dwell still has to run.
        assertFalse(w.observe(Status.IDLE, 20_000))
        assertFalse(w.observe(Status.IDLE, 29_999))
        assertTrue(w.observe(Status.IDLE, 30_000))
    }

    @Test fun idleBeforeWorkingDoesNotCountTowardTheDwell() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.IDLE, 0))
        assertFalse(w.observe(Status.IDLE, 15_000)) // aged, but the dwell clock restarted below
        assertFalse(w.observe(Status.WORKING, 15_500))
        assertFalse(w.observe(Status.DONE, 16_000))
        assertFalse(w.observe(Status.DONE, 25_999))
        assertTrue(w.observe(Status.DONE, 26_000))
    }

    @Test fun workingAgainRestartsTheDwell() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.WORKING, 0))
        assertFalse(w.observe(Status.DONE, 1_000))
        assertFalse(w.observe(Status.WORKING, 5_000)) // busy again: the 10 s dwell restarts
        assertFalse(w.observe(Status.DONE, 6_000))
        assertFalse(w.observe(Status.DONE, 15_999))
        assertTrue(w.observe(Status.DONE, 16_000))
    }

    @Test fun unverifiedSamplesNeverQualify() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.WORKING, 0))
        assertFalse(w.observe(null, 1_000)) // vanished or unreadable
        assertFalse(w.observe(Status.UNKNOWN, 2_000))
        assertFalse(w.observe(Status.NEEDS_YOU, 3_000))
        assertFalse(w.observe(Status.DONE, 4_000))
        assertFalse(w.observe(Status.DONE, 13_999))
        assertTrue(w.observe(Status.DONE, 14_000))
    }

    @Test fun anUnverifiedSampleBreaksTheContinuousDwell() {
        // DONE/IDLE must sit continuously: an interruption restarts the 10 s clock, and a stale
        // sample (older than the last sighting) is ignored rather than breaking anything.
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.WORKING, 0))
        assertFalse(w.observe(Status.DONE, 1_000))
        assertFalse(w.observe(Status.UNKNOWN, 5_000)) // breaks the run
        assertFalse(w.observe(Status.DONE, 6_000))
        assertFalse(w.observe(Status.DONE, 15_999))
        assertTrue(w.observe(Status.DONE, 16_000))

        val n = TmpOfferWatcher(0)
        assertFalse(n.observe(Status.WORKING, 0))
        assertFalse(n.observe(Status.DONE, 1_000))
        assertFalse(n.observe(null, 2_000)) // a vanished pane breaks it too
        assertFalse(n.observe(Status.IDLE, 3_000))
        assertFalse(n.observe(Status.IDLE, 12_999))
        assertTrue(n.observe(Status.IDLE, 13_000))
    }

    @Test fun staleOrOutOfOrderSamplesAreIgnoredWholesale() {
        val w = TmpOfferWatcher(10_000)
        assertFalse(w.observe(Status.WORKING, 11_000))
        assertFalse(w.observe(Status.DONE, 12_000))
        // Older than the last sighting: ignored, so it cannot complete or erase the dwell.
        assertFalse(w.observe(Status.WORKING, 11_500))
        assertFalse(w.observe(Status.DONE, 21_999))
        assertTrue(w.observe(Status.DONE, 22_000))
    }

    @Test fun keepDismissesForGood() {
        val w = TmpOfferWatcher(0)
        assertFalse(w.observe(Status.WORKING, 0))
        w.dismiss()
        assertFalse(w.observe(Status.DONE, 1_000))
        assertFalse(w.observe(Status.DONE, 60_000))
        assertFalse(w.get())
    }

    @Test fun aDismissedWatcherStaysDismissedThroughLaterWorking() {
        val w = TmpOfferWatcher(0)
        w.dismiss()
        assertFalse(w.observe(Status.WORKING, 1_000))
        assertFalse(w.observe(Status.DONE, 2_000))
        assertFalse(w.observe(Status.DONE, 100_000))
        assertFalse(w.get())
    }
}
