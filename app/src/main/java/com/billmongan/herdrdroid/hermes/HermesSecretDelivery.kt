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
    // The gateway reads text whose first word is "/name" as a command and treats it as plain text only when that
    // word holds another "/" (gateway/platforms/event.py get_command, "Reject file paths: valid command names never
    // contain /"; gateway/session_envelope.py:127 "`/tmp/x is broken` is text, not a command"). A path of one
    // component ("/tmp") is therefore ambiguous and is refused; any longer absolute path is proven literal.
    if (!hermesLiteralPath(path)) return unavailable("that path could be read as a Hermes command, so it was not sent")
    val gw = gatewayPort
    if (!gw.open || gw.connectionIdentity !== gateway) return unavailable("Hermes reconnected since you chose that conversation")
    fun same() = gw.open && gw.connectionIdentity === gateway
    var subscription: String? = null
    var attachedSession: String? = null
    try {
        // The conversation must be idle now: asked of the gateway, for this exact session, before and after the attach.
        fun rowIn(feed: JSONObject): JSONObject? {
            val rows = feed.optJSONArray("sessions") ?: return null
            return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.firstOrNull {
                ((it.opt("session_id") as? String) ?: (it.opt("id") as? String)) == sessionId
            }
        }
        // The gateway's live feed always carries `running` (session_controls.py:653). A row that is missing, or a
        // `running` that is absent or not a boolean, is unknown and never treated as idle.
        fun busyIn(feed: JSONObject): Boolean? = rowIn(feed)?.opt("running") as? Boolean
        fun idleIn(feed: JSONObject): Boolean = busyIn(feed) == false
        val before = try {
            gw.requestOnConnection(gateway, "session.list", JSONObject().put("scope", "live").put("picker", true).put("limit", 200), timeoutMs = 10_000)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return unavailable("Hermes could not say whether that conversation is busy")
        }
        if (busyIn(before) == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        // (An idle conversation nobody has open is listed as resumable, not live, so absence is judged after the attach below.)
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
        // Detach what was actually attached: the session id the gateway returned, with its own subscription.
        attachedSession = (attach?.opt("session_id") as? String)?.takeIf(String::isNotBlank)
        if (attach == null || subscription == null || attach.opt("session_id") != sessionId || !same()) {
            return unavailable("Hermes did not let this phone reply in that conversation (it may be read-only or gone)")
        }
        // Idle must be positively reported, not inferred from silence.
        if (attach.opt("running") == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        if (attach.opt("running") != false) return unavailable("Hermes did not confirm that conversation is idle, so nothing was sent")
        val after = try {
            gw.requestOnConnection(gateway, "session.list", JSONObject().put("scope", "live").put("picker", true).put("limit", 200), timeoutMs = 10_000)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return unavailable("Hermes could not say whether that conversation is busy")
        }
        if (busyIn(after) == true) return unavailable("that Hermes conversation is busy answering; try again when it finishes")
        if (!idleIn(after)) return unavailable("Hermes did not confirm that conversation is idle, so nothing was sent")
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
            SubmissionState.QUEUED -> {
                // A turn started between the idle check and the submit: withdraw the queued path so it is never delivered later.
                // (The gateway has no idle-only submit: every prompt.submit is admitted with intent "queue", session_controls.py:904.)
                // A successful RPC answer is not proof: the gateway returns an existing terminal receipt for a path that
                // already ran, or stops the claimed generation (session_controls.py cancel). Only a receipt for this exact
                // session and admission that is terminal with outcome "cancelled" establishes a pre-delivery withdrawal.
                val withdrawn = withContext(NonCancellable) {
                    try {
                        val answer = withTimeoutOrNull(5_000) {
                            gw.requestOnConnection(gateway, "prompt.cancel",
                                JSONObject().put("session_id", sessionId).put("admission_id", admitted.id), timeoutMs = 5_000)
                        }
                        answer != null && answer.optJSONObject("ref")?.opt("session_id") == sessionId &&
                            answer.opt("admission_id") == admitted.id && answer.opt("status") == "terminal" &&
                            answer.opt("outcome") == "cancelled"
                    } catch (_: Exception) {
                        false
                    }
                }
                HermesDeliveryResult(HermesDelivery.QUEUED,
                    if (withdrawn) "Hermes queued the path behind a reply that was running, so it was withdrawn and not delivered"
                    else "Hermes queued the path behind a reply that was running and the withdrawal could not be confirmed, so the selected conversation may have received the path")
            }
            SubmissionState.REFUSED, SubmissionState.STOPPED, SubmissionState.FAILED ->
                HermesDeliveryResult(HermesDelivery.REFUSED, latest.state.label)
            else -> HermesDeliveryResult(HermesDelivery.UNCONFIRMED, SubmissionState.UNCONFIRMED.label)
        }
    } finally {
        // Release exactly this delivery's subscription, whatever happened (including cancellation).
        val sub = subscription
        val attachedId = attachedSession ?: sessionId
        if (sub != null) withContext(NonCancellable) {
            try {
                withTimeoutOrNull(5_000) {
                    gw.requestOnConnection(gateway, "session.detach",
                        JSONObject().put("session_id", attachedId).put("subscription_id", sub), timeoutMs = 5_000)
                }
            } catch (_: TimeoutCancellationException) {
            } catch (_: Exception) {
            }
        }
    }
}

/** True when [path] is an absolute path the gateway provably reads as plain text (its first word holds a second "/"). */
internal fun hermesLiteralPath(path: String): Boolean {
    val first = path.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
    return first.startsWith("/") && first.length > 1 && first.indexOf('/', 1) > 1 && path == path.trim()
}
