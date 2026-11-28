package com.billmongan.herdrdroid.hermes

import org.json.JSONObject

internal enum class HermesNativePromptKind { APPROVAL, CLARIFY }

internal enum class HermesNativePromptStatus {
    SENDING, ANSWERED, ANSWERED_ELSEWHERE, NOT_CONFIRMED, REFUSED,
}

internal data class HermesNativePromptTarget(
    val sessionId: String,
    val promptId: String,
    val executionGeneration: Long,
    val selection: Int,
    val connection: Any,
)

internal data class HermesNativePrompt(
    val target: HermesNativePromptTarget,
    val kind: HermesNativePromptKind,
    val title: String,
    val command: String?,
    val description: String?,
    val choices: List<String>,
    val multiSelect: Boolean,
)

internal fun parseHermesNativePrompt(
    data: JSONObject,
    kind: HermesNativePromptKind,
    target: HermesNativePromptTarget,
): HermesNativePrompt? {
    val advertised = data.optJSONArray("choices") ?: return null
    val choices = (0 until advertised.length()).map { i ->
        (advertised.opt(i) as? String)?.takeIf(String::isNotBlank) ?: return null
    }
    val description = (data.opt("description") as? String)?.takeIf(String::isNotBlank)
    if (kind == HermesNativePromptKind.CLARIFY) {
        val question = (data.opt("question") as? String)?.takeIf(String::isNotBlank) ?: return null
        return HermesNativePrompt(target, kind, question, null, null, choices, data.opt("multi_select") == true)
    }
    // The native gateway projects the full command with sensitive values redacted.
    // An edit or explicitly clipped command needs its original approval surface.
    val command = (data.opt("command") as? String)?.takeIf {
        it.isNotBlank() && data.opt("truncated") != true && data.opt("command_truncated") != true &&
            !it.trimEnd().endsWith("…") && !it.trimEnd().endsWith("...") && !data.has("edit")
    }
    val actions = APPROVAL_CHOICES.filter { it in choices && (it == "deny" || command != null) }
    return HermesNativePrompt(target, kind, "Permission required", command, description, actions, false)
}

internal val HERMES_BROAD_APPROVAL_CHOICES = setOf("session", "always")
private val APPROVAL_CHOICES = listOf("once", "session", "always", "deny")

internal const val MAX_PENDING_NATIVE_FRAMES = 128

internal fun String.nativePromptKind(): HermesNativePromptKind? = when (this) {
    "approval" -> HermesNativePromptKind.APPROVAL
    "clarify" -> HermesNativePromptKind.CLARIFY
    else -> null
}

internal fun JSONObject.nativeNonnegativeLong(name: String): Long? =
    when (val value = opt(name)) {
        is Long -> value
        is Int -> value.toLong()
        else -> null
    }?.takeIf { it >= 0 }
