package com.billmongan.herdrdroid

import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.store.Pins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.17, issue 44: a pin has to survive renaming the session, by pane or by tab. */
class Pins2217Test {
    private fun pane(label: String) = Pane(id = "w1:p2", tabId = "w1:t1", workspaceId = "w1", agent = "claude", status = Status.IDLE, title = "", cwd = "/x", tabLabel = label)

    @Test fun paneRenameKeepsThePin() {
        val pins = Pins.toggle(emptySet(), "s", pane("old"))
        assertTrue(Pins.isPinned(pins, "s", pane("new")))
    }

    @Test fun tabRenameKeepsThePin() {
        val pins = Pins.toggle(emptySet(), "s", pane("old"))
        assertTrue(Pins.isPinned(Pins.migrate(pins, "s", listOf(pane("old"))), "s", pane("renamed-tab")))
    }

    @Test fun oldLabelKeyedPinsStillLoadAndMigrate() {
        val saved = setOf("s|old", "other|keep")
        assertTrue(Pins.isPinned(saved, "s", pane("old")))
        val migrated = Pins.migrate(saved, "s", listOf(pane("old")))
        assertTrue("other|keep" in migrated)
        assertFalse("s|old" in migrated)
        assertTrue(Pins.isPinned(migrated, "s", pane("later-name")))
    }

    @Test fun unpinRemovesBothKeys() {
        val pins = Pins.toggle(setOf("s|old"), "s", pane("old"))
        assertEquals(emptySet<String>(), pins)
    }

    @Test fun migratingOnePaneKeepsASiblingSharingTheOldLabel() {
        val mine = pane("shared")
        val sibling = pane("shared").copy(id = "w1:p3")
        val migrated = Pins.migrate(setOf("s|shared"), "s", listOf(mine, sibling))
        assertTrue(Pins.isPinned(migrated, "s", mine))
        assertTrue(Pins.isPinned(migrated, "s", sibling))
    }

    @Test fun otherPanesAreNotPinned() {
        val pins = Pins.toggle(emptySet(), "s", pane("a"))
        assertFalse(Pins.isPinned(pins, "s", pane("a").copy(id = "w1:p9")))
    }
}
