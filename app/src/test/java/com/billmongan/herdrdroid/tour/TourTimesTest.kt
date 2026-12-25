package com.billmongan.herdrdroid.tour

import org.junit.Assert.assertEquals
import org.junit.Test

/** spreadByTime gives each part about the same time, and every item runs exactly once (docs/tour.md). */
class TourTimesTest {
    private fun parts(items: List<Int>, of: Int) = (1..of).map { at -> spreadByTime(items, at, of) { it } }

    @Test fun everyItemRunsExactlyOnce() {
        val items = listOf(500, 100, 100, 100, 100, 60)
        val all = parts(items, 3).flatten()
        assertEquals(items.sorted(), all.sorted())
    }

    @Test fun theHeaviestGoesToTheLeastBusyPart() {
        // 500 alone against four 100s: the greedy split is the best one here.
        assertEquals(listOf(500), spreadByTime(listOf(500, 100, 100, 100, 100), 1, 2) { it })
        assertEquals(listOf(100, 100, 100, 100), spreadByTime(listOf(500, 100, 100, 100, 100), 2, 2) { it })
    }

    @Test fun theSameAnswerEveryTime() {
        val items = listOf(3, 1, 2, 1, 3, 2)
        assertEquals(parts(items, 3), parts(items, 3))
    }

    @Test fun unmeasuredItemsSpreadEvenly() {
        val items = List(6) { TourTimes.DEFAULT_SECONDS }
        assertEquals(6, parts(items, 6).count { it.size == 1 })
        // The heavy walk takes one part; the two new ones go to the other, the even split of this load.
        assertEquals(listOf(0, 2), parts(listOf(427, 60, 60), 2).map { it.count { it == TourTimes.DEFAULT_SECONDS } })
    }

    @Test fun theMeasuredTimesAreTheOnesOfTheRun() {
        // The numbers come from run 51766783158; a changed number must be a decision, not an accident.
        assertEquals(22, TourTimes.emulator.size)
        assertEquals(75, TourTimes.sizes.size)
        assertEquals(427, TourTimes.emulator["settings"])
        assertEquals(421, TourTimes.sizes["settings|411dp|2.0"])
    }
}
