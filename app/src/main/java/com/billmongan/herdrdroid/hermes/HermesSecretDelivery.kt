package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** How a short message to a chosen Hermes conversation ended (2.2.13 Send a secret destination). */
internal enum class HermesDelivery { SENT, QUEUED, REFUSED, UNCONFIRMED, UNAVAILABLE }

internal data class HermesDeliveryResult(val state: HermesDelivery, val why: String? = null) {
    val delivered: Boolean get() = state == HermesDelivery.SENT || state == HermesDelivery.QUEUED
}

/**
 * 2.2.13: sends [text] (for Send a secret, only the path message) as an ordinary reply to [session],
 * exactly as the chat's own message box does: the conversation is attached with `session.resume`,
 * `prompt.submit` carries a fresh submission id, and `prompt.receipt` proves the admission. No
 * approval, question or bridge call is made, and nothing is sent to a conversation that is busy
 * answering (a reply there would steer the running turn, which is not what a path is for).
 */
internal suspend fun HermesChat.deliverTo(
    session: HermesSession, text: String, attachWaitMs: Long = 20_000, receiptWaitMs: Long = 70_000,
): HermesDeliveryResult {
    fun unavailable(why: String) = HermesDeliveryResult(HermesDelivery.UNAVAILABLE, why)
    if (text.isBlank()) return unavailable("there is nothing to send")
    if (phase == HermesPhase.OFFLINE) return unavailable("Hermes is offline")
    val alreadyHere = externalSession?.id == session.id
    open(session)
    val target = withTimeoutOrNull(attachWaitMs) {
        var found: HermesChat.ReplyTarget? = null
        while (found == null) {
            found = replyTarget?.takeIf { !it.external || it.sessionId == session.id }
            if (found == null) delay(50)
        }
        found
    } ?: return unavailable("Hermes did not let this phone reply in that conversation (it may be read-only or gone)")
    if (!target.external && running) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
    if (!send(target, text)) return unavailable("Hermes has another reply from this phone still unconfirmed in that conversation")
    val id = currentSubmission?.id
    val last = withTimeoutOrNull(receiptWaitMs) {
        var s = currentSubmission
        while (s == null || s.id != id || s.state == SubmissionState.SENDING) { delay(50); s = currentSubmission }
        s
    }
    val result = when (last?.state) {
        SubmissionState.SENT -> HermesDeliveryResult(HermesDelivery.SENT)
        SubmissionState.QUEUED -> HermesDeliveryResult(HermesDelivery.QUEUED)
        SubmissionState.REFUSED, SubmissionState.STOPPED, SubmissionState.FAILED ->
            HermesDeliveryResult(HermesDelivery.REFUSED, last.state.label)
        else -> HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
    }
    // A conversation this call attached to is released again (session.detach, no end reason).
    if (!alreadyHere && target.external) returnToPane()
    return result
}
