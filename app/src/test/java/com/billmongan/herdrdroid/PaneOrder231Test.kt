package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.arrangePanes
import com.billmongan.herdrdroid.herdr.isTemporaryPane
import com.billmongan.herdrdroid.store.Pins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.3.1: pinned agents first in the order pinned; temporary panes under one line per server. */
class PaneOrder231Test {
    private fun pane(id: String, label: String) = Pane(id, "t$id", "w1", "claude", Status.IDLE, "", "/x", tabLabel = label)

    private fun arrange(panes: List<Pane>, pins: Set<String>, waiting: Set<String> = emptySet(), fold: Boolean = true) =
        arrangePanes(panes, pins, { "s" }, { it }, { it.id in waiting }, fold)

    @Test fun temporaryIsALabelEndingInTmpAndANumber() {
        assertTrue(isTemporaryPane(pane("1", "pi-tmp12")))
        assertFalse(isTemporaryPane(pane("1", "pi-tmp")))
        assertFalse(isTemporaryPane(pane("1", "tmp1-notes")))
    }

    @Test fun pinnedComeFirstInTheOrderPinnedAndTheRestKeepTheirOrder() {
        val a = pane("1", "a"); val b = pane("2", "b"); val c = pane("3", "c"); val d = pane("4", "d")
        val pins = Pins.toggle(Pins.toggle(emptySet(), "s", c), "s", a)
        val out = arrange(listOf(a, b, c, d), pins)
        assertEquals(listOf(c, a), out.pinned)
        assertEquals(listOf(b, d), out.rest)
    }

    @Test fun temporaryPanesFoldUnlessTheyWaitOrArePinned() {
        val base = pane("1", "claude"); val quiet = pane("2", "pi-tmp1"); val asks = pane("3", "pi-tmp2"); val kept = pane("4", "pi-tmp3")
        val out = arrange(listOf(base, quiet, asks, kept), Pins.toggle(emptySet(), "s", kept), waiting = setOf("3"))
        assertEquals(listOf(kept), out.pinned)
        assertEquals(listOf(base, asks), out.rest)
        assertEquals(listOf(quiet), out.temporary["s"])
        assertEquals(listOf(quiet), arrange(listOf(quiet), emptySet(), fold = false).rest)
    }

    @Test fun aPinFollowsItsLabelToANewPaneIdAndKeepsItsPlace() {
        val a = pane("1", "a"); val b = pane("2", "b")
        val pins = Pins.toggle(Pins.toggle(emptySet(), "s", a), "s", b)
        val restarted = a.copy(id = "9")
        // Its old id now belongs to another pane.
        val now = Pins.migrate(pins, "s", listOf(restarted, pane("1", "other"), b))
        assertEquals(0, Pins.rank(now, "s", restarted))
        assertEquals(1, Pins.rank(now, "s", b))
        assertFalse(Pins.isPinned(now, "s", pane("1", "other")))
        assertFalse(Pins.isPinned(now, "another-server", restarted))
    }

    @Test fun aPinFollowsItsNameWhenAnotherPaneTakesIt() {
        val pins = Pins.toggle(emptySet(), "s", pane("1", "a"))
        val renamed = pane("1", "b")
        val taker = pane("2", "a")
        val now = Pins.migrate(pins, "s", listOf(renamed, taker))
        assertTrue(Pins.isPinned(now, "s", taker))
        assertFalse(Pins.isPinned(now, "s", renamed))
    }

    @Test fun aPinOfAGonePaneWaitsForItsNameToComeBack() {
        val pins = Pins.toggle(emptySet(), "s", pane("1", "a"))
        val gone = Pins.migrate(pins, "s", emptyList())
        assertTrue(Pins.isPinned(Pins.migrate(gone, "s", listOf(pane("7", "a"))), "s", pane("7", "a")))
    }
}
