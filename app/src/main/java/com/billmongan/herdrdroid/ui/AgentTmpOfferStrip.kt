package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.billmongan.herdrdroid.AppViewModel
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferIdentity

/**
 * S5 origin-chat offer strip (PLAN 3.4, s5-agent-screen-caller-agy-1210): the sibling host the
 * eventual production caller mounts in the origin chat. It takes only typed immutable cards plus
 * read-only fresh lookups; it reads no view model, registry, store, or transport, draws nothing
 * itself beyond the existing [TmpPaneOfferCard]s, and is not wired into AgentScreen yet.
 *
 * Fail-closed identity handling, re-checked at every tap and at confirm against fresh lookups.
 * Every action (Open, Keep, Close, confirm) requires the current server to match the card and
 * the exact [TmpOfferIdentity] (server, tab, label, instance, sent-at) to still be present in
 * [currentCards]. Close additionally requires a uniquely resolved session whose server, tab,
 * label, pane, and terminal all match the card and the session captured at tap time; any
 * mismatch, missing identity, or ambiguous target dismisses silently with no callback. A
 * confirmation left open across a server switch or card removal is dismissed and keyed away.
 *
 * The real transport guard (the registry re-check before any close write) remains the future
 * production caller's responsibility; this strip owns only display, confirmation, and routing.
 */
@Composable
internal fun AgentTmpOfferStrip(
    cards: List<TmpOfferCard>,
    currentServerId: String?,
    currentCards: () -> List<TmpOfferCard>,
    resolveSession: (TmpOfferIdentity) -> AppViewModel.Session?,
    onOpen: (TmpOfferIdentity) -> Unit,
    onKeep: (TmpOfferIdentity) -> Unit,
    onCloseConfirmed: (TmpOfferIdentity, AppViewModel.Session) -> Unit,
) {
    var closeTarget by remember { mutableStateOf<Pair<TmpOfferIdentity, AppViewModel.Session>?>(null) }
    fun identityStillCurrent(identity: TmpOfferIdentity): Boolean =
        currentServerId == identity.serverId && currentCards().any { it.identity == identity }
    fun sessionMatches(identity: TmpOfferIdentity, s: AppViewModel.Session): Boolean =
        s.server.id == identity.serverId && s.pane.tabId == identity.tabId && s.pane.tabLabel == identity.label
    val dialogTarget = closeTarget?.takeIf { (identity, _) ->
        currentServerId == identity.serverId && cards.any { it.identity == identity }
    }
    LaunchedEffect(dialogTarget == null) { if (dialogTarget == null) closeTarget = null }
    Column {
        cards.forEach { card ->
            key(card.identity) {
                TmpPaneOfferCard(
                    card = card,
                    onOpen = { identity ->
                        if (currentServerId == identity.serverId &&
                            currentCards().any { it.identity == identity }
                        ) onOpen(identity)
                    },
                    onKeep = { identity ->
                        if (currentServerId == identity.serverId &&
                            currentCards().any { it.identity == identity }
                        ) onKeep(identity)
                    },
                    onClose = { identity ->
                        if (identityStillCurrent(identity)) {
                            resolveSession(identity)?.takeIf { sessionMatches(identity, it) }
                                ?.let { closeTarget = identity to it }
                        }
                    },
                )
            }
        }
    }
    dialogTarget?.let { (identity, session) ->
        key(identity, session.pane.id, session.pane.terminalId) {
            CloseSessionDialog(
                s = session,
                onDismiss = { closeTarget = null },
                onConfirm = {
                    // Re-resolve at confirm: the card identity, server, or session may have
                    // changed while the two-step confirmation was showing.
                    val resolved = if (identityStillCurrent(identity)) resolveSession(identity) else null
                    closeTarget = null
                    if (resolved != null && sessionMatches(identity, resolved) &&
                        resolved.pane.id == session.pane.id && resolved.pane.tabId == session.pane.tabId &&
                        resolved.pane.tabLabel == session.pane.tabLabel &&
                        resolved.pane.terminalId == session.pane.terminalId
                    ) onCloseConfirmed(identity, resolved)
                },
            )
        }
    }
}

/**
 * The production resolution the eventual caller passes as `resolveSession`: the unique session
 * carrying the card's exact server, tab, pane, and label in a fresh inventory read. The label is
 * pinned too, so a reused tab/pane ID under a different label fails closed; `singleOrNull` makes
 * a missing or ambiguous match resolve to null.
 */
internal fun tmpOfferSession(
    sessions: List<AppViewModel.Session>,
    card: TmpOfferCard,
): AppViewModel.Session? = sessions.filter {
    it.server.id == card.serverId && it.pane.tabId == card.tabId &&
        (card.paneId == null || it.pane.id == card.paneId) && it.pane.tabLabel == card.label
}.singleOrNull()
