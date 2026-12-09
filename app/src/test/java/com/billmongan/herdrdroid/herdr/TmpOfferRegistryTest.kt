package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.store.TmpOpenedStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S5a unit tests for [TmpOfferRegistry]: multi-(server, tab) tracking over unchanged [TmpOfferWatcher],
 * one-shot offers across snapshots and restarts, permanent Keep, and verified complete reconciliation.
 */
class TmpOfferRegistryTest {
    private fun newBackedRegistry(): Pair<TmpOfferRegistry, () -> String?> {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        return TmpOfferRegistry(store) to { backing }
    }

    private fun sample(tabId: String, paneId: String, label: String, status: Status?) =
        TmpPaneSample(tabId = tabId, paneId = paneId, label = label, status = status)

    @Test fun tracksMultipleServersAndTabsIndependentlyAndFiresOneShotOffer() {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        val reg = TmpOfferRegistry(store)

        val cardA = reg.register("srv-a", "w2:t10", "pi-tmp1", paneId = "w2:p10", originPaneId = "p1", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        val cardB = reg.register("srv-b", "w2:t10", "omp-tmp1", paneId = "w2:p10", originPaneId = "p2", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        assertNotNull(cardA)
        assertNotNull(cardB)
        assertEquals(TmpOfferPhase.TRACKING, cardA!!.phase)
        assertEquals(TmpOfferPhase.TRACKING, cardB!!.phase)

        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "w2:p10", "pi-tmp1", Status.WORKING)), complete = true, nowMonoMs = 1_000L).isEmpty())
        assertTrue(reg.observeSnapshot("srv-b", listOf(sample("w2:t10", "w2:p10", "omp-tmp1", Status.IDLE)), complete = true, nowMonoMs = 1_000L).isEmpty())

        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "w2:p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 2_000L).isEmpty())
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "w2:p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 11_999L).isEmpty())

        val offers = reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "w2:p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 12_000L)
        assertEquals(1, offers.size)
        assertEquals(TmpTabKey("srv-a", "w2:t10"), offers.single().key)
        assertEquals(TmpOfferPhase.OFFERED, offers.single().phase)
        assertEquals(TmpOfferPhase.TRACKING, reg.cardFor(TmpTabKey("srv-b", "w2:t10"))?.phase)

        // Duplicate snapshots never re-emit.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "w2:p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 13_000L).isEmpty())
        assertTrue(store.load().single { it.serverId == "srv-a" }.offered)
    }

    @Test fun partialOrMissingSnapshotsBreakDwellWithoutErasingRegistration() {
        val (reg, _) = newBackedRegistry()
        val key = TmpTabKey("srv-a", "w2:t10")
        reg.register("srv-a", "w2:t10", "pi-tmp1", paneId = "p10", originPaneId = "p1", sentAtWallMs = 1_000L, nowMonoMs = 0L)

        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.WORKING)), complete = true, nowMonoMs = 1_000L)
        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 2_000L)

        // Partial snapshot breaks the DONE run without removing registration.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = false, nowMonoMs = 5_000L).isEmpty())
        assertNotNull(reg.cardFor(key))
        assertTrue(key in reg.trackedKeys("srv-a"))

        // Missing pane in a complete pane snapshot also breaks dwell without erasing registration.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 6_000L).isEmpty())
        assertTrue(reg.observeSnapshot("srv-a", emptyList(), complete = true, nowMonoMs = 8_000L).isEmpty())
        assertNotNull(reg.cardFor(key))
        assertTrue(key in reg.trackedKeys("srv-a"))

        // Restarted dwell must last a full 10s from 9_000L -> 19_000L.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 9_000L).isEmpty())
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 18_999L).isEmpty())
        val offered = reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 19_000L)
        assertEquals(1, offered.size)
    }

    @Test fun labelMismatchOrAmbiguousPanesAreTreatedAsUnverifiedWithoutErasing() {
        val (reg, _) = newBackedRegistry()
        val key = TmpTabKey("srv-a", "w2:t10")
        reg.register("srv-a", "w2:t10", "pi-tmp1", paneId = null, originPaneId = "p1", sentAtWallMs = 1_000L, nowMonoMs = 0L)

        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.WORKING)), complete = true, nowMonoMs = 1_000L)
        assertEquals("p10", reg.cardFor(key)?.paneId)
        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 2_000L)

        // Renamed/mismatched label breaks dwell and never triggers an offer.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "other-tmp2", Status.DONE)), complete = true, nowMonoMs = 15_000L).isEmpty())
        assertEquals(TmpOfferPhase.TRACKING, reg.cardFor(key)?.phase)

        // Duplicate entries for the same paneId also break dwell as unverified.
        assertTrue(reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 16_000L).isEmpty())
        assertTrue(reg.observeSnapshot(
            "srv-a",
            listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE), sample("w2:t10", "p10", "pi-tmp1", Status.DONE)),
            complete = true,
            nowMonoMs = 20_000L,
        ).isEmpty())
        assertNotNull(reg.cardFor(key))
    }

    @Test fun restartRestorePreservesKeepAndOneShotOfferedState() {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        val reg1 = TmpOfferRegistry(store)

        val offeredKey = TmpTabKey("srv-a", "w2:t1")
        val keptKey = TmpTabKey("srv-a", "w2:t2")
        reg1.register("srv-a", "w2:t1", "pi-tmp1", "p1", "p0", sentAtWallMs = 100_000L, nowMonoMs = 0L)
        reg1.register("srv-a", "w2:t2", "pi-tmp2", "p2", "p0", sentAtWallMs = 100_000L, nowMonoMs = 0L)

        // Make t1 offered and dismiss t2 ("Keep").
        reg1.observeSnapshot("srv-a", listOf(sample("w2:t1", "p1", "pi-tmp1", Status.WORKING), sample("w2:t2", "p2", "pi-tmp2", Status.WORKING)), complete = true, nowMonoMs = 1_000L)
        reg1.observeSnapshot("srv-a", listOf(sample("w2:t1", "p1", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 2_000L)
        assertEquals(1, reg1.observeSnapshot("srv-a", listOf(sample("w2:t1", "p1", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 12_000L).size)
        assertTrue(reg1.dismissKeep(keptKey))

        // Simulated process restart: fresh registry instance restored from the same store.
        val reg2 = TmpOfferRegistry(store)
        reg2.restore(nowMonoMs = 500L, nowWallMs = 115_000L)

        assertEquals(TmpOfferPhase.OFFERED, reg2.cardFor(offeredKey)?.phase)
        assertNull(reg2.cardFor(keptKey))
        assertTrue(reg2.isDismissed(keptKey))
        assertEquals(listOf(offeredKey), reg2.cardsFor("srv-a", "p0").map { it.key })

        // Subsequent WORKING -> DONE snapshots neither re-emit t1 nor resurrect t2.
        assertTrue(reg2.observeSnapshot(
            "srv-a",
            listOf(sample("w2:t1", "p1", "pi-tmp1", Status.DONE), sample("w2:t2", "p2", "pi-tmp2", Status.WORKING)),
            complete = true,
            nowMonoMs = 600L,
        ).isEmpty())
        assertTrue(reg2.observeSnapshot(
            "srv-a",
            listOf(sample("w2:t1", "p1", "pi-tmp1", Status.DONE), sample("w2:t2", "p2", "pi-tmp2", Status.DONE)),
            complete = true,
            nowMonoMs = 20_000L,
        ).isEmpty())
        assertTrue(reg2.isDismissed(keptKey))
    }

    @Test fun restartRestoreTranslatesElapsedWallAgeToMonotonicClock() {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        val reg1 = TmpOfferRegistry(store)
        val partialAgeKey = TmpTabKey("srv-a", "w2:t1")
        val fullAgeKey = TmpTabKey("srv-a", "w2:t2")
        val backwardClockKey = TmpTabKey("srv-a", "w2:t3")

        // sentAt: t1 15s old before restart (5s left to age), t2 25s old (already aged), t3 in future (clamped to 0s).
        reg1.register("srv-a", "w2:t1", "pi-tmp1", "p1", sentAtWallMs = 105_000L, nowMonoMs = 0L)
        reg1.register("srv-a", "w2:t2", "pi-tmp2", "p2", sentAtWallMs = 95_000L, nowMonoMs = 0L)
        reg1.register("srv-a", "w2:t3", "pi-tmp3", "p3", sentAtWallMs = 130_000L, nowMonoMs = 0L)

        val reg2 = TmpOfferRegistry(store)
        reg2.restore(nowMonoMs = 1_000L, nowWallMs = 120_000L)

        val idleAll = listOf(
            sample("w2:t1", "p1", "pi-tmp1", Status.IDLE),
            sample("w2:t2", "p2", "pi-tmp2", Status.IDLE),
            sample("w2:t3", "p3", "pi-tmp3", Status.IDLE),
        )
        // t2 starts 10s dwell immediately at 1_000L; t1 ages at 6_000L -> dwell 6_000..16_000L.
        assertTrue(reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 1_000L).isEmpty())
        assertTrue(reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 6_000L).isEmpty())
        assertEquals(listOf(fullAgeKey), reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 11_000L).map { it.key })
        assertTrue(reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 15_999L).isEmpty())
        assertEquals(listOf(partialAgeKey), reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 16_000L).map { it.key })

        // t3 (clamped to 0 elapsed at 1_000L) ages at 21_000L -> dwell finishes at 31_000L.
        assertTrue(reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 21_000L).isEmpty())
        assertTrue(reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 30_999L).isEmpty())
        assertEquals(listOf(backwardClockKey), reg2.observeSnapshot("srv-a", idleAll, complete = true, nowMonoMs = 31_000L).map { it.key })
    }

    @Test fun reconcilePrunesOnlyVerifiedMissingEntriesAndPreservesOtherServers() {
        var backing: String? = null
        val store = TmpOpenedStore({ backing }, { backing = it })
        val reg = TmpOfferRegistry(store)

        val liveA = TmpTabKey("srv-a", "w2:t1")
        val goneA = TmpTabKey("srv-a", "w2:t2")
        val deadRowA = TmpTabKey("srv-a", "w2:t3")
        val keptGoneA = TmpTabKey("srv-a", "w2:t4")
        val liveB = TmpTabKey("srv-b", "w2:t2")

        reg.register("srv-a", "w2:t1", "pi-tmp1", "p1", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.register("srv-a", "w2:t2", "pi-tmp2", "p2", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.register("srv-a", "w2:t3", "pi-tmp3", "p3", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.register("srv-a", "w2:t4", "pi-tmp4", "p4", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.register("srv-b", "w2:t2", "pi-tmp2", "p2", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.dismissKeep(keptGoneA)

        // Unknown / failed registry check prunes nothing and breaks dwell.
        reg.observeSnapshot("srv-a", listOf(sample("w2:t1", "p1", "pi-tmp1", Status.WORKING), sample("w2:t1", "p1", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 1_000L)
        reg.observeSnapshot("srv-a", listOf(sample("w2:t1", "p1", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 5_000L)
        assertTrue(reg.reconcileRegistry("srv-a", verifiedTabs = null, nowMonoMs = 6_000L).isEmpty())
        assertEquals(setOf(liveA, goneA, deadRowA, keptGoneA), reg.trackedKeys("srv-a"))

        // Complete verified registry keeps only live t1 on srv-a and prunes gone/dead-row entries (plus kept tombstone).
        val pruned = reg.reconcileRegistry(
            "srv-a",
            verifiedTabs = listOf(
                TmpVerifiedTab("w2:t1", "pi-tmp1", live = true),
                TmpVerifiedTab("w2:t3", "pi-tmp3", live = false),
            ),
            nowMonoMs = 7_000L,
        )
        assertEquals(setOf(goneA, deadRowA, keptGoneA), pruned)
        assertEquals(setOf(liveA), reg.trackedKeys("srv-a"))
        assertEquals(setOf(liveB), reg.trackedKeys("srv-b"))
        assertEquals(listOf(liveA, liveB), store.load().map { TmpTabKey(it.serverId, it.tabId) })
    }

    @Test fun removeAndSameLabelIdempotenceVsReusedTabNewLabel() {
        val (reg, _) = newBackedRegistry()
        val key = TmpTabKey("srv-a", "w2:t10")

        reg.register("srv-a", "w2:t10", "pi-tmp1", paneId = null, originPaneId = "p1", sentAtWallMs = 1_000L, nowMonoMs = 0L)
        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.WORKING)), complete = true, nowMonoMs = 1_000L)
        reg.observeSnapshot("srv-a", listOf(sample("w2:t10", "p10", "pi-tmp1", Status.DONE)), complete = true, nowMonoMs = 2_000L)
        reg.dismissKeep(key)

        // Same (serverId, tabId, label) preserves Keep dismissal.
        assertNull(reg.register("srv-a", "w2:t10", "pi-tmp1", paneId = "p10", originPaneId = "p1", sentAtWallMs = 2_000L, nowMonoMs = 3_000L))
        assertTrue(reg.isDismissed(key))

        // Different label on a reused tabId replaces the old tracker cleanly.
        val fresh = reg.register("srv-a", "w2:t10", "omp-tmp2", paneId = "p11", originPaneId = "p1", sentAtWallMs = 5_000L, nowMonoMs = 5_000L)
        assertEquals(TmpOfferPhase.TRACKING, fresh?.phase)
        assertFalse(reg.isDismissed(key))

        assertTrue(reg.remove(key))
        assertFalse(reg.remove(key))
        assertTrue(reg.trackedKeys().isEmpty())
    }
}
