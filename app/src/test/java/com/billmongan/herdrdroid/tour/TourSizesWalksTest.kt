package com.billmongan.herdrdroid.tour

import org.junit.Assert.assertEquals
import org.junit.Test

/** The sizes selection keeps split-job on the wide screen, where its dialog settles, and off the tall phone sizes, where it does not. */
class TourSizesWalksTest {
    private fun sizes(name: String) = TourSizesTest.looksFor(name).map { it.size }

    @Test fun splitJobRunsAt320dpAndWide() {
        assertEquals(listOf("320dp", "wide"), sizes("split-job"))
    }

    @Test fun theOtherDialogScenesStayAt320dp() {
        assertEquals(listOf("320dp"), sizes("copy-a-code"))
        assertEquals(listOf("320dp"), sizes("start-work"))
    }

    @Test fun aSceneThatDoesNotTypeRunsEverywhere() {
        assertEquals(listOf("412dp", "411dp", "411dp", "320dp", "wide"), sizes("chat"))
    }
}
