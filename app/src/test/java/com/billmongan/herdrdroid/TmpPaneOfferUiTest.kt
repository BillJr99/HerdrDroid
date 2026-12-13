package com.billmongan.herdrdroid

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.foundation.layout.Column
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferIdentity
import com.billmongan.herdrdroid.herdr.TmpOfferPhase
import com.billmongan.herdrdroid.ui.TmpPaneOfferCard
import com.billmongan.herdrdroid.ui.tmpOfferClose
import com.billmongan.herdrdroid.ui.tmpOfferKeep
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * S5 preparatory slice (pane-features-PLAN 3.4): the pure origin-chat offer-card renderer.
 * Both states draw their exact labels and buttons, and every callback carries the exact
 * [TmpOfferIdentity] of the card tapped - including two cards on the same tab key whose
 * identities differ (a reused tab, or the same label from a later send), each delivered to
 * its own callback without interference.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class TmpPaneOfferUiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private fun card(
        phase: TmpOfferPhase,
        label: String = "pi-tmp1",
        instanceId: Long = 1L,
        sentAtWallMs: Long = 1_700_000_000_000L,
    ) = TmpOfferCard(
        serverId = "server-1",
        tabId = "w2:t101",
        label = label,
        paneId = "p101",
        originPaneId = "p1",
        sentAtWallMs = sentAtWallMs,
        phase = phase,
        instanceId = instanceId,
    )

    private fun idOf(card: TmpOfferCard): TmpOfferIdentity = card.identity

    @Test fun trackingCardShowsSentToWithOpenAndCloseIt() {
        val opened = mutableListOf<TmpOfferIdentity>()
        val closed = mutableListOf<TmpOfferIdentity>()
        val kept = mutableListOf<TmpOfferIdentity>()
        val c = card(TmpOfferPhase.TRACKING)
        rule.setContent {
            TmpPaneOfferCard(
                card = c,
                onOpen = { opened += it },
                onClose = { closed += it },
                onKeep = { kept += it },
            )
        }
        rule.onNodeWithText("Sent to pi-tmp1.").assertExists()
        rule.onNodeWithText("Open").assertExists().performClick()
        rule.onNodeWithText("Close it").assertExists().performClick()
        rule.onNodeWithText("Keep").assertDoesNotExist()
        rule.onNodeWithText("finished.").assertDoesNotExist()
        assertEquals(listOf(idOf(c)), opened)
        assertEquals(listOf(idOf(c)), closed)
        assertEquals(emptyList<TmpOfferIdentity>(), kept)
    }

    @Test fun offeredCardShowsFinishedWithCloseKeepOpen() {
        val opened = mutableListOf<TmpOfferIdentity>()
        val closed = mutableListOf<TmpOfferIdentity>()
        val kept = mutableListOf<TmpOfferIdentity>()
        val c = card(TmpOfferPhase.OFFERED)
        rule.setContent {
            TmpPaneOfferCard(
                card = c,
                onOpen = { opened += it },
                onClose = { closed += it },
                onKeep = { kept += it },
            )
        }
        rule.onNodeWithText("pi-tmp1 finished.").assertExists()
        rule.onNodeWithText("Close").assertExists().performClick()
        rule.onNodeWithText("Keep").assertExists().performClick()
        rule.onNodeWithText("Open").assertExists().performClick()
        rule.onNodeWithText("Close it").assertDoesNotExist()
        rule.onNodeWithText("Sent to").assertDoesNotExist()
        assertEquals(listOf(idOf(c)), closed)
        assertEquals(listOf(idOf(c)), kept)
        assertEquals(listOf(idOf(c)), opened)
    }

    @Test fun sameTabDifferentIdentitiesDeliverDistinctCallbacks() {
        // Same (serverId, tabId) key, two different identities: a reused tab / later send.
        // Each card's tap must reach its own callback with its own identity, never the other's.
        val first = card(TmpOfferPhase.OFFERED, instanceId = 1L, sentAtWallMs = 1_700_000_000_000L)
        val second = card(TmpOfferPhase.OFFERED, instanceId = 2L, sentAtWallMs = 1_700_000_060_000L)
        assertEquals(first.key, second.key)
        assertEquals(first.identity.serverId, second.identity.serverId)
        assertEquals(first.identity.tabId, second.identity.tabId)
        val opened = mutableListOf<TmpOfferIdentity>()
        val closed = mutableListOf<TmpOfferIdentity>()
        val kept = mutableListOf<TmpOfferIdentity>()
        rule.setContent {
            Column {
                TmpPaneOfferCard(
                    card = first,
                    onOpen = { opened += it },
                    onClose = { closed += it },
                    onKeep = { kept += it },
                )
                TmpPaneOfferCard(
                    card = second,
                    onOpen = { opened += it },
                    onClose = { closed += it },
                    onKeep = { kept += it },
                )
            }
        }
        // Two "Close" buttons exist; click each by its identity-tagged semantics node.
        rule.onNodeWithTag(tmpOfferClose(first.identity)).assertTextEquals("Close").performClick()
        rule.onNodeWithTag(tmpOfferKeep(second.identity)).assertTextEquals("Keep").performClick()
        assertEquals(listOf(first.identity), closed)
        assertEquals(listOf(second.identity), kept)
        assertEquals(emptyList<TmpOfferIdentity>(), opened)
    }
}
