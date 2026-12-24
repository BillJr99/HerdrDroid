package com.billmongan.herdrdroid.herdr

import com.billmongan.herdrdroid.ui.sendAnywayTapNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Item 7 (hd232-place): a stale Send anyway tap leaves the dialog up with the note on it when
 * the pane is still the one on screen, instead of closing it and toasting. Show terminal still
 * opens for that pane. Off the pane, both taps clear the dialog as before.
 */
class SendAnywayStaleTest {
    private fun ask(valid: Boolean, fired: BooleanArray = booleanArrayOf(false)) = SendAnywayAsk(
        paneId = "pane-1",
        title = "Stop agent?",
        readings = listOf("the agent"),
        onConfirm = { fired[0] = true; Unit },
        valid = { valid },
    )

    @Test fun staleConfirmOnTheSamePaneKeepsTheDialog() {
        val fired = booleanArrayOf(false)
        SendAnyway.offer(ask(valid = false, fired = fired))
        assertEquals(SendAnyway.Tap.STALE, SendAnyway.confirm(checkNotNull(SendAnyway.ask), samePane = true))
        assertEquals(false, fired[0])
        assertEquals(SendAnyway.ask?.paneId, "pane-1")
        assertEquals(sendAnywayTapNote(SendAnyway.Tap.STALE), SendAnyway.staleNote)
    }

    @Test fun staleConfirmOffThePaneClears() {
        SendAnyway.offer(ask(valid = false))
        assertEquals(SendAnyway.Tap.STALE, SendAnyway.confirm(checkNotNull(SendAnyway.ask), samePane = false))
        assertNull(SendAnyway.ask)
        assertNull(SendAnyway.staleNote)
    }

    @Test fun freshConfirmStillActs() {
        val fired = booleanArrayOf(false)
        SendAnyway.offer(ask(valid = true, fired = fired))
        assertEquals(SendAnyway.Tap.DONE, SendAnyway.confirm(checkNotNull(SendAnyway.ask), samePane = true))
        assertEquals(true, fired[0])
        assertNull(SendAnyway.ask)
    }

    @Test fun staleShowTerminalOpensOnTheSamePane() {
        SendAnyway.offer(ask(valid = false))
        assertEquals(SendAnyway.Tap.DONE, SendAnyway.showTerminal(checkNotNull(SendAnyway.ask), samePane = true))
        assertEquals("pane-1", SendAnyway.terminalFor)
        SendAnyway.terminalFor = null
        SendAnyway.dismiss()
    }

    @Test fun staleShowTerminalOffThePaneClears() {
        SendAnyway.offer(ask(valid = false))
        assertEquals(SendAnyway.Tap.STALE, SendAnyway.showTerminal(checkNotNull(SendAnyway.ask), samePane = false))
        assertNull(SendAnyway.ask)
    }

    @Test fun freshOfferClearsTheStaleNote() {
        SendAnyway.offer(ask(valid = false))
        SendAnyway.confirm(checkNotNull(SendAnyway.ask), samePane = true)
        SendAnyway.offer(ask(valid = true))
        assertNull(SendAnyway.staleNote)
        SendAnyway.dismiss()
    }
}
