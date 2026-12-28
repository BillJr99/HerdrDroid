package com.billmongan.herdrdroid.herdr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * races-e928feb96a: a stale, unchanged Claude ask frame is not a completed restoration. The scan
 * reports "no-scroll" either way, but restoredVerified must be false when the first Up (or the whole
 * up/off-top walk) never moved the view, so the caller does not trust a read that may have changed.
 */
class TallAskScanStale237Test {
    private fun clipped(): String {
        val root = File(javaClass.classLoader!!.getResource("claudecorpus")!!.toURI())
        return File(root, "q1-longq/t1-60x21.visible.ansi").readText()
    }

    @Test fun anUnchangedFirstUpIsNotACompletedRestoration() = runBlocking {
        val frame = clipped()
        val res = scanTallClaudeAsk(
            initialRaw = frame,
            blocked = true,
            version = "2.1.332",
            readFrame = { TallAskScanFrame(frame, occupantOk = true, scrollOffset = 0) },
            sendArrow = { _, _ -> true },
            pause = {},
        )
        assertEquals("no-scroll", res.record.outcome)
        assertFalse("the first Up moved nothing, so nothing was verified", res.record.restoredVerified)
    }
}
