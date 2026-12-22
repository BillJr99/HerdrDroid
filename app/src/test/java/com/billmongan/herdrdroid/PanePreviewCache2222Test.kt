package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.herdr.Backend
import com.billmongan.herdrdroid.herdr.Herdr
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.ssh.Credentials
import com.billmongan.herdrdroid.ssh.HerdrSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 2.2.22: the prefetched screens for panes are kept per server, pruned when a pane is gone or its
 * occupant changed, and evicted oldest-first only when there are more than the limit. One server's
 * pane id never reads another server's preview.
 */
@RunWith(RobolectricTestRunner::class)
class PanePreviewCache2222Test {
    @get:Rule val idleMainLooper = IdleMainLooperRule()

    private fun preview(server: String, paneId: String, at: Long): AppViewModel.PanePreview {
        val ssh = HerdrSsh("127.0.0.1", 1, "fixture", Credentials(null, null), null, { null })
        val herdr = Herdr(ssh, "/fixture/herdr", Backend.TUI, null)
        return AppViewModel.PanePreview(
            server, herdr, Any(),
            Pane(paneId, "tab-$paneId", "w1", "codex", Status.NEEDS_YOU, "", "/fixture/$paneId"),
            at, "",
        )
    }

    @Test fun aPanePreviewIsNamespacedByServer() {
        assertEquals("s1|p", panePreviewKey("s1", "p"))
        assertFalse(panePreviewKey("s1", "p") == panePreviewKey("s2", "p"))
    }

    @Test fun aPaneThatIsGoneOrChangedIsPrunedBeforeAnyAgeEviction() {
        val gone = panePreviewKey("s1", "gone")
        val here = panePreviewKey("s1", "here")
        val other = panePreviewKey("s2", "other")
        val previews = linkedMapOf(
            gone to preview("s1", "gone", 1L),
            here to preview("s1", "here", 5L),
            other to preview("s2", "other", 9L),
        )
        val dropped = prunePanePreviews(previews, limit = 8) { _, p -> p.pane.id != "gone" }
        assertEquals(listOf(gone), dropped)
        assertEquals(setOf(here, other), previews.keys)
    }

    @Test fun pastTheLimitTheOldestPreviewGoesFirst() {
        val oldest = panePreviewKey("s1", "old")
        val middle = panePreviewKey("s1", "middle")
        val newest = panePreviewKey("s1", "new")
        val previews = linkedMapOf(
            oldest to preview("s1", "old", 1L),
            middle to preview("s1", "middle", 5L),
            newest to preview("s1", "new", 9L),
        )
        val dropped = prunePanePreviews(previews, limit = 2) { _, _ -> true }
        assertEquals(listOf(oldest), dropped)
        assertEquals(setOf(middle, newest), previews.keys)
    }
}
