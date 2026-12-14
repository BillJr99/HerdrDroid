package com.billmongan.herdrdroid.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.Pane
import com.billmongan.herdrdroid.herdr.Status
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferIdentity
import com.billmongan.herdrdroid.herdr.TmpOfferPhase
import com.billmongan.herdrdroid.store.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.billmongan.herdrdroid.IdleMainLooperRule
import com.billmongan.herdrdroid.OUTERMOST_RULE
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * S5 offer-strip slice (PLAN 3.4): the sibling origin-chat strip over typed immutable cards.
 * Open/Keep fire only for the exact identity still present in the fresh view; Close requires
 * the exact identity to still be present and a uniquely resolved session that pins server,
 * tab, label, pane, and terminal; any changed identity, missing/ambiguous target, changed
 * server, or changed session at confirm dismisses with no callback. The Cancel button of the
 * confirmation closes it without any confirm callback.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w420dp-h1000dp")
class AgentTmpOfferStrip2217UiTest {
    @get:Rule(order = OUTERMOST_RULE) val idleMainLooper = IdleMainLooperRule()
    @get:Rule val rule = createComposeRule()

    private val server = Server(id = "server-1", name = "Fixture", host = "[IP_ADDRESS]", port = 1, user = "u", herdrPath = "herdr")
    private val offeredCard = TmpOfferCard(
        serverId = server.id, tabId = "w2:t101", label = "pi-tmp1", paneId = "w2:p101",
        originPaneId = "p1", sentAtWallMs = 1_700_000_000_000L, phase = TmpOfferPhase.OFFERED, instanceId = 1L,
    )
    private val session = AppViewModel.Session(
        server = server,
        pane = Pane("w2:p101", "w2:t101", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = "pi-tmp1", terminalId = "t101"),
        status = Status.IDLE, pinned = false, current = false,
    )
    private val wrongLabelSession = session.copy(pane = session.pane.copy(tabLabel = "other"))

    private fun resolver(card: TmpOfferCard = offeredCard): (TmpOfferIdentity) -> AppViewModel.Session? =
        { tmpOfferSession(listOf(session), card) }

    private fun paneOf(id: String, tabLabel: String, terminalId: String) =
        Pane(id, "w2:t101", "w2", "pi", Status.IDLE, "", "/fixture", tabLabel = tabLabel, terminalId = terminalId)

    @Test fun openAndKeepFireOnlyForTheExactIdentityStillPresent() {
        val opened = mutableListOf<TmpOfferIdentity>()
        val kept = mutableListOf<TmpOfferIdentity>()
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        var liveCards: List<TmpOfferCard> = listOf(offeredCard)
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(offeredCard),
                currentServerId = server.id,
                currentCards = { liveCards },
                resolveSession = resolver(),
                onOpen = { opened += it },
                onKeep = { kept += it },
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithContentDescription("Temporary pane offer: pi-tmp1").assertExists()
        rule.onNodeWithTag(tmpOfferOpen(offeredCard.identity)).performClick()
        rule.onNodeWithTag(tmpOfferKeep(offeredCard.identity)).performClick()
        assertEquals(listOf(offeredCard.identity), opened)
        assertEquals(listOf(offeredCard.identity), kept)

        // The identity leaves the fresh view (replaced): both taps become silent no-ops.
        liveCards = emptyList()
        rule.onNodeWithTag(tmpOfferOpen(offeredCard.identity)).performClick()
        rule.onNodeWithTag(tmpOfferKeep(offeredCard.identity)).performClick()
        assertEquals("stale taps must not fire again: $opened", listOf(offeredCard.identity), opened)
        assertEquals(listOf(offeredCard.identity), kept)
        assertTrue(closed.isEmpty())
    }

    @Test fun closeConfirmsOnceForTheVerifiedSessionAndNeverTwice() {
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        var resolves = 0
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(offeredCard),
                currentServerId = server.id,
                currentCards = { listOf(offeredCard) },
                resolveSession = { resolves++; resolver()(it) },
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists().performClick()
        rule.waitForIdle()
        assertEquals("exactly one confirmed close with the exact identity and session",
            listOf(offeredCard.identity to session), closed)
        assertEquals("resolved once at tap, once again at confirm", 2, resolves)
        // No cancellation retry or second tap can re-fire it: the dialog is gone.
        rule.onNodeWithText("Close session").assertDoesNotExist()
        assertEquals(1, closed.size)
    }

    @Test fun confirmationCancelClosesWithoutConfirm() {
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(offeredCard),
                currentServerId = server.id,
                currentCards = { listOf(offeredCard) },
                resolveSession = resolver(),
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists()
        // The dialog Keep button, not the card's Keep button (both render "Keep").
        rule.onNode(hasText("Keep") and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertDoesNotExist()
        assertTrue(closed.isEmpty())
    }

    @Test fun closeFailsClosedWhenIdentityDroppedFromCurrentCards() {
        // Observable strip state: dropping the card and the identity dismisses the open dialog.
        val shownCards = androidx.compose.runtime.mutableStateOf(listOf(offeredCard))
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        rule.setContent {
            AgentTmpOfferStrip(
                cards = shownCards.value,
                currentServerId = server.id,
                currentCards = { shownCards.value },
                resolveSession = resolver(),
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists()
        shownCards.value = emptyList()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertDoesNotExist()
        assertTrue(closed.isEmpty())
    }

    @Test fun closeFailsClosedOnChangedCardIdentity() {
        val replacement = offeredCard.copy(instanceId = 2L)
        val shownCards = androidx.compose.runtime.mutableStateOf(listOf(offeredCard))
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        rule.setContent {
            AgentTmpOfferStrip(
                cards = shownCards.value,
                currentServerId = server.id,
                currentCards = { shownCards.value },
                resolveSession = resolver(),
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists()
        shownCards.value = listOf(replacement)
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertDoesNotExist()
        assertTrue(closed.isEmpty())
    }

    @Test fun closeFailsClosedOnChangedServer() {
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(offeredCard),
                currentServerId = null,
                currentCards = { listOf(offeredCard) },
                resolveSession = resolver(),
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertDoesNotExist()
        assertTrue(closed.isEmpty())
    }

    @Test fun tmpOfferSessionResolvesOnlyExactServerTabPaneAndLabel() {
        assertTrue(tmpOfferSession(listOf(session), offeredCard) != null)
        assertTrue(tmpOfferSession(listOf(wrongLabelSession), offeredCard) == null)
        assertTrue(tmpOfferSession(emptyList(), offeredCard) == null)
        val ambiguous = listOf(
            session.copy(pane = paneOf("w2:pA", "pi-tmp1", "t1")),
            session.copy(pane = paneOf("w2:pB", "pi-tmp1", "t2")),
        )
        val tabless = TmpOfferCard(
            serverId = server.id, tabId = "w2:t101", label = "pi-tmp1", paneId = null,
            originPaneId = "p1", sentAtWallMs = 1L, phase = TmpOfferPhase.OFFERED, instanceId = 3L,
        )
        assertTrue("two panes on the same tab must be ambiguous, got ${tmpOfferSession(ambiguous, tabless)}",
            tmpOfferSession(ambiguous, tabless) == null)
    }

    @Test fun changedSessionAtConfirmFailsClosed() {
        var liveSessions = listOf(session)
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(offeredCard),
                currentServerId = server.id,
                currentCards = { listOf(offeredCard) },
                resolveSession = { tmpOfferSession(liveSessions, offeredCard) },
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithTag(tmpOfferClose(offeredCard.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists()
        liveSessions = listOf(wrongLabelSession)
        rule.onNodeWithText("Close session").performClick()
        rule.waitForIdle()
        assertTrue("label change at confirm must not confirm: $closed", closed.isEmpty())
        rule.onNodeWithText("Close session").assertDoesNotExist()
    }

    @Test fun trackingCardCloseItAlsoRoutesThroughConfirmation() {
        val closed = mutableListOf<Pair<TmpOfferIdentity, AppViewModel.Session>>()
        val tracking = offeredCard.copy(phase = TmpOfferPhase.TRACKING)
        rule.setContent {
            AgentTmpOfferStrip(
                cards = listOf(tracking),
                currentServerId = server.id,
                currentCards = { listOf(tracking) },
                resolveSession = resolver(),
                onOpen = {},
                onKeep = {},
                onCloseConfirmed = { id, s -> closed += id to s },
            )
        }
        rule.onNodeWithText("Sent to pi-tmp1.").assertExists()
        rule.onNodeWithTag(tmpOfferClose(tracking.identity)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Close session").assertExists().performClick()
        rule.waitForIdle()
        assertEquals(listOf(tracking.identity to session), closed)
    }
}
