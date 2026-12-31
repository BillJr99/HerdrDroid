package com.billmongan.herdrdroid

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.notify.WaitingTileState
import com.billmongan.herdrdroid.ui.openFromWaiting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** hd-waiting-1231: an approval queue item shows up in Waiting for You, from every connected server, once.
 * The count badge and the tile promise the same number as the list (README 2.3.7), so a server that cannot be
 * read must not make the list and the badge disagree. Every server, pane and id here is made up.
 */
@RunWith(AndroidJUnit4::class)
class WaitingApprovals1231Test {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()

    private fun rig(test: AskRig.() -> Unit) = AskRig().run { try { test() } finally { close() } }

    /** Keep the last known row in the count until the server confirms its removal. */
    @Test fun theBadgeAndTheTileFollowTheListWhenAServerCannotBeRead() = rig {
        a.ask("Q-1")
        assertEquals(1, read().size)
        a.listFails = true
        read()
        assertEquals("a failed look keeps the last known row", 1, vm.waiting.listed().size)
        vm.refreshWaitingSummaryAndTile()
        assertEquals(1, vm.serverWaitingCount(a.server.id))
        assertEquals(1, WaitingTileState.queued)
        assertTrue(vm.waiting.open().isEmpty())
        assertEquals("the badge counts the list", vm.waiting.listed().size, vm.waiting.count())
        assertEquals("the badge counts the list", vm.waiting.listed().size, vm.openQuestionCount())
        assertEquals("the tile counts the list", vm.waiting.listed().size, WaitingTileState.count)
        assertEquals("the tile total counts the list", vm.waiting.listed().size, WaitingTileState.total)
    }

    /** Control: every connected server shows its own request once, and one id is one row. */
    @Test fun pendingItemsFromEveryServerAppearOnceEach() = rig {
        a.ask("Q-1")
        b.ask("Q-2")
        assertEquals(listOf("Q-1", "Q-2"), read().map { it.item.id }.sorted())
        assertEquals(2, vm.waiting.listed().size)
        assertEquals(2, vm.waiting.count())
        a.ask("Q-1", command = "touch two.txt")
        read()
        assertEquals("one id is one row", 1, vm.waiting.listed().count { it.serverId == a.server.id })
        assertEquals("the row is the one last listed", "touch two.txt", vm.waiting.listed().single { it.serverId == a.server.id }.item.command)
    }

    /** Control: a request answered somewhere else leaves the list and the badge. */
    @Test fun anItemAnsweredElsewhereLeavesTheListAndTheBadge() = rig {
        a.ask("Q-1")
        assertEquals(1, read().size)
        a.end("Q-1", "approved", "telegram")
        read()
        assertEquals(0, vm.waiting.listed().size)
        assertEquals(0, vm.waiting.open().size)
        vm.refreshWaitingSummaryAndTile()
        assertEquals(0, WaitingTileState.queued)
        assertEquals(0, WaitingTileState.count)
    }

    /** Control: a request that ran out of time is not listed. */
    @Test fun anExpiredItemIsNotListed() = rig {
        a.ask("Q-1", age = 86_401)
        assertEquals(0, read().size)
        assertEquals(0, vm.waiting.listed().size)
    }

    /** Control: a request withdrawn from the queue is not listed. */
    @Test fun aWithdrawnItemIsNotListed() = rig {
        a.ask("Q-1")
        assertEquals(1, read().size)
        a.items.remove("Q-1")
        read()
        assertEquals(0, vm.waiting.listed().size)
    }

    /** Control: an unreadable item still needs a look, and is never offered as approvable. */
    @Test fun anUnreadableItemNeedsALookAndIsNotApprovable() = rig {
        a.ask("Q-1")
        assertEquals(1, read().size)
        a.listFails = true
        assertTrue(read().isEmpty())
        assertTrue(vm.waiting.open().isEmpty())
        assertEquals(1, vm.waiting.listed().size)
        val drawn = vm.waiting.listed().single()
        assertEquals("the row on the screen is the one held", drawn.key, vm.waiting.current(drawn)?.key)
        assertEquals(1, vm.waiting.unchecked().size)
        assertEquals(a.server.id, vm.waiting.unchecked().single().serverId)
        assertTrue(vm.waiting.unchecked().single().failed)
    }

    /** Control: opening an item from the list sends no decision. */
    @Test fun openingAnItemSendsNoDecision() = rig {
        a.ask("Q-1")
        val row = read().single()
        vm.openFromWaiting(row.serverId, a.pane().id)
        idle()
        assertTrue(a.decided.isEmpty())
        assertTrue(a.stdin.isEmpty())
        assertTrue(a.answers.isEmpty())
    }

    /** Control: the list fills with no agent pane open. */
    @Test fun theListFillsWithNoPaneOpen() = rig {
        state("panes", emptyList<Any>())
        a.ask("Q-1")
        assertEquals(1, read().size)
        assertEquals(1, vm.waiting.listed().size)
    }

    /** Control: a cold app start shows an item that was queued before it opened. */
    @Test fun aColdStartShowsAnItemQueuedBeforeItOpened() {
        val side = AskSide("fixture-cold")
        side.ask("Q-1")
        val cold = AskRig(side)
        try {
            assertEquals(1, cold.read().size)
            assertEquals("Q-1", cold.vm.waiting.listed().single().item.id)
        } finally {
            cold.close()
        }
    }
}
