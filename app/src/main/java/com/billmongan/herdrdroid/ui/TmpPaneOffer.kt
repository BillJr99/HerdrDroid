package com.billmongan.herdrdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.billmongan.herdrdroid.herdr.TmpOfferCard
import com.billmongan.herdrdroid.herdr.TmpOfferIdentity
import com.billmongan.herdrdroid.herdr.TmpOfferPhase

/**
 * S5 preparatory slice (pane-features-PLAN 3.4, review-s5-design-agy 2.6 item 6): the origin-chat
 * offer-card renderer for an app-opened temporary pane. Pure display plus callbacks: it reads no
 * ViewModel and runs no transport. Every callback carries the exact [TmpOfferIdentity] of the card
 * it was tapped on, so a stale card can never be acted on after its pane is gone or its tab reused.
 *
 * Two states:
 *  - Tracking (`[TmpOfferPhase.TRACKING]`): "Sent to <label>. [Open] [Close it]" - the pane was
 *    opened and the message sent; the offer has not fired yet.
 *  - Offered (`[TmpOfferPhase.OFFERED]`): "<label> finished. [Close] [Keep] [Open]" - the pane
 *    has been seen working (or 20 s have passed) and then sat done/idle for 10 s, so the app
 *    offers to close it. [Keep] dismisses it for good.
 *
 * Later upstream wiring owns the stale checks, the guarded close preflight and any notification;
 * this renderer only draws the card and hands each tap back with its identity.
 */

/** Test tags for the offer card's buttons, bound to the exact identity tapped. */
internal const val TMP_OFFER_OPEN = "tmp-offer-open"
internal const val TMP_OFFER_CLOSE = "tmp-offer-close"
internal const val TMP_OFFER_KEEP = "tmp-offer-keep"

/**
 * The origin-chat offer card for one tracked temporary pane.
 *
 * [onOpen], [onClose] and [onKeep] each receive the card's exact [TmpOfferIdentity]; the caller
 * owns every stale check and close preflight (no notification or ViewModel call happens here).
 */
@Composable
internal fun TmpPaneOfferCard(
    card: TmpOfferCard,
    onOpen: (TmpOfferIdentity) -> Unit,
    onClose: (TmpOfferIdentity) -> Unit,
    onKeep: (TmpOfferIdentity) -> Unit,
) {
    val identity = card.identity
    key(identity) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                .background(tmpOfferSurface(card.phase)).padding(12.dp)
                .semantics { contentDescription = "Temporary pane offer: ${card.label}" },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (card.phase) {
                TmpOfferPhase.TRACKING -> {
                    Text("Sent to ${card.label}.", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                    Row {
                        TextButton(
                            onClick = { onOpen(identity) },
                            modifier = Modifier.semantics { contentDescription = tmpOfferOpen(identity) },
                        ) { Text("Open") }
                        TextButton(
                            onClick = { onClose(identity) },
                            modifier = Modifier.semantics { contentDescription = tmpOfferClose(identity) },
                        ) { Text("Close it") }
                    }
                }
                TmpOfferPhase.OFFERED -> {
                    Text("${card.label} finished.", fontWeight = FontWeight.SemiBold, color = Palette.Ink)
                    Row {
                        TextButton(
                            onClick = { onClose(identity) },
                            modifier = Modifier.semantics { contentDescription = tmpOfferClose(identity) },
                        ) { Text("Close") }
                        TextButton(
                            onClick = { onKeep(identity) },
                            modifier = Modifier.semantics { contentDescription = tmpOfferKeep(identity) },
                        ) { Text("Keep") }
                        TextButton(
                            onClick = { onOpen(identity) },
                            modifier = Modifier.semantics { contentDescription = tmpOfferOpen(identity) },
                        ) { Text("Open") }
                    }
                }
            }
        }
    }
}

/** The card's surface: a quiet tracking tint, and a warmer offered tint once it is finished. */
private fun tmpOfferSurface(phase: TmpOfferPhase) = when (phase) {
    TmpOfferPhase.TRACKING -> Palette.Card
    TmpOfferPhase.OFFERED -> Palette.BlueSoft
}

/** Semantics descriptions carrying the exact identity each button belongs to. */
internal fun tmpOfferOpen(id: TmpOfferIdentity) = "$TMP_OFFER_OPEN:${id.serverId}:${id.tabId}:${id.label}:${id.instanceId}:${id.sentAtWallMs}"

internal fun tmpOfferClose(id: TmpOfferIdentity) = "$TMP_OFFER_CLOSE:${id.serverId}:${id.tabId}:${id.label}:${id.instanceId}:${id.sentAtWallMs}"

internal fun tmpOfferKeep(id: TmpOfferIdentity) = "$TMP_OFFER_KEEP:${id.serverId}:${id.tabId}:${id.label}:${id.instanceId}:${id.sentAtWallMs}"
