package com.billmongan.herdrdroid.herdr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2 first slice (pane-features-PLAN 3.2, 4.3): a temporary pane is recognised by its exact label
 * format, and the temporary close route requires both that label and the exact tab ID from the
 * server registry. A label alone never suffices, and a base label is never a temporary pane.
 * The generic base-tab close route is untouched by this model.
 */
class TmpPaneTest {
    private val registered = listOf(
        TmpPaneEntry(label = "pi-tmp1", tabId = "w2:t101", owner = "claude", card = "-", live = true),
        TmpPaneEntry(label = "omp-tmp2", tabId = "w2:t102", owner = "bill", card = "c1", live = true),
    )

    @Test fun validRegisteredTemporaryPaneCanClose() {
        assertTrue(TmpPane.isTmpLabel("pi-tmp1"))
        assertTrue(TmpPane.canCloseTmpPane(registered, "pi-tmp1", "w2:t101"))
        assertTrue(TmpPane.canCloseTmpPane(registered, "omp-tmp2", "w2:t102"))
    }

    @Test fun wrongTabIdWithSameLabelIsRefused() {
        // Same label, some other tab's ID (or this tab's ID under another label): never a match.
        assertFalse(TmpPane.canCloseTmpPane(registered, "pi-tmp1", "w2:t999"))
        assertFalse(TmpPane.canCloseTmpPane(registered, "pi-tmp1", "w2:t102"))
        assertFalse(TmpPane.canCloseTmpPane(registered, "omp-tmp2", "w2:t101"))
        assertFalse(TmpPane.canCloseTmpPane(registered, "pi-tmp3", "w2:t101"))
        assertFalse(TmpPane.canCloseTmpPane(emptyList(), "pi-tmp1", "w2:t101"))
    }

    @Test fun baseLabelIsNotATemporaryPane() {
        assertFalse(TmpPane.isTmpLabel("pi"))
        assertFalse(TmpPane.isTmpLabel("hermes-telegram"))
        val withBase = registered + TmpPaneEntry(label = "pi", tabId = "w2:t4", owner = "bill", live = true)
        assertFalse(TmpPane.canCloseTmpPane(withBase, "pi", "w2:t4"))
    }

    @Test fun labelFormatIsExact() {
        assertFalse(TmpPane.isTmpLabel("pi-tmp"))
        assertFalse(TmpPane.isTmpLabel("pi-tmp0x"))
        assertFalse(TmpPane.isTmpLabel("Pi-tmp1"))
        assertFalse(TmpPane.isTmpLabel("pi-tmp1\n"))
        assertFalse(TmpPane.isTmpLabel("-tmp1"))
        assertTrue(TmpPane.isTmpLabel("example-launcher-tmp12"))
    }
}
