package com.billmongan.herdrdroid.hermes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

/** How a short message to a chosen Hermes conversation ended (2.2.13 Send a secret destination). */
internal enum class HermesDelivery { SENT, QUEUED, REFUSED, UNCONFIRMED, UNAVAILABLE }

/** [delivered] is true only when Hermes started the reply; a path queued behind a running turn is not a delivery. */
internal data class HermesDeliveryResult(val state: HermesDelivery, val why: String? = null) {
    val delivered: Boolean get() = state == HermesDelivery.SENT
}

/**
 * 2.2.13: sends [path] (and nothing else) to the Hermes conversation [sessionId] on the gateway
 * connection [gateway] the dialog listed it from. The delivery owns its own attachment: it resumes
 * the session with its own subscription (`session.resume`), checks that the conversation is idle
 * right now (the resume answer and a fresh `session.list`, never the chat's shared running flag),
 * submits the exact path as the whole message (`prompt.submit`, no wrapper), reads the receipt
 * (`prompt.receipt`) and then detaches exactly that subscription (`session.detach`, no end reason),
 * on success, refusal, timeout and cancellation alike. The app's own open chat (its attachment,
 * its picker or conversation, its running flag and submissions) is never read or changed, and no
 * approval, question or bridge call is made.
 */
internal suspend fun HermesChat.deliverTo(
    sessionId: String, gateway: Any, path: String, attachWaitMs: Long = 20_000, receiptWaitMs: Long = 70_000,
): HermesDeliveryResult {
    fun unavailable(why: String) = HermesDeliveryResult(HermesDelivery.UNAVAILABLE, why)
    if (path.isBlank()) return unavailable("there is nothing to send")
    val gw = gatewayPort
    if (!gw.open || gw.connectionIdentity !== gateway) return unavailable("Hermes reconnected since you chose that conversation")
    fun same() = gw.open && gw.connectionIdentity === gateway
    var subscription: String? = null
    try {
        // The conversation must be idle now: asked of the gateway, for this exact session, before and after the attach.
        fun busyIn(feed: JSONObject): Boolean? = parseHermesSessionFeed(feed)?.firstOrNull { it.id == sessionId }?.running
        val before = try {
            gw.requestOnConnection(gateway, "session.list", JSONObject().put("scope", "live").put("picker", true).put("limit", 200), timeoutMs = 10_000)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return unavailable("Hermes could not say whether that conversation is busy")
        }
        if (busyIn(before) == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        val attach = withTimeoutOrNull(attachWaitMs) {
            try {
                gw.requestOnConnection(gateway, "session.resume", JSONObject().put("session_id", sessionId).put("omit_messages", true), timeoutMs = attachWaitMs)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
        }
        subscription = (attach?.opt("subscription_id") as? String)?.takeIf(String::isNotBlank)
        if (attach == null || subscription == null || attach.opt("session_id") != sessionId || !same()) {
            return unavailable("Hermes did not let this phone reply in that conversation (it may be read-only or gone)")
        }
        if (attach.opt("running") == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        val after = try {
            gw.requestOnConnection(gateway, "session.list", JSONObject().put("scope", "live").put("picker", true).put("limit", 200), timeoutMs = 10_000)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return unavailable("Hermes could not say whether that conversation is busy")
        }
        if (busyIn(after) == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        if (!same()) return unavailable("Hermes reconnected since you chose that conversation")
        val response = try {
            gw.requestOnConnection(gateway, "prompt.submit",
                JSONObject().put("session_id", sessionId).put("text", path).put("submission_id", UUID.randomUUID().toString()), timeoutMs = 60_000)
        } catch (c: CancellationException) {
            throw c
        } catch (e: HermesError) {
            return if (e.errorKind in setOf("permission_denied", "invalid_params", "not_found", "admission_conflict"))
                HermesDeliveryResult(HermesDelivery.REFUSED, SubmissionState.REFUSED.label)
            else HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
        } catch (_: Exception) {
            return HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
        }
        val admitted = response.hermesAdmission(sessionId)
            ?: return HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
        val latest = withTimeoutOrNull(receiptWaitMs) {
            try {
                gw.requestOnConnection(gateway, "prompt.receipt",
                    JSONObject().put("session_id", sessionId).put("admission_id", admitted.id), timeoutMs = 5_000)
                    .hermesAdmission(sessionId)?.takeIf { it.id == admitted.id }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
        } ?: admitted
        return when (latest.state) {
            SubmissionState.SENT -> HermesDeliveryResult(HermesDelivery.SENT)
            SubmissionState.QUEUED -> HermesDeliveryResult(HermesDelivery.QUEUED,
                "Hermes queued the path behind a reply that was running, so it was not delivered now")
            SubmissionState.REFUSED, SubmissionState.STOPPED, SubmissionState.FAILED ->
                HermesDeliveryResult(HermesDelivery.REFUSED, latest.state.label)
            else -> HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
        }
    } finally {
        // Release exactly this delivery's subscription, whatever happened (including cancellation).
        val sub = subscription
        if (sub != null) withContext(NonCancellable) {
            try {
                withTimeoutOrNull(5_000) {
                    gw.requestOnConnection(gateway, "session.detach",
                        JSONObject().put("session_id", sessionId).put("subscription_id", sub), timeoutMs = 5_000)
                }
            } catch (_: TimeoutCancellationException) {
            } catch (_: Exception) {
            }
        }
    }
}
