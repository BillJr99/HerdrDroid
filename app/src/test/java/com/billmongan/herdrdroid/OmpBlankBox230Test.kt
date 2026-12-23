package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.AgentComposers
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.composerDraftOf
import com.billmongan.herdrdroid.herdr.hasUnsentDraft
import com.billmongan.herdrdroid.herdr.inputLineOf
import com.billmongan.herdrdroid.herdr.paneBoxEmpty
import com.billmongan.herdrdroid.herdr.paneDraftOf
import com.billmongan.herdrdroid.herdr.stuckComposerDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2.3.0 (the user: "Phantom draft reported in omp"): the blank box of a busy Oh My Pi pane, captured live with the
 * status hint row above it, is never a draft. Pins every reader; the reported notice itself was not reproduced.
 */
@RunWith(AndroidJUnit4::class)
class OmpBlankBox230Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private val screen = checkNotNull(
        javaClass.getResource("/screens/omp/live-2026-12-23-blank-box/busy.ansi"),
    ).readText().replace("\r", "")

    @Test fun `no reader calls the blank box a draft`() {
        assertNull(paneDraftOf(screen, "omp"))
        assertNull(composerDraftOf(screen, "omp"))
        assertNull(stuckComposerDraft(screen, "omp"))
        assertFalse(hasUnsentDraft(screen, "omp"))
        assertTrue(paneBoxEmpty(screen, "omp"))
        assertEquals("", inputLineOf(screen, "omp", menuWrite = true))
        // A normal send reads it as possibly typed spaces, which it clears with Ctrl+U; never shown as a draft.
        assertEquals(AgentComposers.UNSURE_BLANK, inputLineOf(screen, "omp"))
    }

    @Test fun `the open pane shows no draft and holds no send for one`() {
        val f = Add34FixR1Vm2216Test.Fixture("omp", screen)
        try {
            for (status in listOf(Status.IDLE, Status.WORKING)) {
                f.status(status)
                f.recentResult = com.billmongan.herdrdroid.ssh.ExecResult(0, screen, "")
                f.readSelectedPane()
                assertNull(f.vm.paneDraft)
                assertFalse("p1" in f.vm.paneDrafts)
                assertNull(f.vm.holdReasonForPaneRead("p1", screen))
            }
        } finally {
            f.vm.clearForTest()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }
}
