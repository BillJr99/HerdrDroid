package com.billmongan.herdrdroid.hermes

import org.json.JSONObject

internal enum class SubmissionState(val label: String) {
    SENDING("Sending"),
    QUEUED("Sent to Hermes (queued)"),
    SENT("Sent to Hermes"),
    STOPPED("Hermes ended this submission."),
    REFUSED("Hermes refused the message."),
    FAILED("Hermes ended this submission without confirming success."),
    UNCONFIRMED("Not confirmed. Check the original conversation."),
}

internal data class HermesSubmission(
    val id: String,
    val text: String,
    val connection: Any,
    val state: SubmissionState = SubmissionState.SENDING,
    val admissionId: String? = null,
)

internal data class HermesAdmission(val id: String, val state: SubmissionState)

/** The receipt is useful only for the exact session the user selected. */
internal fun JSONObject.hermesAdmission(sessionId: String): HermesAdmission? {
    if (optJSONObject("ref")?.opt("session_id") != sessionId) return null
    val id = (opt("admission_id") as? String)?.takeIf(String::isNotBlank) ?: return null
    val state = when (opt("status")) {
        "queued" -> SubmissionState.QUEUED
        "started" -> SubmissionState.SENT
        "terminal" -> when (opt("outcome")) {
            "completed", "steered" -> SubmissionState.SENT
            "cancelled", "interrupted" -> SubmissionState.STOPPED
            "rejected" -> SubmissionState.REFUSED
            else -> SubmissionState.FAILED
        }
        "unknown" -> SubmissionState.UNCONFIRMED
        else -> return null
    }
    return HermesAdmission(id, state)
}
